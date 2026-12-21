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
 * - A 4-slot caller-local tile cache and reusable river accumulator inside {@link Scratch}
 * - Exact macro terrain, varied mountain archetypes, and mega-landmarks
 * - Cross-tile seamlessly interpolated FastScape / thermal erosion deltas
 * - Organic 4-neighbor lakes and flush river channels whose water level is sampled bilinearly
 *   at the projected centerline and actual channel rims so water stays flat across the width
 *   and follows the slope smoothly from t=0 to t=1
 */
public final class WorldTerrainSampler {

    private static final int RIVER_SEARCH_RADIUS = 2;
    private static final float MAX_LOWLAND_HALF_WIDTH = 12.5f;
    private static final float MAX_BANK_WIDTH = 7.5f;
    private static final float MAX_MEANDER_AMP = 2.5f;
    private static final float OCEAN_MOUTH_FADE_DEPTH = 8.0f;
    private static final float LOW_WATER_SNAP_MARGIN = 1.5f;
    private static final float BANK_SEAL_WIDTH = 2.0f;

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
        final RiverBlend riverBlend = new RiverBlend();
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
        boolean meanderReady;
        float meanderRaw;
        float smoothEdgeDist;
        float bestEdgeDist;
        float bestHalfWidth;
        float bestWaterY;
        float weightSum;
        float weightedDepth;
        float weightedFlux;
        float weightedLowlandT;
        float weightedBankWidth;
        float weightedDirX;
        float weightedDirZ;
        byte dominantKind;

        void reset() {
            this.found = false;
            this.meanderReady = false;
            this.meanderRaw = 0.0f;
            this.smoothEdgeDist = Float.MAX_VALUE;
            this.bestEdgeDist = Float.MAX_VALUE;
            this.bestHalfWidth = 2.0f;
            this.bestWaterY = 0.0f;
            this.weightSum = 0.0f;
            this.weightedDepth = 0.0f;
            this.weightedFlux = 0.0f;
            this.weightedLowlandT = 0.0f;
            this.weightedBankWidth = 4.0f;
            this.weightedDirX = 0.0f;
            this.weightedDirZ = 0.0f;
            this.dominantKind = HydroTileData.WATER_DRY;
        }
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

        float sea = (float) range.seaLevel();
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

    public MacroSample sampleMacro(int blockX, int blockZ, MacroTerrainSampler.Scratch scratch) {
        return macroSampler.sample(blockX, blockZ, scratch);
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

    private float readTileHeight(int cellX, int cellZ, Scratch scratch) {
        HydroTileData tile = scratch.resolveTile(tileProvider, Math.floorDiv(cellX, coreSize), Math.floorDiv(cellZ, coreSize));
        return tile.height[tile.index(Math.floorMod(cellX, coreSize), Math.floorMod(cellZ, coreSize))];
    }

    private float sampleTileHeightBilinear(float worldX, float worldZ, Scratch scratch) {
        double gx = (double) worldX / step;
        double gz = (double) worldZ / step;
        int x0 = SeededHash.fastFloor(gx);
        int z0 = SeededHash.fastFloor(gz);
        double tx = gx - x0;
        double tz = gz - z0;

        float h00 = readTileHeight(x0, z0, scratch);
        float h10 = readTileHeight(x0 + 1, z0, scratch);
        float h01 = readTileHeight(x0, z0 + 1, scratch);
        float h11 = readTileHeight(x0 + 1, z0 + 1, scratch);

        double top = SeededHash.lerp(h00, h10, tx);
        double bot = SeededHash.lerp(h01, h11, tx);
        return (float) SeededHash.lerp(top, bot, tz);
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
                float cdx = cx * step - blockX;
                float cdz = cz * step - blockZ;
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
        if (out.baseHeight < sea - OCEAN_MOUTH_FADE_DEPTH) {
            return;
        }

        int centerCellX = Math.round((float) blockX / step);
        int centerCellZ = Math.round((float) blockZ / step);
        RiverBlend blend = scratch.riverBlend;
        blend.reset();

        for (int dz = -RIVER_SEARCH_RADIUS; dz <= RIVER_SEARCH_RADIUS; dz++) {
            for (int dx = -RIVER_SEARCH_RADIUS; dx <= RIVER_SEARCH_RADIUS; dx++) {
                accumulateRiverCell(centerCellX + dx, centerCellZ + dz, blockX, blockZ, sea, scratch, blend);
            }
        }

        if (!blend.found || blend.weightSum <= 1e-5f) {
            return;
        }
        applyRiverBedOrBank(blend, sea, out);
    }

    private static void applyRiverBedOrBank(RiverBlend blend, float sea, SurfaceColumn out) {
        float invW = 1.0f / blend.weightSum;
        float bankWidth = blend.weightedBankWidth * invW;
        float edgeDist = blend.smoothEdgeDist;
        if (edgeDist >= bankWidth) {
            return;
        }

        float baseDepth = blend.weightedDepth * invW;
        float flux = blend.weightedFlux * invW;
        float lowlandT = blend.weightedLowlandT * invW;

        // Water level is uniform across the entire cross-section (sampled on un-meandered centerline + rims).
        boolean nearSea = blend.bestWaterY <= sea + LOW_WATER_SNAP_MARGIN;
        float waterY = nearSea ? sea : (float) Math.floor(blend.bestWaterY);

        float highlandDepth = Math.clamp(baseDepth * 0.55f, 1.0f, 1.6f);
        float effectiveDepth = SeededHash.lerp(highlandDepth, Math.max(1.8f, baseDepth), lowlandT);
        float mouthFade = (float) SeededHash.smoothstep(sea - OCEAN_MOUTH_FADE_DEPTH, sea, out.baseHeight);

        if (edgeDist < 0.0f) {
            carveChannelBed(blend, sea, waterY, effectiveDepth, mouthFade, flux, nearSea, out);
        } else if (out.baseHeight >= sea) {
            shapeChannelBank(edgeDist, bankWidth, waterY, out);
        }
    }

    @SuppressWarnings("java:S107")
    private static void carveChannelBed(
            RiverBlend blend,
            float sea,
            float waterY,
            float effectiveDepth,
            float mouthFade,
            float flux,
            boolean nearSea,
            SurfaceColumn out
    ) {
        float u = SeededHash.clamp01(-blend.smoothEdgeDist / Math.max(0.5f, blend.bestHalfWidth));
        float profile = u * (2.0f - u);
        float bedTarget = waterY - Math.max(1.0f, effectiveDepth * (0.30f + 0.70f * profile));
        float carvedBed = SeededHash.lerp(out.surfaceHeight, Math.min(out.surfaceHeight, bedTarget), mouthFade);
        out.surfaceHeight = Math.min(out.surfaceHeight, carvedBed);

        if (out.baseHeight < sea) {
            return;
        }
        out.waterSurface = Math.max(out.waterSurface, waterY);
        out.riverDepth = Math.max(0.0f, out.waterSurface - out.surfaceHeight);
        out.flowFlux = flux;
        float dirLen = (float) Math.sqrt(blend.weightedDirX * blend.weightedDirX + blend.weightedDirZ * blend.weightedDirZ);
        if (dirLen > 1e-4f) {
            out.flowDirX = blend.weightedDirX / dirLen;
            out.flowDirZ = blend.weightedDirZ / dirLen;
        }
        out.waterKind = nearSea ? HydroTileData.WATER_RIVER : blend.dominantKind;
    }

    private static void shapeChannelBank(float edgeDist, float bankWidth, float waterY, SurfaceColumn out) {
        double bankT = SeededHash.smootherstep(0.0, bankWidth, edgeDist);
        float rimY = Math.min(out.surfaceHeight, waterY + 0.55f);
        float carved = (float) SeededHash.lerp(rimY, out.surfaceHeight, bankT);
        out.surfaceHeight = Math.min(out.surfaceHeight, carved);

        if (edgeDist < BANK_SEAL_WIDTH && out.surfaceHeight < waterY + 0.45f && out.baseHeight >= waterY - 1.5f) {
            float sealT = 1.0f - edgeDist / BANK_SEAL_WIDTH;
            out.surfaceHeight = Math.max(out.surfaceHeight, SeededHash.lerp(out.surfaceHeight, waterY + 0.45f, sealT));
        }
        if (edgeDist < 1.8f) {
            out.flowFlux = Math.max(out.flowFlux, 1.0f);
        }
    }

    @SuppressWarnings("java:S107")
    private void accumulateRiverCell(
            int cx,
            int cz,
            int blockX,
            int blockZ,
            float sea,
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
        float lowlandT = (float) SeededHash.smootherstep(sea + 32.0, sea + 8.0, ws0);
        float lowlandHalf = Math.clamp(width * 0.50f, 2.5f, MAX_LOWLAND_HALF_WIDTH);
        float highlandHalf = Math.clamp(width * 0.28f, 1.5f, 2.8f);
        float halfWidth = SeededHash.lerp(highlandHalf, lowlandHalf, lowlandT);
        float bankWidth = Math.clamp(halfWidth * 0.85f, 3.5f, MAX_BANK_WIDTH);

        float vx = tile.flowDirX[idx];
        float vz = tile.flowDirZ[idx];
        float startX = cx * step;
        float startZ = cz * step;
        float segDx = vx * step;
        float segDz = vz * step;
        float segLenSq = segDx * segDx + segDz * segDz;
        float t = segLenSq > 1e-4f
                ? Math.clamp(((blockX - startX) * segDx + (blockZ - startZ) * segDz) / segLenSq, 0.0f, 1.0f)
                : 0.0f;

        float baseProjX = startX + segDx * t;
        float baseProjZ = startZ + segDz * t;
        float projX = baseProjX;
        float projZ = baseProjZ;

        float meanderScale = Math.min(MAX_MEANDER_AMP, width * 0.14f)
                * lowlandT
                * (float) SeededHash.smoothstep(3.5, 8.0, width);
        if (meanderScale > 0.05f) {
            if (!blend.meanderReady) {
                blend.meanderRaw = (float) SimplexNoise.fbm2D(blockX, blockZ, seedMeander, specMeander);
                blend.meanderReady = true;
            }
            float wiggle = blend.meanderRaw * meanderScale;
            projX += -vz * wiggle;
            projZ += vx * wiggle;
        }

        float ox = blockX - projX;
        float oz = blockZ - projZ;
        float maxReach = halfWidth + bankWidth + 0.5f;
        float distSq = ox * ox + oz * oz;
        if (distSq >= maxReach * maxReach) {
            return;
        }

        float dist = (float) Math.sqrt(distSq);
        float edgeDist = dist - halfWidth;

        blend.smoothEdgeDist = blend.found
                ? smoothMin(blend.smoothEdgeDist, edgeDist, 1.2f)
                : edgeDist;
        blend.found = true;

        float normDist = dist / Math.max(0.5f, halfWidth);
        float w = (float) Math.exp(-1.5 * normDist * normDist);
        blend.weightSum += w;
        blend.weightedDepth += w * HydrologySolver.channelDepthBlocks(flux, riverThreshold);
        blend.weightedFlux += w * flux;
        blend.weightedLowlandT += w * lowlandT;
        blend.weightedBankWidth += w * bankWidth;
        blend.weightedDirX += w * vx;
        blend.weightedDirZ += w * vz;

        if (edgeDist < blend.bestEdgeDist) {
            blend.bestEdgeDist = edgeDist;
            blend.bestHalfWidth = halfWidth;
            blend.bestWaterY = computeFlushChannelWaterY(baseProjX, baseProjZ, vx, vz, halfWidth, ws0, sea, scratch);
            blend.dominantKind = kind;
        }
    }

    @SuppressWarnings("java:S107")
    private float computeFlushChannelWaterY(
            float baseProjX,
            float baseProjZ,
            float vx,
            float vz,
            float halfWidth,
            float ws0,
            float sea,
            Scratch scratch
    ) {
        float centerH = sampleTileHeightBilinear(baseProjX, baseProjZ, scratch);
        float rimOffset = Math.min(halfWidth, (float) step);
        float leftH = sampleTileHeightBilinear(baseProjX - vz * rimOffset, baseProjZ + vx * rimOffset, scratch);
        float rightH = sampleTileHeightBilinear(baseProjX + vz * rimOffset, baseProjZ - vx * rimOffset, scratch);
        float bankFloor = Math.min(centerH, Math.min(leftH, rightH));
        return Math.max(sea, Math.min(ws0, bankFloor));
    }

    private static float smoothMin(float a, float b, float k) {
        float h = Math.clamp(0.5f + 0.5f * (b - a) / k, 0.0f, 1.0f);
        return b + (a - b) * h - k * h * (1.0f - h);
    }
}