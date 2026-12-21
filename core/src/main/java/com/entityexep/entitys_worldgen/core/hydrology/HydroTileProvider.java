package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.macro.MacroSample;
import com.entityexep.entitys_worldgen.core.macro.MacroTerrainSampler;
import com.entityexep.entitys_worldgen.core.macro.MegaLandmarkField;
import com.entityexep.entitys_worldgen.core.tile.BoundedTileCache;
import com.entityexep.entitys_worldgen.core.tile.TileKey;

/**
 * Thread-safe, bounded-RAM provider for eroded hydrology tiles using the Tile + Halo pattern:
 * - Core tile: 256 x 256 cells at 16-block spacing = 4096 x 4096 blocks (~1.64 MB retained)
 * - Halo margin: +128 cells (+2048 blocks per side) -> 8192 x 8192 block temporary solver window
 * Temporary solver buffers are freed immediately after trimming to protect 16 GB RAM budgets.
 */
public final class HydroTileProvider {

    public static final int DEFAULT_CORE_SIZE = 256;
    public static final int DEFAULT_HALO_SIZE = 128;
    public static final int DEFAULT_STEP_BLOCKS = 16;
    public static final int DEFAULT_CACHE_BUDGET_MB = 128;

    private final long worldSeed;
    private final WorldPresetConfig config;
    private final MacroTerrainSampler macroSampler;
    private final MegaLandmarkField megaLandmarks;
    private final int coreSize;
    private final int haloSize;
    private final int stepBlocks;
    private final int tileSizeBlocks;
    private final BoundedTileCache<HydroTileData> cache;

    public HydroTileProvider(long worldSeed, WorldPresetConfig config) {
        this(worldSeed, config, DEFAULT_CORE_SIZE, DEFAULT_HALO_SIZE, DEFAULT_STEP_BLOCKS, DEFAULT_CACHE_BUDGET_MB);
    }

    public HydroTileProvider(
            long worldSeed,
            WorldPresetConfig config,
            int coreSize,
            int haloSize,
            int stepBlocks,
            int cacheBudgetMb
    ) {
        this.worldSeed = worldSeed;
        this.config = config;
        this.macroSampler = new MacroTerrainSampler(worldSeed, config);
        this.megaLandmarks = new MegaLandmarkField(worldSeed, config.heightRange());
        this.coreSize = coreSize;
        this.haloSize = haloSize;
        this.stepBlocks = stepBlocks;
        this.tileSizeBlocks = coreSize * stepBlocks;
        this.cache = BoundedTileCache.withBudgetMb(cacheBudgetMb, HydroTileData::estimatedBytes);
    }

    public long worldSeed() {
        return worldSeed;
    }

    public WorldPresetConfig config() {
        return config;
    }

    public int coreSize() {
        return coreSize;
    }

    public int stepBlocks() {
        return stepBlocks;
    }

    public int tileSizeBlocks() {
        return tileSizeBlocks;
    }

    public BoundedTileCache<HydroTileData> cache() {
        return cache;
    }

    public MacroTerrainSampler macroSampler() {
        return macroSampler;
    }

    public HydroTileData getTile(int tileX, int tileZ) {
        long key = TileKey.pack(tileX, tileZ);
        return cache.getOrCompute(key, k -> buildTile(TileKey.unpackX(k), TileKey.unpackZ(k)));
    }

    public HydroTileData getTileForBlock(int blockX, int blockZ) {
        return getTile(TileKey.worldToTile(blockX, tileSizeBlocks), TileKey.worldToTile(blockZ, tileSizeBlocks));
    }

    private HydroTileData buildTile(int tileX, int tileZ) {
        int totalSize = coreSize + haloSize * 2;
        HydrologySolver.WorkBuffers buf = new HydrologySolver.WorkBuffers(totalSize);
        MacroTerrainSampler.Scratch macroScratch = new MacroTerrainSampler.Scratch();

        int coreOriginX = tileX * tileSizeBlocks;
        int coreOriginZ = tileZ * tileSizeBlocks;
        int windowOriginX = coreOriginX - haloSize * stepBlocks;
        int windowOriginZ = coreOriginZ - haloSize * stepBlocks;
        float maxBlockY = config.heightRange().maxBlockY() - 8.0f;

        for (int gz = 0; gz < totalSize; gz++) {
            double wz = windowOriginZ + (double) gz * stepBlocks;
            int row = gz * totalSize;
            for (int gx = 0; gx < totalSize; gx++) {
                double wx = windowOriginX + (double) gx * stepBlocks;
                MacroSample s = macroSampler.sample(wx, wz, macroScratch);
                float landmarkLift = megaLandmarks.evaluateLift(
                        wx, wz, s.height(), s.continentalness(), s.mountainBelt(), s.geothermalHeat()
                );
                float combinedHeight = Math.min(maxBlockY, s.height() + landmarkLift);

                int idx = row + gx;
                buf.rawHeight[idx] = combinedHeight;
                buf.moisture[idx] = s.moisture();
                buf.temperature[idx] = s.temperature();
                buf.provinceOrdinal[idx] = ThermalAndStreamPowerEroder.provinceOrdinal(s.rockProvince());
            }
        }

        HydrologySolver.solve(buf, config, stepBlocks);
        return trimCore(tileX, tileZ, buf, totalSize);
    }

    private HydroTileData trimCore(int tileX, int tileZ, HydrologySolver.WorkBuffers buf, int totalSize) {
        int coreCells = coreSize * coreSize;
        float[] height = new float[coreCells];
        float[] waterSurface = new float[coreCells];
        float[] flowAccum = new float[coreCells];
        float[] flowDirX = new float[coreCells];
        float[] flowDirZ = new float[coreCells];
        float[] erosionDelta = new float[coreCells];
        byte[] waterKind = new byte[coreCells];

        for (int lz = 0; lz < coreSize; lz++) {
            int srcRow = (lz + haloSize) * totalSize + haloSize;
            int dstRow = lz * coreSize;
            System.arraycopy(buf.height, srcRow, height, dstRow, coreSize);
            System.arraycopy(buf.waterSurface, srcRow, waterSurface, dstRow, coreSize);
            System.arraycopy(buf.flux, srcRow, flowAccum, dstRow, coreSize);
            System.arraycopy(buf.dirX, srcRow, flowDirX, dstRow, coreSize);
            System.arraycopy(buf.dirZ, srcRow, flowDirZ, dstRow, coreSize);
            System.arraycopy(buf.waterKind, srcRow, waterKind, dstRow, coreSize);

            for (int lx = 0; lx < coreSize; lx++) {
                int sIdx = srcRow + lx;
                erosionDelta[dstRow + lx] = buf.height[sIdx] - buf.rawHeight[sIdx];
            }
        }

        return new HydroTileData(tileX, tileZ, coreSize, stepBlocks,
                height, waterSurface, flowAccum, flowDirX, flowDirZ, erosionDelta, waterKind);
    }
}