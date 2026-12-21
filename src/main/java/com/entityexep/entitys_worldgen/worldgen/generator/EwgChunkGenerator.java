package com.entityexep.entitys_worldgen.worldgen.generator;

import com.entityexep.entitys_worldgen.EntitysWorldgen;
import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;
import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;
import com.entityexep.entitys_worldgen.core.sampler.SurfaceColumn;
import com.entityexep.entitys_worldgen.core.sampler.WorldTerrainSampler;
import com.entityexep.entitys_worldgen.worldgen.biome.EwgBiomeSource;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.StructureSet;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Custom CPU-driven ChunkGenerator backed by the pure Java 21 :core engine.
 * Uses symmetric floating-point central-difference slopes, slope-aware karst/coasts,
 * 4-block-deep riverbeds and banks, and caches the 16x16 interior inside buildSurface.
 */
public final class EwgChunkGenerator extends ChunkGenerator {

    public static final MapCodec<EwgChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource),
            Codec.STRING.fieldOf("preset_id").forGetter(g -> g.presetId),
            Codec.INT.optionalFieldOf("cache_budget_mb", 128).forGetter(g -> g.cacheBudgetMb)
    ).apply(instance, EwgChunkGenerator::new));

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState BEDROCK = Blocks.BEDROCK.defaultBlockState();
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();
    private static final BlockState GRANITE = Blocks.GRANITE.defaultBlockState();
    private static final BlockState ANDESITE = Blocks.ANDESITE.defaultBlockState();
    private static final BlockState CALCITE = Blocks.CALCITE.defaultBlockState();
    private static final BlockState DRIPSTONE = Blocks.DRIPSTONE_BLOCK.defaultBlockState();
    private static final BlockState TUFF = Blocks.TUFF.defaultBlockState();
    private static final BlockState BASALT = Blocks.BASALT.defaultBlockState();
    private static final BlockState SANDSTONE = Blocks.SANDSTONE.defaultBlockState();
    private static final BlockState TERRACOTTA = Blocks.TERRACOTTA.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState GRASS_BLOCK = Blocks.GRASS_BLOCK.defaultBlockState();
    private static final BlockState DIRT = Blocks.DIRT.defaultBlockState();
    private static final BlockState COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState();
    private static final BlockState PODZOL = Blocks.PODZOL.defaultBlockState();
    private static final BlockState SAND = Blocks.SAND.defaultBlockState();
    private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();
    private static final BlockState SNOW_BLOCK = Blocks.SNOW_BLOCK.defaultBlockState();
    private static final BlockState PACKED_ICE = Blocks.PACKED_ICE.defaultBlockState();
    private static final BlockState AMETHYST = Blocks.AMETHYST_BLOCK.defaultBlockState();
    private static final BlockState SMOOTH_BASALT = Blocks.SMOOTH_BASALT.defaultBlockState();

    private static final long STRATA_SALT = 0x6F3A9C12E5B47813L;
    private static final long PATCH_SALT = 0x3D91F5A4B7286E01L;

    private final String presetId;
    private final int cacheBudgetMb;
    private final WorldPresetConfig presetConfig;
    private final HeightRange heightRange;

    private final AtomicReference<WorldTerrainSampler> sampler = new AtomicReference<>();
    private final AtomicLong lastChunkGenNanos = new AtomicLong();
    private final AtomicLong generatedChunks = new AtomicLong();
    private final AtomicLong totalChunkGenNanos = new AtomicLong();

    public EwgChunkGenerator(BiomeSource biomeSource, String presetId, int cacheBudgetMb) {
        super(biomeSource);
        this.presetId = presetId;
        this.cacheBudgetMb = Math.clamp(cacheBudgetMb, 32, 1024);
        this.presetConfig = WorldPresetConfig.byId(presetId);
        this.heightRange = presetConfig.heightRange();
    }

    public String presetId() {
        return presetId;
    }

    public WorldPresetConfig presetConfig() {
        return presetConfig;
    }

    public WorldTerrainSampler activeSampler() {
        return sampler.get();
    }

    public double lastChunkMs() {
        return lastChunkGenNanos.get() / 1_000_000.0;
    }

    public double averageChunkMs() {
        long count = generatedChunks.get();
        return count == 0L ? 0.0 : (totalChunkGenNanos.get() / (double) count) / 1_000_000.0;
    }

    public long generatedChunkCount() {
        return generatedChunks.get();
    }

    private WorldTerrainSampler ensureSampler(long seed) {
        WorldTerrainSampler current = this.sampler.get();
        if (current != null && current.worldSeed() == seed) {
            return current;
        }
        synchronized (this) {
            current = this.sampler.get();
            if (current == null || current.worldSeed() != seed) {
                current = new WorldTerrainSampler(seed, presetConfig, cacheBudgetMb);
                this.sampler.set(current);
                if (this.biomeSource instanceof EwgBiomeSource ewgBiomeSource) {
                    ewgBiomeSource.attachSampler(current);
                }
                EntitysWorldgen.LOGGER.info(
                        "Initialized EWG terrain sampler | preset={} | seed={} | y=[{}, {}] | cacheBudget={} MB",
                        presetId, seed, heightRange.minY(), heightRange.maxBlockY(), cacheBudgetMb
                );
            }
            return current;
        }
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    @Override
    public ChunkGeneratorStructureState createState(
            HolderLookup<StructureSet> structureSetLookup,
            RandomState randomState,
            long seed
    ) {
        ensureSampler(seed);
        return super.createState(structureSetLookup, randomState, seed);
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(
            Blender blender,
            RandomState randomState,
            StructureManager structureManager,
            ChunkAccess chunk
    ) {
        return CompletableFuture.supplyAsync(
                Util.wrapThreadWithTaskName("ewg_fill_noise", () -> generateBaseTerrain(chunk)),
                Util.backgroundExecutor()
        );
    }

    private ChunkAccess generateBaseTerrain(ChunkAccess chunk) {
        long startNs = System.nanoTime();
        WorldTerrainSampler active = this.sampler.get();
        if (active == null) {
            return chunk;
        }

        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        int minY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        int sea = heightRange.seaLevel();
        long seed = active.worldSeed();

        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);

        WorldTerrainSampler.Scratch scratch = new WorldTerrainSampler.Scratch();
        SurfaceColumn col = new SurfaceColumn();

        for (int lz = 0; lz < 16; lz++) {
            int wz = chunkMinZ + lz;
            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                active.sampleColumn(wx, wz, scratch, col);

                int surfaceY = Math.clamp(col.surfaceBlockY(), minY + 1, maxY - 1);
                int waterY = Math.clamp(col.waterBlockY(), minY, maxY - 1);
                boolean hasWater = waterY > surfaceY && (col.waterKind != HydroTileData.WATER_DRY || surfaceY < sea);

                fillColumnBulk(chunk, lx, lz, wx, wz, minY, surfaceY, waterY, hasWater, col.rockProvince, seed);

                BlockState topSolid = selectDeepRock(col.rockProvince, surfaceY, wx, wz, seed);
                oceanFloor.update(lx, surfaceY, lz, topSolid);
                worldSurface.update(lx, hasWater ? waterY : surfaceY, lz, hasWater ? WATER : topSolid);
            }
        }

        long elapsed = System.nanoTime() - startNs;
        lastChunkGenNanos.set(elapsed);
        totalChunkGenNanos.addAndGet(elapsed);
        generatedChunks.incrementAndGet();
        return chunk;
    }

    @SuppressWarnings("java:S107")
    private static void fillColumnBulk(
            ChunkAccess chunk,
            int lx,
            int lz,
            int wx,
            int wz,
            int minY,
            int surfaceY,
            int waterY,
            boolean hasWater,
            RockProvince province,
            long seed
    ) {
        int topFillY = hasWater ? waterY : surfaceY;
        int minSectionIdx = chunk.getSectionIndex(minY);
        int topSectionIdx = chunk.getSectionIndex(topFillY);

        for (int secIdx = minSectionIdx; secIdx <= topSectionIdx; secIdx++) {
            LevelChunkSection section = chunk.getSection(secIdx);
            int secBaseY = chunk.getSectionYFromSectionIndex(secIdx) << 4;
            int localStart = Math.max(0, minY - secBaseY);
            int localEnd = Math.min(15, topFillY - secBaseY);

            for (int ly = localStart; ly <= localEnd; ly++) {
                int wy = secBaseY + ly;
                BlockState state;
                if (wy == minY || (wy <= minY + 4 && (SeededHash.hash3D(wx, wy, wz, seed) & 7L) >= (wy - minY) * 2L)) {
                    state = BEDROCK;
                } else if (wy <= surfaceY) {
                    state = selectDeepRock(province, wy, wx, wz, seed);
                } else {
                    state = WATER;
                }
                section.setBlockState(lx, ly, lz, state, false);
            }
        }
    }

    private static BlockState selectDeepRock(RockProvince province, int wy, int wx, int wz, long seed) {
        if (wy <= -6) {
            return DEEPSLATE;
        }
        if (wy <= 2) {
            long h = SeededHash.hash3D(wx, wy, wz, seed) & 15L;
            if (h > (wy + 6) * 2L) {
                return DEEPSLATE;
            }
        }
        int strataBand = wy + (int) Math.round(SimplexNoise.sample2D(wx * 0.015, wz * 0.015, seed ^ STRATA_SALT) * 5.0);
        return switch (province) {
            case GRANITE_SHIELD -> (strataBand & 15) < 4 ? GRANITE : STONE;
            case LIMESTONE_KARST -> strataBand > 48 ? CALCITE : STONE;
            case SEDIMENTARY_BASIN -> (strataBand & 7) < 2 ? SANDSTONE : STONE;
            case BASALT_VOLCANIC -> (strataBand & 7) < 3 ? TUFF : BASALT;
        };
    }

    @Override
    public void buildSurface(
            WorldGenRegion region,
            StructureManager structureManager,
            RandomState randomState,
            ChunkAccess chunk
    ) {
        WorldTerrainSampler active = this.sampler.get();
        if (active == null) {
            return;
        }

        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        int minY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        int sea = heightRange.seaLevel();
        long seed = active.worldSeed();

        WorldTerrainSampler.Scratch scratch = new WorldTerrainSampler.Scratch();
        SurfaceColumn col = new SurfaceColumn();

        float[] heightsF = new float[18 * 18];
        int[] surfaceYs = new int[256];
        int[] waterYs = new int[256];
        float[] waterSurfaces = new float[256];
        float[] flowFluxes = new float[256];
        float[] continentalness = new float[256];
        byte[] waterKinds = new byte[256];
        RockProvince[] provinces = new RockProvince[256];
        BiomeId[] biomes = new BiomeId[256];

        for (int lz = 0; lz < 16; lz++) {
            int wz = chunkMinZ + lz;
            int hRow = (lz + 1) * 18;
            int cRow = lz << 4;
            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                active.sampleColumn(wx, wz, scratch, col);

                int idx = cRow + lx;
                heightsF[hRow + lx + 1] = col.surfaceHeight;
                surfaceYs[idx] = Math.clamp(col.surfaceBlockY(), minY + 1, maxY - 1);
                waterYs[idx] = col.waterBlockY();
                waterSurfaces[idx] = col.waterSurface;
                flowFluxes[idx] = col.flowFlux;
                continentalness[idx] = col.continentalness;
                waterKinds[idx] = col.waterKind;
                provinces[idx] = col.rockProvince;
                biomes[idx] = col.biome;
            }
        }

        sampleBorderHeights(active, chunkMinX, chunkMinZ, scratch, col, heightsF);

        for (int lz = 0; lz < 16; lz++) {
            int wz = chunkMinZ + lz;
            int hRow = (lz + 1) * 18;
            int cRow = lz << 4;
            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                int idx = cRow + lx;

                int surfaceY = surfaceYs[idx];
                float dx = (heightsF[hRow + lx + 2] - heightsF[hRow + lx]) * 0.5f;
                float dz = (heightsF[hRow + 18 + lx + 1] - heightsF[hRow - 18 + lx + 1]) * 0.5f;
                float slope = (float) Math.sqrt(dx * dx + dz * dz);

                byte waterKind = waterKinds[idx];
                boolean submerged = waterYs[idx] > surfaceY || surfaceY < sea;
                boolean nearRiver = waterKind == HydroTileData.WATER_RIVER
                        || waterKind == HydroTileData.WATER_WATERFALL
                        || flowFluxes[idx] > 0.5f;
                float strataNoise = (float) SimplexNoise.sample2D(wx * 0.018, wz * 0.018, seed ^ STRATA_SALT);
                float patchNoise = (float) SimplexNoise.sample2D(wx * 0.045, wz * 0.045, seed ^ PATCH_SALT);

                col.waterSurface = waterSurfaces[idx];
                col.continentalness = continentalness[idx];
                col.waterKind = waterKind;
                col.rockProvince = provinces[idx];
                col.biome = biomes[idx];

                paintColumnSurface(chunk, lx, lz, wx, wz, minY, surfaceY, sea, slope,
                        submerged, nearRiver, strataNoise, patchNoise, col, seed);
            }
        }
    }

    private static void sampleBorderHeights(
            WorldTerrainSampler active,
            int chunkMinX,
            int chunkMinZ,
            WorldTerrainSampler.Scratch scratch,
            SurfaceColumn col,
            float[] heightsF
    ) {
        for (int gz = 0; gz < 18; gz++) {
            int wz = chunkMinZ + gz - 1;
            int hRow = gz * 18;
            if (gz == 0 || gz == 17) {
                for (int gx = 0; gx < 18; gx++) {
                    heightsF[hRow + gx] = active.sampleSurfaceHeightFloat(chunkMinX + gx - 1, wz, scratch, col);
                }
            } else {
                heightsF[hRow] = active.sampleSurfaceHeightFloat(chunkMinX - 1, wz, scratch, col);
                heightsF[hRow + 17] = active.sampleSurfaceHeightFloat(chunkMinX + 16, wz, scratch, col);
            }
        }
    }

    @SuppressWarnings("java:S107")
    private static void paintColumnSurface(
            ChunkAccess chunk,
            int lx,
            int lz,
            int wx,
            int wz,
            int minY,
            int surfaceY,
            int sea,
            float slope,
            boolean submerged,
            boolean nearRiver,
            float strataNoise,
            float patchNoise,
            SurfaceColumn col,
            long seed
    ) {
        if (submerged) {
            boolean isRiverBed = col.waterKind == HydroTileData.WATER_RIVER
                    || col.waterKind == HydroTileData.WATER_WATERFALL;
            BlockState bed = selectSubmergedBed(col, wx, wz, seed);
            fillDepth(chunk, lx, lz, surfaceY, minY, isRiverBed ? 4 : 2, bed);
            return;
        }

        if (nearRiver) {
            paintRiverBank(chunk, lx, lz, surfaceY, minY, slope, patchNoise, col.waterSurface);
            return;
        }

        int strataShift = Math.round(strataNoise * 7.0f);
        if (tryPaintHighAltitude(chunk, lx, lz, surfaceY, minY, sea, slope, patchNoise, strataShift, col)) {
            return;
        }

        if (slope >= 1.55f + patchNoise * 0.25f) {
            BlockState cliff = selectStratifiedCliff(col.rockProvince, col.biome, surfaceY + strataShift);
            fillDepth(chunk, lx, lz, surfaceY, minY, 3, cliff);
            return;
        }

        if (surfaceY <= sea + 2 && col.continentalness < 0.08f && slope < 0.85f) {
            paintBeach(chunk, lx, lz, surfaceY, minY, col.biome);
            return;
        }

        paintBiomicSoil(chunk, lx, lz, wx, wz, surfaceY, minY, slope, sea, col.biome, patchNoise, seed);
    }

    @SuppressWarnings("java:S107")
    private static boolean tryPaintHighAltitude(
            ChunkAccess chunk,
            int lx,
            int lz,
            int surfaceY,
            int minY,
            int sea,
            float slope,
            float patchNoise,
            int strataShift,
            SurfaceColumn col
    ) {
        float snowThreshold = sea + 175.0f + patchNoise * 22.0f;
        if (col.biome == BiomeId.GLACIAL_PEAKS || surfaceY > snowThreshold) {
            paintGlacialColumn(chunk, lx, lz, surfaceY, minY, slope, patchNoise, strataShift);
            return true;
        }
        if (col.biome == BiomeId.ALPINE_PEAKS && surfaceY > sea + 125.0f + patchNoise * 16.0f) {
            paintAlpineColumn(chunk, lx, lz, surfaceY, minY, slope, patchNoise, strataShift, col.rockProvince);
            return true;
        }
        return false;
    }

    private static void paintBeach(ChunkAccess chunk, int lx, int lz, int surfaceY, int minY, BiomeId biome) {
        BlockState beach = biome == BiomeId.VOLCANIC_CALDERA ? GRAVEL : SAND;
        fillDepth(chunk, lx, lz, surfaceY, minY, 2, beach);
        if (surfaceY - 3 > minY) {
            setBlockUnchecked(chunk, lx, surfaceY - 3, lz, beach == SAND ? SANDSTONE : STONE);
        }
    }

    @SuppressWarnings("java:S107")
    private static void paintRiverBank(
            ChunkAccess chunk,
            int lx,
            int lz,
            int surfaceY,
            int minY,
            float slope,
            float patchNoise,
            float waterSurface
    ) {
        // Use 4-block-deep bank materials so river cuts never reveal random raw sandstone walls.
        if (slope >= 0.85f) {
            BlockState bankRock = patchNoise > 0.15f ? ANDESITE : GRAVEL;
            fillDepth(chunk, lx, lz, surfaceY, minY, 4, bankRock);
            return;
        }
        if (waterSurface >= surfaceY - 1.2f) {
            BlockState shore = GRAVEL;
            BlockState sub = GRAVEL;
            if (patchNoise > 0.25f) {
                shore = SAND;
                sub = SAND;
            } else if (patchNoise < -0.25f) {
                shore = COARSE_DIRT;
                sub = DIRT;
            }
            setBlockUnchecked(chunk, lx, surfaceY, lz, shore);
            fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, sub);
            return;
        }
        setBlockUnchecked(chunk, lx, surfaceY, lz, GRASS_BLOCK);
        fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, DIRT);
    }

    @SuppressWarnings("java:S107")
    private static void paintGlacialColumn(
            ChunkAccess chunk,
            int lx,
            int lz,
            int surfaceY,
            int minY,
            float slope,
            float patchNoise,
            int strataShift
    ) {
        if (slope < 1.35f + patchNoise * 0.30f) {
            setBlockUnchecked(chunk, lx, surfaceY, lz, SNOW_BLOCK);
            fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, PACKED_ICE);
        } else if (slope < 2.25f + patchNoise * 0.35f) {
            BlockState top = patchNoise > 0.10f ? SNOW_BLOCK : ANDESITE;
            fillDepth(chunk, lx, lz, surfaceY, minY, 2, top);
        } else {
            BlockState wall = ((surfaceY + strataShift) & 15) < 4 ? PACKED_ICE : STONE;
            fillDepth(chunk, lx, lz, surfaceY, minY, 2, wall);
        }
    }

    @SuppressWarnings("java:S107")
    private static void paintAlpineColumn(
            ChunkAccess chunk,
            int lx,
            int lz,
            int surfaceY,
            int minY,
            float slope,
            float patchNoise,
            int strataShift,
            RockProvince province
    ) {
        if (slope < 1.15f + patchNoise * 0.25f) {
            setBlockUnchecked(chunk, lx, surfaceY, lz, SNOW_BLOCK);
            fillDepth(chunk, lx, lz, surfaceY - 1, minY, 2, GRAVEL);
        } else if (slope < 1.75f + patchNoise * 0.25f) {
            fillDepth(chunk, lx, lz, surfaceY, minY, 2, patchNoise > 0.0f ? ANDESITE : GRAVEL);
        } else {
            BlockState cliff = selectStratifiedCliff(province, BiomeId.ALPINE_PEAKS, surfaceY + strataShift);
            fillDepth(chunk, lx, lz, surfaceY, minY, 3, cliff);
        }
    }

    @SuppressWarnings("java:S107")
    private static void paintBiomicSoil(
            ChunkAccess chunk,
            int lx,
            int lz,
            int wx,
            int wz,
            int surfaceY,
            int minY,
            float slope,
            int sea,
            BiomeId biome,
            float patchNoise,
            long seed
    ) {
        BlockState top = selectSoilTop(biome, wx, wz, surfaceY, sea, slope, patchNoise);
        BlockState filler = selectSoilFiller(biome, wx, wz, slope, patchNoise, seed);
        setBlockUnchecked(chunk, lx, surfaceY, lz, top);
        fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, filler);
    }

    private static BlockState selectSoilTop(
            BiomeId biome,
            int wx,
            int wz,
            int surfaceY,
            int sea,
            float slope,
            float patchNoise
    ) {
        return switch (biome) {
            case ALPINE_PEAKS -> {
                if (surfaceY > sea + 110) {
                    yield SNOW_BLOCK;
                }
                yield slope >= 1.1f ? ANDESITE : GRAVEL;
            }
            case KARST_HIGHLANDS -> {
                if (slope >= 0.85f + patchNoise * 0.20f) {
                    yield CALCITE;
                }
                yield patchNoise > 0.55f ? COARSE_DIRT : GRASS_BLOCK;
            }
            case VOLCANIC_CALDERA -> patchNoise > 0.20f ? SMOOTH_BASALT : BASALT;
            case ANCIENT_PINE_FOREST -> patchNoise > 0.22f ? PODZOL : GRASS_BLOCK;
            case PRISMATIC_CRYSTAL_HOLLOW -> patchNoise > 0.28f ? AMETHYST : CALCITE;
            default -> GRASS_BLOCK;
        };
    }

    private static BlockState selectSoilFiller(
            BiomeId biome,
            int wx,
            int wz,
            float slope,
            float patchNoise,
            long seed
    ) {
        return switch (biome) {
            case ALPINE_PEAKS -> ANDESITE;
            case KARST_HIGHLANDS -> (slope >= 0.85f + patchNoise * 0.20f) ? CALCITE : DIRT;
            case VOLCANIC_CALDERA -> TUFF;
            case ANCIENT_PINE_FOREST -> (SeededHash.hash2D(wx >> 2, wz >> 2, seed) & 7L) == 0L ? COARSE_DIRT : DIRT;
            case PRISMATIC_CRYSTAL_HOLLOW -> CALCITE;
            default -> DIRT;
        };
    }

    private static BlockState selectStratifiedCliff(RockProvince province, BiomeId biome, int bandY) {
        if (biome == BiomeId.VOLCANIC_CALDERA) {
            return (bandY & 7) < 3 ? TUFF : BASALT;
        }
        if (biome == BiomeId.PRISMATIC_CRYSTAL_HOLLOW) {
            return (bandY & 7) == 0 ? AMETHYST : CALCITE;
        }
        int mod16 = bandY & 15;
        return switch (province) {
            case GRANITE_SHIELD -> {
                if (mod16 < 4) {
                    yield GRANITE;
                }
                yield mod16 < 10 ? ANDESITE : STONE;
            }
            case LIMESTONE_KARST -> mod16 < 5 ? DRIPSTONE : CALCITE;
            case SEDIMENTARY_BASIN -> mod16 < 5 ? TERRACOTTA : SANDSTONE;
            case BASALT_VOLCANIC -> (bandY & 7) < 3 ? TUFF : BASALT;
        };
    }

    private static BlockState selectSubmergedBed(SurfaceColumn col, int wx, int wz, long seed) {
        if (col.waterKind == HydroTileData.WATER_RIVER || col.waterKind == HydroTileData.WATER_WATERFALL) {
            return (SeededHash.hash2D(wx >> 1, wz >> 1, seed) & 3L) == 0L ? SAND : GRAVEL;
        }
        if (col.biome == BiomeId.CORAL_REEF_SHALLOWS) {
            return SAND;
        }
        return (SeededHash.hash2D(wx >> 1, wz >> 1, seed) & 1L) == 0L ? GRAVEL : SAND;
    }

    private static void fillDepth(ChunkAccess chunk, int lx, int lz, int startY, int minY, int count, BlockState state) {
        int endY = Math.max(minY + 1, startY - count + 1);
        for (int y = startY; y >= endY; y--) {
            setBlockUnchecked(chunk, lx, y, lz, state);
        }
    }

    private static void setBlockUnchecked(ChunkAccess chunk, int lx, int wy, int lz, BlockState state) {
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(wy));
        section.setBlockState(lx, wy & 15, lz, state, false);
    }

    @Override
    public void applyCarvers(
            WorldGenRegion level,
            long seed,
            RandomState random,
            BiomeManager biomeManager,
            StructureManager structureManager,
            ChunkAccess chunk,
            GenerationStep.Carving step
    ) {
        // Phase 4 adds 5 geological 3D cave systems with riverbed cover-thickness protection.
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion level) {
        ChunkPos chunkPos = level.getCenter();
        Holder<Biome> biome = level.getBiome(chunkPos.getWorldPosition().atY(level.getMaxBuildHeight() - 1));
        WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(level.getSeed()));
        random.setDecorationSeed(level.getSeed(), chunkPos.getMinBlockX(), chunkPos.getMinBlockZ());
        NaturalSpawner.spawnMobsForChunkGeneration(level, biome, chunkPos, random);
    }

    @Override
    public int getGenDepth() {
        return heightRange.height();
    }

    @Override
    public int getSeaLevel() {
        return heightRange.seaLevel();
    }

    @Override
    public int getMinY() {
        return heightRange.minY();
    }

    @Override
    public int getSpawnHeight(LevelHeightAccessor level) {
        return heightRange.seaLevel() + 1;
    }

    @Override
    public int getBaseHeight(
            int x,
            int z,
            Heightmap.Types type,
            LevelHeightAccessor level,
            RandomState random
    ) {
        WorldTerrainSampler active = this.sampler.get();
        if (active == null) {
            return heightRange.seaLevel();
        }
        boolean includeWater = !type.isOpaque().test(WATER);
        return active.sampleTopSolidOrWaterY(x, z, includeWater, new WorldTerrainSampler.Scratch(), new SurfaceColumn()) + 1;
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState random) {
        int minY = level.getMinBuildHeight();
        int height = level.getHeight();
        BlockState[] states = new BlockState[height];
        WorldTerrainSampler active = this.sampler.get();
        if (active == null) {
            for (int i = 0; i < height; i++) {
                states[i] = (minY + i) <= heightRange.seaLevel() ? STONE : AIR;
            }
            return new NoiseColumn(minY, states);
        }

        SurfaceColumn col = new SurfaceColumn();
        active.sampleColumn(x, z, new WorldTerrainSampler.Scratch(), col);
        int surfaceY = col.surfaceBlockY();
        int waterY = col.waterBlockY();
        boolean hasWater = waterY > surfaceY;

        for (int i = 0; i < height; i++) {
            int wy = minY + i;
            if (wy <= surfaceY) {
                states[i] = STONE;
            } else if (hasWater && wy <= waterY) {
                states[i] = WATER;
            } else {
                states[i] = AIR;
            }
        }
        return new NoiseColumn(minY, states);
    }

    @Override
    public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
        WorldTerrainSampler active = this.sampler.get();
        if (active == null) {
            info.add("EWG: sampler not initialized");
            return;
        }
        SurfaceColumn col = new SurfaceColumn();
        active.sampleColumn(pos.getX(), pos.getZ(), new WorldTerrainSampler.Scratch(), col);
        double cacheMb = active.tileProvider().cache().currentBytes() / (1024.0 * 1024.0);
        info.add(String.format(Locale.ROOT,
                "EWG [%s] %s | %s | y=%.1f ws=%.1f Q=%.0f | avg=%.2fms | cache=%.1f/%dMB",
                presetId, col.biome, col.rockProvince, col.surfaceHeight, col.waterSurface,
                col.flowFlux, averageChunkMs(), cacheMb, cacheBudgetMb
        ));
    }

    public Holder<Biome> biomeAt(int blockX, int blockZ, RandomState random) {
        return biomeSource.getNoiseBiome(
                QuartPos.fromBlock(blockX),
                QuartPos.fromBlock(heightRange.seaLevel()),
                QuartPos.fromBlock(blockZ),
                random.sampler()
        );
    }
}