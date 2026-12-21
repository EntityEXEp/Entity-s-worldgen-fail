package com.entityexep.entitys_worldgen.core.sampler;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileProvider;
import com.entityexep.entitys_worldgen.core.hydrology.HydrologySolver;
import com.entityexep.entitys_worldgen.core.macro.MacroSample;
import com.entityexep.entitys_worldgen.core.macro.MacroTerrainSampler;
import com.entityexep.entitys_worldgen.core.macro.MegaLandmarkField;
import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise.FractalSpec;
import com.entityexep.entitys_worldgen.core.tile.TileKey;

/**
 * Thread-safe 1:1 block-resolution terrain facade combining:
 * - A 4-slot caller-local tile cache inside {@link Scratch}
 * - Exact macro terrain, broad piedmont mountains, and mega-landmarks
 * - Cross-tile seamlessly interpolated Stream Power / thermal erosion deltas
 * - Organic 4-neighbor lakes and truly vanilla-like flat rivers:
 *   * Lowland/valley rivers snap cleanly to a single glass-flat seaLevel (y = 63)
 *     carved smoothly into gentle banks -> zero diagonal staircases, zero water walls, zero beach dams
 *   * Highland mountain streams stay narrow inside carved rock notches
 */
public final class WorldTerrainSampler {

    private static final float LOWLAND_FLAT_BAND = 22.0f;

    private final long worldSeed;
    private final WorldPresetConfig config;
    private final HeightRange range;
    private final HydroTileProvider tileProvider;
    private final MacroTerrainSampler macroSampler;
    private final MegaLandmarkField megaLandmarks;
    private final float riverThreshold;
    private final long seedMeander;
    private final FractalSpec specMeander;
    private final int step;
    private final int coreSize;

    public WorldTerrainSampler(long worldSeed, WorldPresetConfig config) {
        this(worldSeed, config, HydroTileProvider.DEFAULT_CACHE_BUDGET_MB);
    }

    public WorldTerrainSampler(long worldSeed, WorldPresetConfig config, int cacheBudgetMb) {
        this.worldSeed = worldSeed;
        this.config = config;
        this.range = config.heightRange();
        this.tileProvider = new HydroTileProvider(
                worldSeed,
                config,
                HydroTileProvider.DEFAULT_CORE_SIZE,
                HydroTileProvider.DEFAULT_HALO_SIZE,
                HydroTileProvider.DEFAULT_STEP_BLOCKS,
                cacheBudgetMb
        );
        this.macroSampler = tileProvider.macroSampler();
        this.megaLandmarks = new MegaLandmarkField(worldSeed, range);
        this.riverThreshold = HydrologySolver.computeRiverThreshold(config);
        this.seedMeander = SeededHash.deriveSeed(worldSeed, 8001L);
        this.specMeander = FractalSpec.fbm(2, 1.0 / 160.0, 2.0, 0.40);
        this.step = tileProvider.stepBlocks();
        this.coreSize = tileProvider.coreSize();
    }

    public long worldSeed() {
        return worldSeed;
    }

    public WorldPresetConfig config() {
        return config;
    }

    public HeightRange heightRange() {
        return range;
    }

    public HydroTileProvider tileProvider() {
        return tileProvider;
    }

    public static final class Scratch {
        final MacroTerrainSampler.Scratch macro = new MacroTerrainSampler.Scratch();
        final long[] tileKeys = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
        final HydroTileData[] tiles = new HydroTileData[4];
        int nextEvictSlot;

        HydroTileData resolveTile(HydroTileProvider provider, int tileX, int tileZ) {
            long key = TileKey.pack(tileX, tileZ);
            for (int i = 0; i < 4; i++) {
                if (tileKeys[i] == key && tiles[i] != null) {
                    return tiles[i];
                }
            }
            HydroTileData loaded = provider.getTile(tileX, tileZ);
            int slot = nextEvictSlot;
            nextEvictSlot = (nextEvictSlot + 1) & 3;
            tileKeys[slot] = key;
            tiles[slot] = loaded;
            return loaded;
        }
    }

    private static final class RiverBlend {
        boolean found;
        float smoothNormDist = Float.MAX_VALUE;
        float bestNormDist = Float.MAX_VALUE;
        float weightSum;
        float weightedDepth;
        float weightedFlux;
        float weightedDirX;
        float weightedDirZ;
        float bestWaterY;
        byte dominantKind = HydroTileData.WATER_DRY;
    }

    public void sampleColumn(int blockX, int blockZ, Scratch scratch, SurfaceColumn out) {
        MacroSample macro = macroSampler.sample(blockX, blockZ, scratch.macro);
        float landmarkLift = megaLandmarks.evaluateLift(
                blockX, blockZ, macro.height(), macro.continentalness(), macro.mountainBelt(), macro.geothermalHeat()
        );
        float baseRaw = Math.clamp(macro.height() + landmarkLift, range.minY() + 10.0f, range.maxBlockY() - 8.0f);

        float erosionDelta = sampleErosionDeltaBilinear(blockX, blockZ, scratch);
        float hybridHeight = Math.clamp(baseRaw + erosionDelta, range.minY() + 10.0f, range.maxBlockY() - 8.0f);

        out.baseHeight = hybridHeight;
        out.surfaceHeight = hybridHeight;
        out.waterSurface = hybridHeight;
        out.riverDepth = 0.0f;
        out.flowFlux = 0.0f;
        out.flowDirX = 0.0f;
        out.flowDirZ = 0.0f;
        out.temperature = macro.temperature();
        out.moisture = macro.moisture();
        out.continentalness = macro.continentalness();
        out.mountainBelt = macro.mountainBelt();
        out.geothermalHeat = macro.geothermalHeat();
        out.volcanicMask = macro.volcanicMask();
        out.crystalMask = macro.crystalMask();
        out.rockProvince = macro.rockProvince();
        out.biome = macro.biome();
        out.waterKind = HydroTileData.WATER_DRY;

        float sea = range.seaLevel();
        if (config.modules().hydrologyEnabled()) {
            applyLakeSurface(blockX, blockZ, sea, scratch, out);
            applyVanillaLikeRiverChannel(blockX, blockZ, sea, scratch, out);
        }

        if (out.waterKind == HydroTileData.WATER_DRY && out.surfaceHeight < sea) {
            out.waterKind = HydroTileData.WATER_OCEAN;
            out.waterSurface = sea;
        }
    }

    public float sampleSurfaceHeightFloat(int blockX, int blockZ, Scratch scratch, SurfaceColumn tmp) {
        sampleColumn(blockX, blockZ, scratch, tmp);
        return tmp.surfaceHeight;
    }

    public int sampleTopSolidOrWaterY(int blockX, int blockZ, boolean includeWater, Scratch scratch, SurfaceColumn tmp) {
        sampleColumn(blockX, blockZ, scratch, tmp);
        if (includeWater && tmp.waterSurface > tmp.surfaceHeight) {
            return tmp.waterBlockY();
        }
        return tmp.surfaceBlockY();
    }

    public MacroSample sampleMacro(int blockX, int blockZ) {
        return macroSampler.sample(blockX, blockZ);
    }

    private float sampleErosionDeltaBilinear(int blockX, int blockZ, Scratch scratch) {
        double gx = (double) blockX / step;
        double gz = (double) blockZ / step;
        int x0 = SeededHash.fastFloor(gx);
        int z0 = SeededHash.fastFloor(gz);
        double tx = gx - x0;
        double tz = gz - z0;

        float d00 = readErosionDelta(x0, z0, scratch);
        float d10 = readErosionDelta(x0 + 1, z0, scratch);
        float d01 = readErosionDelta(x0, z0 + 1, scratch);
        float d11 = readErosionDelta(x0 + 1, z0 + 1, scratch);

        double top = SeededHash.lerp(d00, d10, tx);
        double bot = SeededHash.lerp(d01, d11, tx);
        return (float) SeededHash.lerp(top, bot, tz);
    }

    private float readErosionDelta(int cellX, int cellZ, Scratch scratch) {
        HydroTileData tile = scratch.resolveTile(tileProvider, Math.floorDiv(cellX, coreSize), Math.floorDiv(cellZ, coreSize));
        return tile.erosionDelta[tile.index(Math.floorMod(cellX, coreSize), Math.floorMod(cellZ, coreSize))];
    }

    private void applyLakeSurface(int blockX, int blockZ, float sea, Scratch scratch, SurfaceColumn out) {
        double gx = (double) blockX / step;
        double gz = (double) blockZ / step;
        int x0 = SeededHash.fastFloor(gx);
        int z0 = SeededHash.fastFloor(gz);

        float bestDistSq = Float.MAX_VALUE;
        float lakeWs = -1.0f;

        for (int dz = 0; dz <= 1; dz++) {
            int cz = z0 + dz;
            for (int dx = 0; dx <= 1; dx++) {
                int cx = x0 + dx;
                HydroTileData tile = scratch.resolveTile(tileProvider, Math.floorDiv(cx, coreSize), Math.floorDiv(cz, coreSize));
                int idx = tile.index(Math.floorMod(cx, coreSize), Math.floorMod(cz, coreSize));
                if (tile.waterKind[idx] != HydroTileData.WATER_LAKE) {
                    continue;
                }
                float cdx = (float) (cx * step - blockX);
                float cdz = (float) (cz * step - blockZ);
                float distSq = cdx * cdx + cdz * cdz;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    lakeWs = tile.waterSurface[idx];
                }
            }
        }

        if (lakeWs > sea && out.surfaceHeight < lakeWs - 0.1f) {
            out.waterSurface = (float) Math.floor(lakeWs);
            out.waterKind = HydroTileData.WATER_LAKE;
        }
    }

    private void applyVanillaLikeRiverChannel(int blockX, int blockZ, float sea, Scratch scratch, SurfaceColumn out) {
        if (out.baseHeight < sea) {
            return;
        }

        int centerCellX = Math.round((float) blockX / step);
        int centerCellZ = Math.round((float) blockZ / step);
        float meanderRaw = (float) SimplexNoise.fbm2D(blockX, blockZ, seedMeander, specMeander);
        RiverBlend blend = new RiverBlend();

        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                accumulateRiverCell(centerCellX + dx, centerCellZ + dz, blockX, blockZ, sea, meanderRaw, scratch, blend);
            }
        }

        if (!blend.found || blend.weightSum <= 1e-5f || blend.smoothNormDist >= 3.4f) {
            return;
        }

        float invW = 1.0f / blend.weightSum;
        float baseDepth = blend.weightedDepth * invW;
        float flux = blend.weightedFlux * invW;

        // Lowland & coastal valleys share ONE exact flat water level (seaLevel = 63) so vanilla
        // water renders glass-smooth across the entire width and merges cleanly into the ocean.
        boolean isLowlandRiver = blend.bestWaterY <= sea + LOWLAND_FLAT_BAND || out.baseHeight <= sea + 16.0f;
        float waterY = isLowlandRiver ? sea : (float) Math.floor(blend.bestWaterY);
        float effectiveDepth = isLowlandRiver ? Math.max(1.8f, baseDepth) : 1.1f;

        float normDist = blend.smoothNormDist;
        if (normDist < 1.0f) {
            float profile = 1.0f - normDist * normDist;
            float bedTarget = waterY - Math.max(1.0f, effectiveDepth * (0.35f + 0.65f * profile));
            out.surfaceHeight = Math.min(out.surfaceHeight, bedTarget);
            out.waterSurface = Math.max(out.waterSurface, waterY);
            out.riverDepth = Math.max(0.0f, out.waterSurface - out.surfaceHeight);
            out.flowFlux = flux;
            float dirLen = (float) Math.sqrt(blend.weightedDirX * blend.weightedDirX + blend.weightedDirZ * blend.weightedDirZ);
            if (dirLen > 1e-4f) {
                out.flowDirX = blend.weightedDirX / dirLen;
                out.flowDirZ = blend.weightedDirZ / dirLen;
            }
            out.waterKind = isLowlandRiver ? HydroTileData.WATER_RIVER : blend.dominantKind;
        } else {
            // Smooth continuous valley bank tapering down into the river rim (no square walls or beach dams).
            double bankT = SeededHash.smootherstep(1.0, 3.4, normDist);
            float rimY = waterY + 0.55f;
            float carved = (float) SeededHash.lerp(rimY, out.surfaceHeight, bankT);
            out.surfaceHeight = Math.min(out.surfaceHeight, carved);
            if (normDist < 1.35f) {
                out.flowFlux = Math.max(out.flowFlux, 1.0f);
            }
        }
    }

    @SuppressWarnings("java:S107")
    private void accumulateRiverCell(
            int cx,
            int cz,
            int blockX,
            int blockZ,
            float sea,
            float meanderRaw,
            Scratch scratch,
            RiverBlend blend
    ) {
        HydroTileData tile = scratch.resolveTile(tileProvider, Math.floorDiv(cx, coreSize), Math.floorDiv(cz, coreSize));
        int idx = tile.index(Math.floorMod(cx, coreSize), Math.floorMod(cz, coreSize));
        byte kind = tile.waterKind[idx];
        if (kind != HydroTileData.WATER_RIVER && kind != HydroTileData.WATER_WATERFALL) {
            return;
        }

        float flux = tile.flowAccum[idx];
        float width = HydrologySolver.channelWidthBlocks(flux, riverThreshold);
        if (width <= 0.0f) {
            return;
        }

        float ws0 = tile.waterSurface[idx];
        boolean lowland = ws0 <= sea + LOWLAND_FLAT_BAND;
        float halfWidth = lowland
                ? Math.max(2.6f, width * 0.55f)
                : Math.clamp(width * 0.30f, 1.6f, 2.6f);

        float vx = tile.flowDirX[idx];
        float vz = tile.flowDirZ[idx];
        float startX = (float) cx * step;
        float startZ = (float) cz * step;
        float segDx = vx * step;
        float segDz = vz * step;
        float segLenSq = segDx * segDx + segDz * segDz;
        float t = segLenSq > 1e-4f
                ? Math.clamp(((blockX - startX) * segDx + (blockZ - startZ) * segDz) / segLenSq, 0.0f, 1.0f)
                : 0.0f;

        float projX = startX + segDx * t;
        float projZ = startZ + segDz * t;
        if (lowland && width >= 6.0f) {
            float wiggle = meanderRaw * Math.min(3.0f, width * 0.16f);
            projX += -vz * wiggle;
            projZ += vx * wiggle;
        }

        float ox = blockX - projX;
        float oz = blockZ - projZ;
        float normDist = (float) Math.sqrt(ox * ox + oz * oz) / halfWidth;
        if (normDist >= 3.6f) {
            return;
        }

        blend.smoothNormDist = blend.found
                ? smoothMin(blend.smoothNormDist, normDist, 0.45f)
                : normDist;
        blend.found = true;

        float w = (float) Math.exp(-1.8 * normDist * normDist);
        blend.weightSum += w;
        blend.weightedDepth += w * HydrologySolver.channelDepthBlocks(flux, riverThreshold);
        blend.weightedFlux += w * flux;
        blend.weightedDirX += w * vx;
        blend.weightedDirZ += w * vz;

        // Track ONLY the single closest centerline waterY (no cross-width Gaussian mixing of differing elevations!).
        if (normDist < blend.bestNormDist) {
            blend.bestNormDist = normDist;
            blend.bestWaterY = lowland ? sea : Math.max(sea, ws0);
            blend.dominantKind = kind;
        }
    }

    private static float smoothMin(float a, float b, float k) {
        float h = Math.clamp(0.5f + 0.5f * (b - a) / k, 0.0f, 1.0f);
        return b + (a - b) * h - k * h * (1.0f - h);
    }
}