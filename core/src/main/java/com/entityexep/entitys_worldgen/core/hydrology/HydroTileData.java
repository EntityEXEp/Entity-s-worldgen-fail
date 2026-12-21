package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.math.SeededHash;

/**
 * Immutable-by-contract primitive storage for one trimmed hydrology tile core.
 * Default core layout: 256 x 256 cells at 16-block spacing = 4096 x 4096 blocks (~1.64 MB).
 */
public final class HydroTileData {

    public static final byte WATER_DRY = 0;
    public static final byte WATER_OCEAN = 1;
    public static final byte WATER_LAKE = 2;
    public static final byte WATER_RIVER = 3;
    public static final byte WATER_WATERFALL = 4;

    public final int tileX;
    public final int tileZ;
    public final int gridSize;
    public final int stepBlocks;
    public final int originBlockX;
    public final int originBlockZ;

    public final float[] height;
    public final float[] waterSurface;
    public final float[] flowAccum;
    public final float[] flowDirX;
    public final float[] flowDirZ;
    public final float[] erosionDelta;
    public final byte[] waterKind;

    public HydroTileData(
            int tileX,
            int tileZ,
            int gridSize,
            int stepBlocks,
            float[] height,
            float[] waterSurface,
            float[] flowAccum,
            float[] flowDirX,
            float[] flowDirZ,
            float[] erosionDelta,
            byte[] waterKind
    ) {
        this.tileX = tileX;
        this.tileZ = tileZ;
        this.gridSize = gridSize;
        this.stepBlocks = stepBlocks;
        this.originBlockX = tileX * gridSize * stepBlocks;
        this.originBlockZ = tileZ * gridSize * stepBlocks;
        this.height = height;
        this.waterSurface = waterSurface;
        this.flowAccum = flowAccum;
        this.flowDirX = flowDirX;
        this.flowDirZ = flowDirZ;
        this.erosionDelta = erosionDelta;
        this.waterKind = waterKind;
    }

    public int index(int localX, int localZ) {
        return localZ * gridSize + localX;
    }

    /**
     * Exact retained payload estimate used by BoundedTileCache byte-budget eviction.
     */
    public long estimatedBytes() {
        long cells = (long) gridSize * gridSize;
        return 128L + cells * (6L * 4L + 1L);
    }

    /**
     * Bilinear height query within this tile core (clamped strictly to core edges).
     */
    public float sampleHeightBilinear(double worldX, double worldZ) {
        double gx = Math.clamp((worldX - originBlockX) / stepBlocks, 0.0, gridSize - 1.0001);
        double gz = Math.clamp((worldZ - originBlockZ) / stepBlocks, 0.0, gridSize - 1.0001);
        int x0 = (int) gx;
        int z0 = (int) gz;
        int x1 = Math.min(gridSize - 1, x0 + 1);
        int z1 = Math.min(gridSize - 1, z0 + 1);
        double tx = gx - x0;
        double tz = gz - z0;

        float h00 = height[z0 * gridSize + x0];
        float h10 = height[z0 * gridSize + x1];
        float h01 = height[z1 * gridSize + x0];
        float h11 = height[z1 * gridSize + x1];

        double top = SeededHash.lerp(h00, h10, tx);
        double bot = SeededHash.lerp(h01, h11, tx);
        return (float) SeededHash.lerp(top, bot, tz);
    }

    /**
     * Computes target river channel width in blocks using Leopold-Maddock downstream hydraulic geometry.
     */
    public static float riverWidthBlocks(float flowFlux, float riverFrequency) {
        if (flowFlux < 3.5f || riverFrequency <= 0.0f) {
            return 0.0f;
        }
        double scaled = Math.max(0.0, flowFlux * riverFrequency);
        double width = 1.6 * Math.pow(scaled, 0.44);
        return (float) Math.clamp(width, 2.0, 42.0);
    }

    /**
     * Computes target river water depth in blocks (at least 2 blocks once valley-river scale begins).
     */
    public static float riverDepthBlocks(float flowFlux, float riverFrequency) {
        if (flowFlux < 3.5f || riverFrequency <= 0.0f) {
            return 0.0f;
        }
        double scaled = Math.max(0.0, flowFlux * riverFrequency);
        double depth = 0.72 * Math.pow(scaled, 0.34);
        return (float) Math.clamp(depth, 1.0, 8.5);
    }
}