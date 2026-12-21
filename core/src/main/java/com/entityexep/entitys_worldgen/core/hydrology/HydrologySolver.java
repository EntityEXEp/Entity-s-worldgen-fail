package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.math.SeededHash;

import java.util.Arrays;

/**
 * Primitive, allocation-lean continental hydrology solver implementing:
 * - Binary min-heap Priority-Flood with distance-weighted epsilon and hash-rotated neighbor scans
 * - Single-gorge depression breaching from each basin's deepest point (eliminates flat BFS row terraces)
 * - 2-pass coupled implicit FastScape erosion + re-flood (pulls parallel D8 streams into valleys)
 * - Moisture-weighted flow accumulation, hillslope diffusion, and rare dramatic waterfalls
 * - Symmetric order-independent smoothed downstream current vectors (vx, vz)
 */
public final class HydrologySolver {

    private static final int[] DX = {-1, 1, 0, 0, -1, 1, -1, 1};
    private static final int[] DZ = {0, 0, -1, 1, -1, -1, 1, 1};
    private static final float DIAGONAL_DIST = (float) Math.sqrt(2.0);
    private static final float FLOOD_EPSILON = 0.002f;
    private static final float LAKE_MIN_DEPTH_BLOCKS = 36.0f;
    private static final int LAKE_MIN_CELLS = 14;
    private static final int LAKE_MAX_CELLS = 1400;
    private static final int BREACH_MAX_STEPS = 96;
    private static final float WATERFALL_MIN_DROP = 14.0f;
    private static final float FASTSCAPE_DTK_PASS1 = 0.28f;
    private static final float FASTSCAPE_DTK_PASS2 = 0.14f;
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
        float sea = (float) config.heightRange().seaLevel();
        boolean erosionEnabled = config.modules().erosionEnabled();
        float erosionStrength = (float) config.erosionStrength();

        System.arraycopy(buf.rawHeight, 0, buf.height, 0, buf.cellCount);

        if (erosionEnabled) {
            ThermalAndStreamPowerEroder.applyThermalRelaxation(
                    buf.height, buf.provinceOrdinal, buf.deltaScratch,
                    size, stepBlocks, sea, erosionStrength, 2
            );
        }

        if (!config.modules().hydrologyEnabled()) {
            markOceansOnly(buf, sea);
            return;
        }

        float riverThreshold = computeRiverThreshold(config);

        // Pass 1: flood -> carve single outflow gorge per shallow/oversized depression -> FastScape valleys.
        runPriorityFlood(buf, size, sea);
        boolean anyBreached = classifyLakesAndBreachDepressions(buf, size, sea);
        accumulateFlux(buf, sea);

        if (erosionEnabled) {
            ThermalAndStreamPowerEroder.applyStreamPowerIncision(
                    buf.height, buf.waterSurface, buf.flux, buf.temperature, buf.provinceOrdinal,
                    buf.isLake, buf.floodOrder, buf.receiver, size, stepBlocks, sea,
                    erosionStrength, riverThreshold, FASTSCAPE_DTK_PASS1
            );
            ThermalAndStreamPowerEroder.applyHillslopeDiffusion(
                    buf.height, buf.deltaScratch, size, sea, erosionStrength * 0.08f
            );
        }

        // Pass 2: re-flood through carved gorges and V-valleys so tributaries converge dendritically.
        if (anyBreached || erosionEnabled) {
            runPriorityFlood(buf, size, sea);
            accumulateFlux(buf, sea);
        }

        if (erosionEnabled) {
            ThermalAndStreamPowerEroder.applyStreamPowerIncision(
                    buf.height, buf.waterSurface, buf.flux, buf.temperature, buf.provinceOrdinal,
                    buf.isLake, buf.floodOrder, buf.receiver, size, stepBlocks, sea,
                    erosionStrength, riverThreshold, FASTSCAPE_DTK_PASS2
            );
        }

        finalizeWaterAndVectors(buf, size, sea, riverThreshold);
    }

    public static float computeRiverThreshold(WorldPresetConfig config) {
        double freq = Math.max(0.25, config.riverFrequency());
        return (float) (46.0 / freq);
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
        int heapSize = seedPriorityFlood(buf, size, sea);
        int orderPtr = 0;

        while (heapSize > 0) {
            int u = buf.heapIndex[1];
            float fillElev = buf.heapValue[1];
            heapSize = heapPop(buf.heapIndex, buf.heapValue, heapSize);
            buf.floodOrder[orderPtr++] = u;
            heapSize = expandFloodNeighbors(buf, size, u, fillElev, heapSize);
        }
    }

    private static int seedPriorityFlood(WorkBuffers buf, int size, float sea) {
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
        return heapSize;
    }

    private static int expandFloodNeighbors(WorkBuffers buf, int size, int u, float fillElev, int heapSize) {
        int ux = u % size;
        int uz = u / size;
        int startDir = (int) (SeededHash.hash2D(ux, uz, NEIGHBOR_ORDER_SALT) & 7L);
        int curHeap = heapSize;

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
            float stepCost = d >= 4 ? DIAGONAL_DIST : 1.0f;
            float ws = Math.max(buf.height[v], fillElev + FLOOD_EPSILON * stepCost);
            buf.waterSurface[v] = ws;
            curHeap = heapPush(buf.heapIndex, buf.heapValue, curHeap, v, ws);
        }
        return curHeap;
    }

    private static boolean classifyLakesAndBreachDepressions(WorkBuffers buf, int size, float sea) {
        Arrays.fill(buf.isLake, (byte) 0);
        Arrays.fill(buf.compId, 0);
        int nextComp = 1;
        boolean anyBreached = false;

        for (int i = 0; i < buf.cellCount; i++) {
            if (buf.compId[i] != 0 || buf.height[i] < sea || (buf.waterSurface[i] - buf.height[i]) <= 0.15f) {
                continue;
            }
            if (resolveDepression(buf, size, sea, i, nextComp++)) {
                anyBreached = true;
            }
        }
        return anyBreached;
    }

    private static boolean resolveDepression(WorkBuffers buf, int size, float sea, int seedCell, int comp) {
        float refLevel = buf.waterSurface[seedCell];
        int head = 0;
        int tail = 0;
        buf.bfsQueue[tail++] = seedCell;
        buf.compId[seedCell] = comp;
        float maxDepth = refLevel - buf.height[seedCell];
        int deepestCell = seedCell;
        float deepestHeight = buf.height[seedCell];

        while (head < tail) {
            int u = buf.bfsQueue[head++];
            int ux = u % size;
            int uz = u / size;
            for (int d = 0; d < 8; d++) {
                int v = validNeighbor(ux + DX[d], uz + DZ[d], size);
                if (v < 0 || !canJoinDepression(buf, v, sea, refLevel)) {
                    continue;
                }
                buf.compId[v] = comp;
                buf.bfsQueue[tail++] = v;
                maxDepth = Math.max(maxDepth, buf.waterSurface[v] - buf.height[v]);
                if (buf.height[v] < deepestHeight) {
                    deepestHeight = buf.height[v];
                    deepestCell = v;
                }
            }
        }

        if (maxDepth >= LAKE_MIN_DEPTH_BLOCKS && tail >= LAKE_MIN_CELLS && tail <= LAKE_MAX_CELLS) {
            for (int k = 0; k < tail; k++) {
                buf.isLake[buf.bfsQueue[k]] = 1;
            }
            return false;
        }

        // Carve ONE V-shaped outflow gorge from the deepest point instead of flattening every cell in BFS scan order.
        float maxCarve = tail > LAKE_MAX_CELLS ? 64.0f : LAKE_MIN_DEPTH_BLOCKS;
        return breachSingleGorge(buf, size, deepestCell, sea, maxCarve);
    }

    private static int validNeighbor(int nx, int nz, int size) {
        if (nx < 0 || nz < 0 || nx >= size || nz >= size) {
            return -1;
        }
        return nz * size + nx;
    }

    private static boolean canJoinDepression(WorkBuffers buf, int v, float sea, float refLevel) {
        if (buf.compId[v] != 0 || buf.height[v] < sea) {
            return false;
        }
        float vDepth = buf.waterSurface[v] - buf.height[v];
        return vDepth > 0.15f && Math.abs(buf.waterSurface[v] - refLevel) < 1.5f;
    }

    private static boolean breachSingleGorge(WorkBuffers buf, int size, int startCell, float sea, float maxCarve) {
        float target = Math.max(sea + 0.05f, buf.height[startCell]);
        int curr = buf.receiver[startCell];
        int steps = 0;
        boolean breached = false;

        while (curr >= 0 && steps < BREACH_MAX_STEPS) {
            float oldH = buf.height[curr];
            if (oldH < sea || buf.isLake[curr] != 0 || oldH <= target) {
                break;
            }
            float allowed = Math.max(sea + 0.05f, oldH - maxCarve);
            float carved = Math.max(target, allowed);
            if (carved < oldH) {
                float cut = oldH - carved;
                buf.height[curr] = carved;
                buf.waterSurface[curr] = Math.min(buf.waterSurface[curr], carved + FLOOD_EPSILON);
                softenGorgeWalls(buf, size, curr, carved, cut, sea);
                breached = true;
            }
            curr = buf.receiver[curr];
            steps++;
        }
        return breached;
    }

    private static void softenGorgeWalls(WorkBuffers buf, int size, int curr, float carved, float cut, float sea) {
        int cx = curr % size;
        int cz = curr / size;
        float wallCutMax = cut * 0.42f;
        for (int d = 0; d < 4; d++) {
            int n = validNeighbor(cx + DX[d], cz + DZ[d], size);
            if (n < 0 || buf.isLake[n] != 0) {
                continue;
            }
            float nh = buf.height[n];
            if (nh <= sea + 1.0f || nh <= carved + 1.0f) {
                continue;
            }
            float lowered = Math.max(carved + 1.0f, nh - wallCutMax);
            buf.height[n] = lowered;
        }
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
        classifyWaterCells(buf, size, sea, riverThreshold);
        smoothRiverVectors(buf);
    }

    private static void classifyWaterCells(WorkBuffers buf, int size, float sea, float riverThreshold) {
        for (int u : buf.floodOrder) {
            if (buf.height[u] < sea) {
                buf.waterKind[u] = HydroTileData.WATER_OCEAN;
                buf.waterSurface[u] = sea;
                buf.dirX[u] = 0.0f;
                buf.dirZ[u] = 0.0f;
                continue;
            }
            int v = buf.receiver[u];
            buf.waterKind[u] = resolveLandWaterKind(buf, u, v, sea, riverThreshold);
            assignFlowDirection(buf, size, u, v);
        }
    }

    private static byte resolveLandWaterKind(WorkBuffers buf, int u, int v, float sea, float riverThreshold) {
        if (buf.isLake[u] != 0) {
            if (v >= 0 && buf.waterSurface[u] < buf.waterSurface[v]) {
                buf.waterSurface[u] = buf.waterSurface[v];
            }
            return HydroTileData.WATER_LAKE;
        }
        float minWs = v >= 0 ? buf.waterSurface[v] : sea;
        buf.waterSurface[u] = Math.max(buf.height[u], minWs);
        if (buf.flux[u] < riverThreshold) {
            return HydroTileData.WATER_DRY;
        }
        float drop = v >= 0 ? (buf.waterSurface[u] - buf.waterSurface[v]) : 0.0f;
        return drop >= WATERFALL_MIN_DROP ? HydroTileData.WATER_WATERFALL : HydroTileData.WATER_RIVER;
    }

    private static void assignFlowDirection(WorkBuffers buf, int size, int u, int v) {
        if (v < 0) {
            buf.dirX[u] = 0.0f;
            buf.dirZ[u] = 0.0f;
            return;
        }
        int vx = (v % size) - (u % size);
        int vz = (v / size) - (u / size);
        double len = Math.sqrt((double) vx * vx + (double) vz * vz);
        if (len > 1e-4) {
            buf.dirX[u] = (float) (vx / len);
            buf.dirZ[u] = (float) (vz / len);
        } else {
            buf.dirX[u] = 0.0f;
            buf.dirZ[u] = 0.0f;
        }
    }

    private static void smoothRiverVectors(WorkBuffers buf) {
        // Reuse dead buf.moisture as smoothed dirZ buffer (never read after accumulateFlux)
        // so both dirX and dirZ smoothing are strictly symmetric and order-independent.
        float[] smoothX = buf.deltaScratch;
        float[] smoothZ = buf.moisture;
        for (int i = 0; i < buf.cellCount; i++) {
            if (isRiverLike(buf.waterKind[i])) {
                computeSmoothedVector(buf, i, smoothX, smoothZ);
            }
        }
        for (int i = 0; i < buf.cellCount; i++) {
            if (isRiverLike(buf.waterKind[i])) {
                buf.dirX[i] = smoothX[i];
                buf.dirZ[i] = smoothZ[i];
            }
        }
    }

    private static void computeSmoothedVector(WorkBuffers buf, int i, float[] smoothX, float[] smoothZ) {
        int v = buf.receiver[i];
        if (v < 0) {
            smoothX[i] = buf.dirX[i];
            smoothZ[i] = buf.dirZ[i];
            return;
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

    private static boolean isRiverLike(byte kind) {
        return kind == HydroTileData.WATER_RIVER || kind == HydroTileData.WATER_WATERFALL;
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