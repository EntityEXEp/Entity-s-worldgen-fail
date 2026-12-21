package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.math.SeededHash;

import java.util.Arrays;

/**
 * Primitive, allocation-lean continental hydrology solver implementing:
 * - Binary min-heap Priority-Flood with distance-weighted epsilon and hash-rotated neighbor scans
 * - Hybrid Depression Breaching vs deep highland lakes (Lindsay 2016: breaches pits < 18 blocks)
 * - Post-breach re-flood so receiver trees and floodOrder stay strictly consistent with carved terrain
 * - Moisture-weighted flow accumulation (reverse topological pass)
 * - Stream Power Law incision and rock-hardness thermal relaxation
 * - Waterfall (knickpoint) detection and symmetric smoothed downstream current vectors (vx, vz)
 */
public final class HydrologySolver {

    private static final int[] DX = {-1, 1, 0, 0, -1, 1, -1, 1};
    private static final int[] DZ = {0, 0, -1, 1, -1, -1, 1, 1};
    private static final float DIAGONAL_DIST = 1.4142135f;
    private static final float FLOOD_EPSILON = 0.002f;
    // Higher lake threshold turns shallow valley blockages into scenic breached canyons
    // while keeping deep alpine/basin depressions as genuine highland lakes.
    private static final float LAKE_MIN_DEPTH_BLOCKS = 18.0f;
    private static final int LAKE_MIN_CELLS = 10;
    private static final float WATERFALL_MIN_DROP = 8.0f;
    private static final long NEIGHBOR_ORDER_SALT = 0x4C2A7E1B93D5F081L;

    private HydrologySolver() {
    }

    /**
     * Reusable temporary solver buffers for a full (core + 2*halo)^2 window.
     * Allocated per tile build (never pinned permanently in ThreadLocal) to protect 16 GB RAM budgets.
     */
    public static final class WorkBuffers {
        public final int totalSize;
        public final int cellCount;
        public final float[] rawHeight;
        public final float[] height;
        public final float[] waterSurface;
        public final float[] flux;
        public final float[] dirX;
        public final float[] dirZ;
        public final float[] moisture;
        public final float[] temperature;
        public final float[] deltaScratch;
        public final byte[] provinceOrdinal;
        public final byte[] closed;
        public final byte[] isLake;
        public final byte[] waterKind;
        public final int[] receiver;
        public final int[] floodOrder;
        public final int[] heapIndex;
        public final float[] heapValue;
        public final int[] bfsQueue;
        public final int[] compId;

        public WorkBuffers(int totalSize) {
            this.totalSize = totalSize;
            this.cellCount = totalSize * totalSize;
            this.rawHeight = new float[cellCount];
            this.height = new float[cellCount];
            this.waterSurface = new float[cellCount];
            this.flux = new float[cellCount];
            this.dirX = new float[cellCount];
            this.dirZ = new float[cellCount];
            this.moisture = new float[cellCount];
            this.temperature = new float[cellCount];
            this.deltaScratch = new float[cellCount];
            this.provinceOrdinal = new byte[cellCount];
            this.closed = new byte[cellCount];
            this.isLake = new byte[cellCount];
            this.waterKind = new byte[cellCount];
            this.receiver = new int[cellCount];
            this.floodOrder = new int[cellCount];
            this.heapIndex = new int[cellCount + 1];
            this.heapValue = new float[cellCount + 1];
            this.bfsQueue = new int[cellCount];
            this.compId = new int[cellCount];
        }
    }

    public static void solve(WorkBuffers buf, WorldPresetConfig config, int stepBlocks) {
        int size = buf.totalSize;
        int n = buf.cellCount;
        float sea = config.heightRange().seaLevel();

        System.arraycopy(buf.rawHeight, 0, buf.height, 0, n);

        if (config.modules().erosionEnabled()) {
            ThermalAndStreamPowerEroder.applyThermalRelaxation(
                    buf.height,
                    buf.provinceOrdinal,
                    buf.deltaScratch,
                    size,
                    stepBlocks,
                    sea,
                    (float) config.erosionStrength(),
                    2
            );
        }

        if (!config.modules().hydrologyEnabled()) {
            markOceansOnly(buf, sea);
            return;
        }

        runPriorityFlood(buf, size, sea);
        boolean anyBreached = classifyLakesAndBreachShallowPits(buf, size, sea);
        if (anyBreached) {
            // Re-run flood after breaching so receiver[] and floodOrder[] match the carved channels.
            runPriorityFlood(buf, size, sea);
        }
        accumulateFlux(buf, sea);

        float riverThreshold = computeRiverThreshold(config);
        if (config.modules().erosionEnabled()) {
            ThermalAndStreamPowerEroder.applyStreamPowerIncision(
                    buf.height,
                    buf.waterSurface,
                    buf.flux,
                    buf.temperature,
                    buf.provinceOrdinal,
                    buf.isLake,
                    buf.floodOrder,
                    buf.receiver,
                    size,
                    stepBlocks,
                    sea,
                    (float) config.erosionStrength(),
                    riverThreshold
            );
        }

        finalizeWaterAndVectors(buf, size, sea, riverThreshold);
    }

    public static float computeRiverThreshold(WorldPresetConfig config) {
        double freq = Math.max(0.25, config.riverFrequency());
        return (float) (42.0 / freq);
    }

    public static float channelWidthBlocks(float flux, float riverThreshold) {
        if (flux < riverThreshold) {
            return 0.0f;
        }
        double excess = Math.max(1.0, (flux - riverThreshold * 0.82) * 1.15);
        return (float) Math.clamp(1.35 * Math.pow(excess, 0.44), 2.0, 42.0);
    }

    public static float channelDepthBlocks(float flux, float riverThreshold) {
        if (flux < riverThreshold) {
            return 0.0f;
        }
        double excess = Math.max(1.0, (flux - riverThreshold * 0.82) * 1.15);
        return (float) Math.clamp(0.70 * Math.pow(excess, 0.34), 1.0, 8.5);
    }

    private static void markOceansOnly(WorkBuffers buf, float sea) {
        for (int i = 0; i < buf.cellCount; i++) {
            if (buf.height[i] < sea) {
                buf.waterKind[i] = HydroTileData.WATER_OCEAN;
                buf.waterSurface[i] = sea;
            } else {
                buf.waterKind[i] = HydroTileData.WATER_DRY;
                buf.waterSurface[i] = buf.height[i];
            }
        }
    }

    private static void runPriorityFlood(WorkBuffers buf, int size, float sea) {
        Arrays.fill(buf.closed, (byte) 0);
        Arrays.fill(buf.receiver, -1);

        int heapSize = 0;
        for (int z = 0; z < size; z++) {
            int row = z * size;
            boolean zBorder = z == 0 || z == size - 1;
            for (int x = 0; x < size; x++) {
                int idx = row + x;
                boolean isOcean = buf.height[idx] < sea;
                boolean isBorder = zBorder || x == 0 || x == size - 1;
                if (isOcean || isBorder) {
                    buf.closed[idx] = 1;
                    float ws = isOcean ? sea : buf.height[idx];
                    buf.waterSurface[idx] = ws;
                    heapSize = heapPush(buf.heapIndex, buf.heapValue, heapSize, idx, ws);
                } else {
                    buf.waterSurface[idx] = buf.height[idx];
                }
            }
        }

        int orderPtr = 0;
        while (heapSize > 0) {
            int u = buf.heapIndex[1];
            float fillElev = buf.heapValue[1];
            heapSize = heapPop(buf.heapIndex, buf.heapValue, heapSize);
            buf.floodOrder[orderPtr++] = u;

            int ux = u % size;
            int uz = u / size;
            // Deterministic hash rotation breaks rigid scan bias without altering height.
            int startDir = (int) (SeededHash.hash2D(ux, uz, NEIGHBOR_ORDER_SALT) & 7L);
            for (int k = 0; k < 8; k++) {
                int d = (startDir + k) & 7;
                int nx = ux + DX[d];
                int nz = uz + DZ[d];
                if (nx < 0 || nz < 0 || nx >= size || nz >= size) {
                    continue;
                }
                int v = nz * size + nx;
                if (buf.closed[v] != 0) {
                    continue;
                }
                buf.closed[v] = 1;
                buf.receiver[v] = u;
                // Weight epsilon by Euclidean step distance so diagonals do not get a sqrt(2) slope advantage.
                float stepCost = d >= 4 ? DIAGONAL_DIST : 1.0f;
                float minSurface = fillElev + FLOOD_EPSILON * stepCost;
                float ws = Math.max(buf.height[v], minSurface);
                buf.waterSurface[v] = ws;
                heapSize = heapPush(buf.heapIndex, buf.heapValue, heapSize, v, ws);
            }
        }
    }

    private static boolean classifyLakesAndBreachShallowPits(WorkBuffers buf, int size, float sea) {
        Arrays.fill(buf.isLake, (byte) 0);
        Arrays.fill(buf.compId, 0);
        int nextComp = 1;
        boolean anyBreached = false;

        for (int i = 0; i < buf.cellCount; i++) {
            if (buf.compId[i] != 0 || buf.height[i] < sea) {
                continue;
            }
            float depth = buf.waterSurface[i] - buf.height[i];
            if (depth <= 0.15f) {
                continue;
            }

            int comp = nextComp++;
            float refLevel = buf.waterSurface[i];
            int head = 0;
            int tail = 0;
            buf.bfsQueue[tail++] = i;
            buf.compId[i] = comp;
            float maxDepth = depth;

            while (head < tail) {
                int u = buf.bfsQueue[head++];
                int ux = u % size;
                int uz = u / size;
                for (int d = 0; d < 8; d++) {
                    int nx = ux + DX[d];
                    int nz = uz + DZ[d];
                    if (nx < 0 || nz < 0 || nx >= size || nz >= size) {
                        continue;
                    }
                    int v = nz * size + nx;
                    if (buf.compId[v] != 0 || buf.height[v] < sea) {
                        continue;
                    }
                    float vDepth = buf.waterSurface[v] - buf.height[v];
                    if (vDepth > 0.15f && Math.abs(buf.waterSurface[v] - refLevel) < 1.5f) {
                        buf.compId[v] = comp;
                        buf.bfsQueue[tail++] = v;
                        if (vDepth > maxDepth) {
                            maxDepth = vDepth;
                        }
                    }
                }
            }

            if (maxDepth >= LAKE_MIN_DEPTH_BLOCKS && tail >= LAKE_MIN_CELLS) {
                for (int k = 0; k < tail; k++) {
                    buf.isLake[buf.bfsQueue[k]] = 1;
                }
            } else {
                for (int k = 0; k < tail; k++) {
                    if (breachAlongPath(buf, buf.bfsQueue[k], sea)) {
                        anyBreached = true;
                    }
                }
            }
        }
        return anyBreached;
    }

    private static boolean breachAlongPath(WorkBuffers buf, int startCell, float sea) {
        float target = Math.max(sea + 0.05f, buf.height[startCell]);
        int curr = buf.receiver[startCell];
        int steps = 0;
        boolean breached = false;
        while (curr >= 0 && steps < 32) {
            if (buf.height[curr] < sea || buf.isLake[curr] != 0 || buf.height[curr] <= target) {
                break;
            }
            float allowed = Math.max(sea + 0.05f, buf.height[curr] - LAKE_MIN_DEPTH_BLOCKS);
            float carved = Math.max(target, allowed);
            if (carved < buf.height[curr]) {
                buf.height[curr] = carved;
                buf.waterSurface[curr] = Math.min(buf.waterSurface[curr], carved + FLOOD_EPSILON);
                breached = true;
            }
            curr = buf.receiver[curr];
            steps++;
        }
        return breached;
    }

    private static void accumulateFlux(WorkBuffers buf, float sea) {
        for (int i = 0; i < buf.cellCount; i++) {
            buf.flux[i] = buf.height[i] >= sea ? (0.30f + 1.40f * buf.moisture[i]) : 0.0f;
        }
        for (int p = buf.cellCount - 1; p >= 0; p--) {
            int u = buf.floodOrder[p];
            int r = buf.receiver[u];
            if (r >= 0 && buf.height[u] >= sea) {
                buf.flux[r] += buf.flux[u];
            }
        }
    }

    private static void finalizeWaterAndVectors(WorkBuffers buf, int size, float sea, float riverThreshold) {
        for (int p = 0; p < buf.cellCount; p++) {
            int u = buf.floodOrder[p];
            if (buf.height[u] < sea) {
                buf.waterKind[u] = HydroTileData.WATER_OCEAN;
                buf.waterSurface[u] = sea;
                buf.dirX[u] = 0.0f;
                buf.dirZ[u] = 0.0f;
                continue;
            }
            int v = buf.receiver[u];
            if (buf.isLake[u] != 0) {
                buf.waterKind[u] = HydroTileData.WATER_LAKE;
                if (v >= 0 && buf.waterSurface[u] < buf.waterSurface[v]) {
                    buf.waterSurface[u] = buf.waterSurface[v];
                }
            } else {
                float minWs = v >= 0 ? buf.waterSurface[v] : sea;
                buf.waterSurface[u] = Math.max(buf.height[u], minWs);
                if (buf.flux[u] >= riverThreshold) {
                    float drop = v >= 0 ? (buf.waterSurface[u] - buf.waterSurface[v]) : 0.0f;
                    buf.waterKind[u] = drop >= WATERFALL_MIN_DROP
                            ? HydroTileData.WATER_WATERFALL
                            : HydroTileData.WATER_RIVER;
                } else {
                    buf.waterKind[u] = HydroTileData.WATER_DRY;
                }
            }

            if (v >= 0) {
                float vx = (v % size) - (u % size);
                float vz = (v / size) - (u / size);
                float len = (float) Math.sqrt(vx * vx + vz * vz);
                if (len > 1e-4f) {
                    buf.dirX[u] = vx / len;
                    buf.dirZ[u] = vz / len;
                } else {
                    buf.dirX[u] = 0.0f;
                    buf.dirZ[u] = 0.0f;
                }
            } else {
                buf.dirX[u] = 0.0f;
                buf.dirZ[u] = 0.0f;
            }
        }

        // Reuse dead buf.moisture as smoothed dirZ buffer (never read after accumulateFlux)
        // so both dirX and dirZ smoothing are strictly symmetric and order-independent.
        float[] smoothX = buf.deltaScratch;
        float[] smoothZ = buf.moisture;
        for (int i = 0; i < buf.cellCount; i++) {
            if (buf.waterKind[i] != HydroTileData.WATER_RIVER && buf.waterKind[i] != HydroTileData.WATER_WATERFALL) {
                continue;
            }
            int v = buf.receiver[i];
            if (v < 0) {
                smoothX[i] = buf.dirX[i];
                smoothZ[i] = buf.dirZ[i];
                continue;
            }
            float bx = buf.dirX[i] * 0.65f + buf.dirX[v] * 0.35f;
            float bz = buf.dirZ[i] * 0.65f + buf.dirZ[v] * 0.35f;
            float len = (float) Math.sqrt(bx * bx + bz * bz);
            if (len > 1e-4f) {
                smoothX[i] = bx / len;
                smoothZ[i] = bz / len;
            } else {
                smoothX[i] = buf.dirX[i];
                smoothZ[i] = buf.dirZ[i];
            }
        }
        for (int i = 0; i < buf.cellCount; i++) {
            if (buf.waterKind[i] == HydroTileData.WATER_RIVER || buf.waterKind[i] == HydroTileData.WATER_WATERFALL) {
                buf.dirX[i] = smoothX[i];
                buf.dirZ[i] = smoothZ[i];
            }
        }
    }

    private static int heapPush(int[] heapIdx, float[] heapVal, int size, int cell, float val) {
        int i = size + 1;
        while (i > 1) {
            int parent = i >>> 1;
            if (heapVal[parent] <= val) {
                break;
            }
            heapIdx[i] = heapIdx[parent];
            heapVal[i] = heapVal[parent];
            i = parent;
        }
        heapIdx[i] = cell;
        heapVal[i] = val;
        return size + 1;
    }

    private static int heapPop(int[] heapIdx, float[] heapVal, int size) {
        int lastCell = heapIdx[size];
        float lastVal = heapVal[size];
        int newSize = size - 1;
        int i = 1;
        while (true) {
            int left = i << 1;
            if (left > newSize) {
                break;
            }
            int right = left + 1;
            int smallest = (right <= newSize && heapVal[right] < heapVal[left]) ? right : left;
            if (lastVal <= heapVal[smallest]) {
                break;
            }
            heapIdx[i] = heapIdx[smallest];
            heapVal[i] = heapVal[smallest];
            i = smallest;
        }
        if (newSize > 0) {
            heapIdx[i] = lastCell;
            heapVal[i] = lastVal;
        }
        return newSize;
    }
}