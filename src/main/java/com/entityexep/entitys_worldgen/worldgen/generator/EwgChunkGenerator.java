package com.entityexep.entitys_worldgen.worldgen.generator;

import com.entityexep.entitys_worldgen.EntitysWorldgen;
import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.cave.CaveSample;
import com.entityexep.entitys_worldgen.core.cave.CaveType;
import com.entityexep.entitys_worldgen.core.cave.GeologicalCaveSampler;
import com.entityexep.entitys_worldgen.core.cave.OceanVentField;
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
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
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
 * Integrates Speleogenesis v5.2 (hillside breakout portals, pinch-and-swell 3D passages,
 * 185m surface mouths, flat -202/-104/-54 lava lakes), OceanVentField (Black Smokers,
 * Lost City towers, Blue Holes), 5 lowland biomes, clean riverbank materials,
 * narrow natural beaches, and Beardifier structure protection.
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
    private static final BlockState MOSS_BLOCK = Blocks.MOSS_BLOCK.defaultBlockState();
    private static final BlockState CLAY = Blocks.CLAY.defaultBlockState();
    private static final BlockState TUFF = Blocks.TUFF.defaultBlockState();
    private static final BlockState BASALT = Blocks.BASALT.defaultBlockState();
    private static final BlockState BLACKSTONE = Blocks.BLACKSTONE.defaultBlockState();
    private static final BlockState BONE_BLOCK = Blocks.BONE_BLOCK.defaultBlockState();
    private static final BlockState MAGMA_BLOCK = Blocks.MAGMA_BLOCK.defaultBlockState();
    private static final BlockState SANDSTONE = Blocks.SANDSTONE.defaultBlockState();
    private static final BlockState RED_SANDSTONE = Blocks.RED_SANDSTONE.defaultBlockState();
    private static final BlockState TERRACOTTA = Blocks.TERRACOTTA.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState LAVA = Blocks.LAVA.defaultBlockState();
    private static final BlockState GRASS_BLOCK = Blocks.GRASS_BLOCK.defaultBlockState();
    private static final BlockState DIRT = Blocks.DIRT.defaultBlockState();
    private static final BlockState COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState();
    private static final BlockState PODZOL = Blocks.PODZOL.defaultBlockState();
    private static final BlockState SAND = Blocks.SAND.defaultBlockState();
    private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();
    private static final BlockState SNOW_BLOCK = Blocks.SNOW_BLOCK.defaultBlockState();
    private static final BlockState PACKED_ICE = Blocks.PACKED_ICE.defaultBlockState();
    private static final BlockState BLUE_ICE = Blocks.BLUE_ICE.defaultBlockState();
    private static final BlockState AMETHYST = Blocks.AMETHYST_BLOCK.defaultBlockState();
    private static final BlockState SMOOTH_BASALT = Blocks.SMOOTH_BASALT.defaultBlockState();

    private static final long STRATA_SALT = 0x6F3A9C12E5B47813L;
    private static final long PATCH_SALT = 0x3D91F5A4B7286E01L;
    private static final long SEA_CAVE_SALT = 0x4A8C1F7E29D30B51L;

    private final String presetId;
    private final int cacheBudgetMb;
    private final WorldPresetConfig presetConfig;
    private final HeightRange heightRange;

    private final AtomicReference<WorldTerrainSampler> sampler = new AtomicReference<>();
    private final AtomicReference<GeologicalCaveSampler> caveSampler = new AtomicReference<>();
    private final AtomicReference<OceanVentField> ventField = new AtomicReference<>();

    private final AtomicLong generatedChunks = new AtomicLong();
    private final AtomicLong hotChunks = new AtomicLong();
    private final AtomicLong lastHotChunkNanos = new AtomicLong();
    private final AtomicLong totalHotChunkNanos = new AtomicLong();
    private final AtomicLong coldTileChunks = new AtomicLong();
    private final AtomicLong totalColdTileNanos = new AtomicLong();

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

    public GeologicalCaveSampler activeCaveSampler() {
        return caveSampler.get();
    }

    public long generatedChunkCount() {
        return generatedChunks.get();
    }

    public long hotChunkCount() {
        return hotChunks.get();
    }

    public double lastHotChunkMs() {
        return lastHotChunkNanos.get() / 1_000_000.0;
    }

    public double averageHotChunkMs() {
        long count = hotChunks.get();
        return count == 0L ? 0.0 : (totalHotChunkNanos.get() / (double) count) / 1_000_000.0;
    }

    public long coldTileChunkCount() {
        return coldTileChunks.get();
    }

    public double averageColdTileChunkMs() {
        long count = coldTileChunks.get();
        return count == 0L ? 0.0 : (totalColdTileNanos.get() / (double) count) / 1_000_000.0;
    }

    private void ensureSamplers(long seed) {
        WorldTerrainSampler current = this.sampler.get();
        GeologicalCaveSampler currentCaves = this.caveSampler.get();
        OceanVentField currentVents = this.ventField.get();
        if (current != null && currentCaves != null && currentVents != null && current.worldSeed() == seed) {
            return;
        }
        synchronized (this) {
            current = this.sampler.get();
            currentCaves = this.caveSampler.get();
            currentVents = this.ventField.get();
            if (current == null || currentCaves == null || currentVents == null || current.worldSeed() != seed) {
                WorldTerrainSampler createdTerrain = new WorldTerrainSampler(seed, presetConfig, cacheBudgetMb);
                GeologicalCaveSampler createdCaves = new GeologicalCaveSampler(seed, presetConfig);
                OceanVentField createdVents = new OceanVentField(seed, heightRange.seaLevel());
                this.sampler.set(createdTerrain);
                this.caveSampler.set(createdCaves);
                this.ventField.set(createdVents);
                if (this.biomeSource instanceof EwgBiomeSource ewgBiomeSource) {
                    ewgBiomeSource.attachSampler(createdTerrain);
                }
                EntitysWorldgen.LOGGER.info(
                        "Initialized EWG v5.2 samplers | preset={} | seed={} | y=[{}, {}] | lavaY={} | caves={} | cacheBudget={} MB",
                        presetId, seed, heightRange.minY(), heightRange.maxBlockY(),
                        createdCaves.globalLavaY(), presetConfig.modules().cavesEnabled(), cacheBudgetMb
                );
            }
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
        ensureSamplers(seed);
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
                Util.wrapThreadWithTaskName("ewg_fill_noise", () -> generateBaseTerrain(structureManager, chunk)),
                Util.backgroundExecutor()
        );
    }

    private static final class ChunkColumnsCache {
        final float[] heightsGrid = new float[18 * 18];
        final float[] surfaceHeight = new float[256];
        final float[] bankCut = new float[256];
        final int[] surfaceY = new int[256];
        final int[] waterY = new int[256];
        final float[] continentalness = new float[256];
        final float[] temperature = new float[256];
        final float[] moisture = new float[256];
        final float[] convergence = new float[256];
        final float[] transform = new float[256];
        final float[] geothermal = new float[256];
        final float[] flowFlux = new float[256];
        final float[] karstW = new float[256];
        final float[] graniteW = new float[256];
        final float[] sedW = new float[256];
        final float[] basaltW = new float[256];
        final byte[] waterKind = new byte[256];
        final RockProvince[] province = new RockProvince[256];

        float slopeAt(int lx, int lz) {
            int hRow = (lz + 1) * 18;
            float dx = (heightsGrid[hRow + lx + 2] - heightsGrid[hRow + lx]) * 0.5f;
            float dz = (heightsGrid[hRow + 18 + lx + 1] - heightsGrid[hRow - 18 + lx + 1]) * 0.5f;
            return (float) Math.sqrt(dx * dx + dz * dz);
        }

        void copyInto(int idx, float slope, int sea, GeologicalCaveSampler.ColumnContext dst) {
            dst.surfaceHeight = surfaceHeight[idx];
            dst.surfaceSlope = slope;
            dst.continentalness = continentalness[idx];
            dst.plateConvergence = convergence[idx];
            dst.plateTransform = transform[idx];
            dst.geothermalHeat = geothermal[idx];
            dst.surfaceTemp = temperature[idx];
            dst.surfaceMoist = moisture[idx];
            dst.karstWeight = karstW[idx];
            dst.graniteWeight = graniteW[idx];
            dst.sedimentaryWeight = sedW[idx];
            dst.basaltWeight = basaltW[idx];
            dst.waterKind = waterKind[idx];
            dst.nearSurfaceWater = waterKind[idx] != HydroTileData.WATER_DRY
                    || flowFlux[idx] > 0.5f
                    || bankCut[idx] > 0.25f
                    || (surfaceY[idx] <= sea + 2 && continentalness[idx] < 0.06f);
        }
    }

    private ChunkAccess generateBaseTerrain(StructureManager structureManager, ChunkAccess chunk) {
        long startNs = System.nanoTime();
        WorldTerrainSampler active = this.sampler.get();
        GeologicalCaveSampler caves = this.caveSampler.get();
        OceanVentField vents = this.ventField.get();
        if (active == null || caves == null || vents == null) {
            return chunk;
        }

        long missesBefore = active.tileProvider().cache().misses();
        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        int minY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        int sea = heightRange.seaLevel();
        int globalLavaY = caves.globalLavaY();
        long seed = active.worldSeed();

        Beardifier beardifier = structureManager != null ? Beardifier.forStructuresInChunk(structureManager, chunkPos) : null;

        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);

        WorldTerrainSampler.Scratch scratch = new WorldTerrainSampler.Scratch();
        SurfaceColumn col = new SurfaceColumn();
        ChunkColumnsCache cols = new ChunkColumnsCache();
        populateChunkColumns(active, chunkMinX, chunkMinZ, minY, maxY, scratch, col, cols);
        sampleBorderHeights(active, chunkMinX, chunkMinZ, scratch, col, cols.heightsGrid);

        GeologicalCaveSampler.ChunkCaveGrid caveGrid = new GeologicalCaveSampler.ChunkCaveGrid(heightRange);
        if (caves.cavesEnabled()) {
            GeologicalCaveSampler.ChunkCaveContext caveCtx = new GeologicalCaveSampler.ChunkCaveContext();
            populateCaveContext(active, chunkMinX, chunkMinZ, sea, scratch, col, cols, caveCtx);
            caves.fillChunkGrid(chunkMinX, chunkMinZ, caveCtx, caveGrid);
        }

        GeologicalCaveSampler.ColumnContext colCtx = new GeologicalCaveSampler.ColumnContext();
        CaveSample caveSample = new CaveSample();
        OceanVentField.Sample ventSample = new OceanVentField.Sample();

        for (int lz = 0; lz < 16; lz++) {
            int wz = chunkMinZ + lz;
            int row = lz << 4;
            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                int idx = row + lx;

                int rawSurfaceY = cols.surfaceY[idx];
                int waterY = cols.waterY[idx];

                if (rawSurfaceY < sea - 2 && cols.waterKind[idx] == HydroTileData.WATER_OCEAN) {
                    vents.sampleColumn(wx, wz, rawSurfaceY,
                            cols.geothermal[idx] * 1.2f, cols.transform[idx], cols.geothermal[idx], ventSample);
                } else {
                    ventSample.reset(rawSurfaceY);
                }

                int effectiveSurfaceY = Math.clamp(ventSample.effectiveSurfaceY, minY + 1, maxY - 1);
                boolean hasWater = waterY > effectiveSurfaceY
                        && (cols.waterKind[idx] != HydroTileData.WATER_DRY || effectiveSurfaceY < sea);

                cols.copyInto(idx, cols.slopeAt(lx, lz), sea, colCtx);
                colCtx.surfaceHeight = effectiveSurfaceY;
                int reqCover = caves.cavesEnabled() ? caves.requiredCoverBlocks(wx, wz, colCtx) : GeologicalCaveSampler.LAND_COVER;
                if (beardifier != null && reqCover < GeologicalCaveSampler.LAND_COVER
                        && touchesStructureBand(beardifier, wx, effectiveSurfaceY, wz)) {
                    reqCover = GeologicalCaveSampler.LAND_COVER;
                }

                int strataOffset = (int) Math.round(SimplexNoise.sample2D(wx * 0.015, wz * 0.015, seed ^ STRATA_SALT) * 5.0);

                fillColumnBulk(chunk, lx, lz, wx, wz, minY, sea, globalLavaY, effectiveSurfaceY, waterY, hasWater,
                        reqCover, strataOffset, idx, cols, colCtx, caves, caveGrid, caveSample, ventSample,
                        oceanFloor, worldSurface, seed);
            }
        }

        long elapsed = System.nanoTime() - startNs;
        long missesAfter = active.tileProvider().cache().misses();
        generatedChunks.incrementAndGet();
        if (missesAfter > missesBefore) {
            coldTileChunks.incrementAndGet();
            totalColdTileNanos.addAndGet(elapsed);
        } else {
            hotChunks.incrementAndGet();
            lastHotChunkNanos.set(elapsed);
            totalHotChunkNanos.addAndGet(elapsed);
        }
        return chunk;
    }

    private static boolean touchesStructureBand(Beardifier beardifier, int wx, int surfaceY, int wz) {
        return Math.abs(beardifier.compute(new DensityFunction.SinglePointContext(wx, surfaceY, wz))) > 1e-4
                || Math.abs(beardifier.compute(new DensityFunction.SinglePointContext(wx, surfaceY - 8, wz))) > 1e-4;
    }

    @SuppressWarnings("java:S107")
    private static void populateChunkColumns(
            WorldTerrainSampler active,
            int chunkMinX,
            int chunkMinZ,
            int minY,
            int maxY,
            WorldTerrainSampler.Scratch scratch,
            SurfaceColumn col,
            ChunkColumnsCache out
    ) {
        for (int lz = 0; lz < 16; lz++) {
            int wz = chunkMinZ + lz;
            int hRow = (lz + 1) * 18;
            int cRow = lz << 4;
            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                active.sampleColumn(wx, wz, scratch, col);
                int idx = cRow + lx;
                out.heightsGrid[hRow + lx + 1] = col.surfaceHeight;
                out.surfaceHeight[idx] = col.surfaceHeight;
                out.bankCut[idx] = Math.max(0.0f, col.baseHeight - col.surfaceHeight);
                out.surfaceY[idx] = Math.clamp(col.surfaceBlockY(), minY + 1, maxY - 1);
                out.waterY[idx] = Math.clamp(col.waterBlockY(), minY, maxY - 1);
                out.continentalness[idx] = col.continentalness;
                out.temperature[idx] = col.temperature;
                out.moisture[idx] = col.moisture;
                out.convergence[idx] = col.plateConvergence;
                out.transform[idx] = col.plateTransform;
                out.geothermal[idx] = col.geothermalHeat;
                out.flowFlux[idx] = col.flowFlux;
                out.karstW[idx] = col.karstWeight;
                out.graniteW[idx] = col.graniteWeight;
                out.sedW[idx] = col.sedimentaryWeight;
                out.basaltW[idx] = col.basaltWeight;
                out.waterKind[idx] = col.waterKind;
                out.province[idx] = col.rockProvince;
            }
        }
    }

    @SuppressWarnings("java:S107")
    private static void populateCaveContext(
            WorldTerrainSampler active,
            int chunkMinX,
            int chunkMinZ,
            int sea,
            WorldTerrainSampler.Scratch scratch,
            SurfaceColumn col,
            ChunkColumnsCache cols,
            GeologicalCaveSampler.ChunkCaveContext caveCtx
    ) {
        for (int gz = 0; gz < GeologicalCaveSampler.GRID_XZ; gz++) {
            int lz = gz << 2;
            for (int gx = 0; gx < GeologicalCaveSampler.GRID_XZ; gx++) {
                int lx = gx << 2;
                GeologicalCaveSampler.ColumnContext dst = caveCtx.column(gx, gz);
                if (lx < 16 && lz < 16) {
                    int idx = (lz << 4) + lx;
                    cols.copyInto(idx, cols.slopeAt(lx, lz), sea, dst);
                } else {
                    active.sampleColumn(chunkMinX + lx, chunkMinZ + lz, scratch, col);
                    dst.surfaceHeight = col.surfaceHeight;
                    dst.surfaceSlope = 0.0f;
                    dst.continentalness = col.continentalness;
                    dst.plateConvergence = col.plateConvergence;
                    dst.plateTransform = col.plateTransform;
                    dst.geothermalHeat = col.geothermalHeat;
                    dst.surfaceTemp = col.temperature;
                    dst.surfaceMoist = col.moisture;
                    dst.karstWeight = col.karstWeight;
                    dst.graniteWeight = col.graniteWeight;
                    dst.sedimentaryWeight = col.sedimentaryWeight;
                    dst.basaltWeight = col.basaltWeight;
                    dst.waterKind = col.waterKind;
                    dst.nearSurfaceWater = col.waterKind != HydroTileData.WATER_DRY
                            || col.flowFlux > 0.5f
                            || (col.baseHeight - col.surfaceHeight) > 0.25f
                            || (col.surfaceBlockY() <= sea + 2 && col.continentalness < 0.06f);
                }
            }
        }
    }

    @SuppressWarnings("java:S107")
    private static void fillColumnBulk(
            ChunkAccess chunk,
            int lx,
            int lz,
            int wx,
            int wz,
            int minY,
            int sea,
            int globalLavaY,
            int surfaceY,
            int waterY,
            boolean hasWater,
            int reqCover,
            int strataOffset,
            int idx,
            ChunkColumnsCache cols,
            GeologicalCaveSampler.ColumnContext colCtx,
            GeologicalCaveSampler caves,
            GeologicalCaveSampler.ChunkCaveGrid caveGrid,
            CaveSample caveSample,
            OceanVentField.Sample ventSample,
            Heightmap oceanFloor,
            Heightmap worldSurface,
            long seed
    ) {
        int topFillY = hasWater ? waterY : surfaceY;
        int minSectionIdx = chunk.getSectionIndex(minY);
        int topSectionIdx = chunk.getSectionIndex(topFillY);
        int maxCarveY = surfaceY - reqCover;
        int minCarveY = minY + GeologicalCaveSampler.BEDROCK_PROTECT_MARGIN + 1;
        boolean cavesOn = caves.cavesEnabled() && maxCarveY >= minCarveY;

        boolean seaCliffZone = cavesOn
                && cols.waterKind[idx] == HydroTileData.WATER_DRY
                && cols.flowFlux[idx] <= 0.5f
                && surfaceY >= sea + 4
                && surfaceY <= sea + 18
                && Math.abs(cols.continentalness[idx]) < 0.055f;
        boolean hasSeaCave = seaCliffZone
                && Math.abs(SimplexNoise.sample2D(wx / 46.0, wz / 46.0, seed ^ SEA_CAVE_SALT)) < 0.14;

        RockProvince province = cols.province[idx];
        int highestSolidY = minY;
        BlockState highestSolidState = BEDROCK;
        int highestSurfaceY = minY;
        BlockState highestSurfaceState = BEDROCK;

        boolean prevWasCarved = false;
        CaveType prevCaveType = CaveType.NONE;
        boolean cellDeepSolid = false;
        int cellSpanEndY = Integer.MIN_VALUE;

        for (int secIdx = minSectionIdx; secIdx <= topSectionIdx; secIdx++) {
            LevelChunkSection section = chunk.getSection(secIdx);
            int secBaseY = chunk.getSectionYFromSectionIndex(secIdx) << 4;
            int localStart = Math.max(0, minY - secBaseY);
            int localEnd = Math.min(15, topFillY - secBaseY);

            for (int ly = localStart; ly <= localEnd; ly++) {
                int wy = secBaseY + ly;
                BlockState state;
                if (wy == minY || (wy <= minY + 3 && (SeededHash.hash3D(wx, wy, wz, seed) & 7L) >= (wy - minY) * 2L)) {
                    state = BEDROCK;
                    prevWasCarved = false;
                } else if (wy > surfaceY) {
                    state = selectOceanColumnState(wx, wy, wz, ventSample, seed);
                    prevWasCarved = false;
                } else if (hasSeaCave && wy >= sea - 2 && wy <= sea + 5) {
                    state = wy <= sea ? WATER : AIR;
                    prevWasCarved = true;
                    prevCaveType = CaveType.FLOODED_GROTTO;
                } else if (cavesOn && wy >= minCarveY && wy <= maxCarveY) {
                    if (wy > cellSpanEndY) {
                        cellDeepSolid = caves.isCellAllDeepSolid(lx, wy, lz, caveGrid);
                        cellSpanEndY = minY + ((((wy - minY) >> 3) + 1) << 3) - 1;
                    }
                    if (cellDeepSolid) {
                        state = prevWasCarved
                                ? selectCaveCeilingBlock(prevCaveType, wx, wy, wz, strataOffset, seed)
                                : selectDeepRock(province, wy, wx, wz, strataOffset, seed);
                        prevWasCarved = false;
                    } else {
                        caves.sampleBlock(lx, wy, lz, reqCover, colCtx, caveGrid, caveSample);
                        if (caveSample.isCarved()) {
                            state = caveFillState(caveSample.fillKind);
                            if (!prevWasCarved && wy - 1 >= minCarveY) {
                                BlockState floor = selectCaveFloorBlock(
                                        caveSample.type, caveSample.fillKind, wx, wy - 1, wz,
                                        globalLavaY, strataOffset, seed);
                                setBlockUnchecked(chunk, lx, wy - 1, lz, floor);
                            }
                            prevWasCarved = true;
                            prevCaveType = caveSample.type;
                        } else if (caveSample.nearVoid) {
                            state = prevWasCarved
                                    ? selectCaveCeilingBlock(prevCaveType, wx, wy, wz, strataOffset, seed)
                                    : selectCaveWallBlock(caveSample.type, caveSample.density, idx, wx, wy, wz,
                                            strataOffset, cols, seed);
                            prevWasCarved = false;
                        } else {
                            state = prevWasCarved
                                    ? selectCaveCeilingBlock(prevCaveType, wx, wy, wz, strataOffset, seed)
                                    : selectDeepRock(province, wy, wx, wz, strataOffset, seed);
                            prevWasCarved = false;
                        }
                    }
                } else {
                    state = (prevWasCarved && wy >= minCarveY)
                            ? selectCaveCeilingBlock(prevCaveType, wx, wy, wz, strataOffset, seed)
                            : selectDeepRock(province, wy, wx, wz, strataOffset, seed);
                    prevWasCarved = false;
                }

                section.setBlockState(lx, ly, lz, state, false);
                if (state != AIR) {
                    highestSurfaceY = wy;
                    highestSurfaceState = state;
                    if (state != WATER && state != LAVA) {
                        highestSolidY = wy;
                        highestSolidState = state;
                    }
                }
            }
        }

        oceanFloor.update(lx, highestSolidY, lz, highestSolidState);
        worldSurface.update(lx, highestSurfaceY, lz, highestSurfaceState);
    }

    private static BlockState selectOceanColumnState(
            int wx,
            int wy,
            int wz,
            OceanVentField.Sample vent,
            long seed
    ) {
        if (!vent.inChimney || wy > vent.chimneyTopY) {
            return WATER;
        }
        if (vent.kind == OceanVentField.FeatureKind.BLACK_SMOKER) {
            if (vent.inThroat) {
                if (wy >= vent.throatFloorY) {
                    return WATER;
                }
                if (wy == vent.throatFloorY - 1) {
                    return MAGMA_BLOCK;
                }
            }
            double p = SimplexNoise.sample3D(wx * 0.14, wy * 0.14, wz * 0.14, seed ^ PATCH_SALT);
            if (wy <= vent.effectiveSurfaceY + 3 && p > 0.35) {
                return MAGMA_BLOCK;
            }
            return p > 0.12 ? BLACKSTONE : (p < -0.15 ? TUFF : BASALT);
        }
        if (vent.kind == OceanVentField.FeatureKind.LOST_CITY_TOWER) {
            if (vent.hasLostCityFlange(wy) || wy == vent.chimneyTopY) {
                return CALCITE;
            }
            double p = SimplexNoise.sample3D(wx * 0.16, wy * 0.12, wz * 0.16, seed ^ PATCH_SALT);
            if (p > 0.28) {
                return BONE_BLOCK;
            }
            return p < -0.10 ? CALCITE : DRIPSTONE;
        }
        return WATER;
    }

    private static BlockState caveFillState(byte fillKind) {
        return switch (fillKind) {
            case CaveSample.FILL_WATER -> WATER;
            case CaveSample.FILL_LAVA -> LAVA;
            default -> AIR;
        };
    }

    @SuppressWarnings("java:S107")
    private static BlockState selectCaveFloorBlock(
            CaveType type,
            byte fillKind,
            int wx,
            int wy,
            int wz,
            int globalLavaY,
            int strataOffset,
            long seed
    ) {
        double patch = SimplexNoise.sample2D(wx * 0.055, wz * 0.055, seed ^ PATCH_SALT);
        if (fillKind == CaveSample.FILL_LAVA || wy <= globalLavaY + 1) {
            return patch > 0.32 ? MAGMA_BLOCK : SMOOTH_BASALT;
        }
        return switch (type) {
            case KARST_RIVER -> {
                if (fillKind == CaveSample.FILL_WATER) {
                    yield patch > 0.25 ? SAND : GRAVEL;
                }
                yield patch > 0.18 ? GRAVEL : CALCITE;
            }
            case HYPOGENE_MAZE -> patch > 0.22 ? CALCITE : SMOOTH_BASALT;
            case SANDSTONE_CANYON -> patch > 0.05 ? SAND : SANDSTONE;
            case LUSH_CENOTE -> patch < -0.22 ? CLAY : MOSS_BLOCK;
            case GRAND_CATHEDRAL -> patch > 0.28 ? GRAVEL : (patch < -0.18 ? STONE : ANDESITE);
            case GLACIAL_CONDUIT -> patch > 0.25 ? GRAVEL : (patch < -0.15 ? SNOW_BLOCK : PACKED_ICE);
            case VOLCANIC_PYRODUCT -> patch > 0.20 ? TUFF : SMOOTH_BASALT;
            case FLOODED_GROTTO -> patch > 0.10 ? SAND : GRAVEL;
            default -> wy <= -6 ? ((wy + strataOffset & 7) < 2 ? TUFF : DEEPSLATE) : ANDESITE;
        };
    }

    @SuppressWarnings("java:S107")
    private static BlockState selectCaveWallBlock(
            CaveType type,
            float density,
            int idx,
            int wx,
            int wy,
            int wz,
            int strataOffset,
            ChunkColumnsCache cols,
            long seed
    ) {
        int bandY = wy + strataOffset;
        double patch = SimplexNoise.sample3D(wx * 0.065, wy * 0.065, wz * 0.065, seed ^ PATCH_SALT);

        return switch (type) {
            case KARST_RIVER -> Math.floorMod(bandY, 14) < 6 ? CALCITE : STONE;
            case HYPOGENE_MAZE -> {
                if (density < -0.11f) {
                    yield SMOOTH_BASALT;
                }
                yield patch > 0.24 ? AMETHYST : CALCITE;
            }
            case SANDSTONE_CANYON -> {
                int m = Math.floorMod(bandY, 16);
                if (m < 6) {
                    yield SANDSTONE;
                }
                yield m < 12 ? RED_SANDSTONE : TERRACOTTA;
            }
            case LUSH_CENOTE -> Math.floorMod(bandY, 16) < 3 ? CALCITE : (patch > 0.12 ? ANDESITE : STONE);
            case GRAND_CATHEDRAL -> {
                int m = Math.floorMod(bandY, 24);
                if (m < 5) {
                    yield CALCITE;
                }
                yield m < 14 ? ANDESITE : (patch > 0.15 ? GRANITE : STONE);
            }
            case GLACIAL_CONDUIT -> Math.floorMod(bandY, 8) < 3 ? BLUE_ICE : PACKED_ICE;
            case VOLCANIC_PYRODUCT -> {
                if (patch > 0.22) {
                    yield TUFF;
                }
                yield patch < -0.18 ? SMOOTH_BASALT : BASALT;
            }
            case FLOODED_GROTTO -> {
                if (cols.temperature[idx] > 0.58f) {
                    yield patch > 0.05 ? SAND : CALCITE;
                }
                yield Math.floorMod(bandY, 12) < 4 ? TUFF : (wy <= -6 ? DEEPSLATE : STONE);
            }
            default -> {
                if (wy <= -6) {
                    yield Math.floorMod(bandY, 14) < 4 ? TUFF : DEEPSLATE;
                }
                yield Math.floorMod(bandY, 16) < 5 ? GRANITE : (patch > 0.15 ? ANDESITE : STONE);
            }
        };
    }

    private static BlockState selectCaveCeilingBlock(
            CaveType type,
            int wx,
            int wy,
            int wz,
            int strataOffset,
            long seed
    ) {
        double patch = SimplexNoise.sample3D(wx * 0.07, wy * 0.07, wz * 0.07, seed ^ PATCH_SALT);
        int bandY = wy + strataOffset;
        return switch (type) {
            case KARST_RIVER -> patch > 0.26 ? DRIPSTONE : CALCITE;
            case HYPOGENE_MAZE -> patch > 0.28 ? AMETHYST : CALCITE;
            case SANDSTONE_CANYON -> Math.floorMod(bandY, 12) < 6 ? RED_SANDSTONE : SANDSTONE;
            case LUSH_CENOTE -> patch > 0.30 ? MOSS_BLOCK : (patch < -0.10 ? STONE : ANDESITE);
            case GRAND_CATHEDRAL -> Math.floorMod(bandY, 16) < 4 ? CALCITE : STONE;
            case GLACIAL_CONDUIT -> patch > 0.20 ? BLUE_ICE : PACKED_ICE;
            case VOLCANIC_PYRODUCT -> patch > 0.20 ? TUFF : BASALT;
            case FLOODED_GROTTO -> wy <= -6 ? DEEPSLATE : CALCITE;
            default -> wy <= -6 ? (Math.floorMod(bandY, 14) < 4 ? TUFF : DEEPSLATE) : ANDESITE;
        };
    }

    private static BlockState selectDeepRock(
            RockProvince province,
            int wy,
            int wx,
            int wz,
            int strataOffset,
            long seed
    ) {
        if (wy <= -6) {
            return DEEPSLATE;
        }
        if (wy <= 2) {
            long h = SeededHash.hash3D(wx, wy, wz, seed) & 15L;
            if (h > (wy + 6) * 2L) {
                return DEEPSLATE;
            }
        }
        int strataBand = wy + strataOffset;
        return switch (province) {
            case GRANITE_SHIELD -> (strataBand & 31) < 5 ? GRANITE : STONE;
            case LIMESTONE_KARST -> strataBand > 48 ? CALCITE : STONE;
            case SEDIMENTARY_BASIN -> (strataBand & 15) < 3 ? SANDSTONE : STONE;
            case BASALT_VOLCANIC -> (strataBand & 15) < 4 ? TUFF : BASALT;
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
        OceanVentField vents = this.ventField.get();
        if (active == null || vents == null) {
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
        OceanVentField.Sample ventSample = new OceanVentField.Sample();

        float[] heightsF = new float[18 * 18];
        int[] surfaceYs = new int[256];
        int[] waterYs = new int[256];
        float[] waterSurfaces = new float[256];
        float[] flowFluxes = new float[256];
        float[] bankCuts = new float[256];
        float[] continentalness = new float[256];
        float[] geothermals = new float[256];
        float[] transforms = new float[256];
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
                bankCuts[idx] = Math.max(0.0f, col.baseHeight - col.surfaceHeight);
                continentalness[idx] = col.continentalness;
                geothermals[idx] = col.geothermalHeat;
                transforms[idx] = col.plateTransform;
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

                int rawSurfaceY = surfaceYs[idx];
                byte waterKind = waterKinds[idx];

                if (rawSurfaceY < sea - 2 && waterKind == HydroTileData.WATER_OCEAN) {
                    vents.sampleColumn(wx, wz, rawSurfaceY,
                            geothermals[idx] * 1.2f, transforms[idx], geothermals[idx], ventSample);
                    if (ventSample.kind != OceanVentField.FeatureKind.NONE) {
                        paintOceanVentSurface(chunk, lx, lz, minY, ventSample);
                        continue;
                    }
                }

                BlockState existingTop = getBlockUnchecked(chunk, lx, rawSurfaceY, lz);
                if (existingTop == AIR || existingTop == LAVA) {
                    continue;
                }

                float dx = (heightsF[hRow + lx + 2] - heightsF[hRow + lx]) * 0.5f;
                float dz = (heightsF[hRow + 18 + lx + 1] - heightsF[hRow - 18 + lx + 1]) * 0.5f;
                float slope = (float) Math.sqrt(dx * dx + dz * dz);

                boolean submerged = waterYs[idx] > rawSurfaceY || rawSurfaceY < sea;
                boolean nearRiver = waterKind == HydroTileData.WATER_RIVER
                        || waterKind == HydroTileData.WATER_WATERFALL
                        || flowFluxes[idx] > 0.5f
                        || bankCuts[idx] > 0.25f;
                float strataNoise = (float) SimplexNoise.sample2D(wx * 0.018, wz * 0.018, seed ^ STRATA_SALT);
                float patchNoise = (float) SimplexNoise.sample2D(wx * 0.045, wz * 0.045, seed ^ PATCH_SALT);

                col.waterSurface = waterSurfaces[idx];
                col.continentalness = continentalness[idx];
                col.geothermalHeat = geothermals[idx];
                col.waterKind = waterKind;
                col.rockProvince = provinces[idx];
                col.biome = biomes[idx];

                paintColumnSurface(chunk, lx, lz, wx, wz, minY, rawSurfaceY, sea, slope,
                        submerged, nearRiver, strataNoise, patchNoise, col, seed);
            }
        }
    }

    private static void paintOceanVentSurface(
            ChunkAccess chunk,
            int lx,
            int lz,
            int minY,
            OceanVentField.Sample vent
    ) {
        if (vent.inChimney) {
            return;
        }
        int y = vent.effectiveSurfaceY;
        if (y <= minY + 1) {
            return;
        }
        if (vent.kind == OceanVentField.FeatureKind.BLACK_SMOKER) {
            fillDepth(chunk, lx, lz, y, minY, 2, TUFF);
        } else if (vent.kind == OceanVentField.FeatureKind.LOST_CITY_TOWER) {
            fillDepth(chunk, lx, lz, y, minY, 2, CALCITE);
        } else if (vent.inBlueHole) {
            fillDepth(chunk, lx, lz, y, minY, 2, SAND);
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
            BlockState bed = selectSubmergedBed(col, wx, wz, patchNoise, seed);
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

        if (surfaceY <= sea + 1 && col.continentalness < 0.025f && slope < 0.65f) {
            paintBeach(chunk, lx, lz, surfaceY, minY);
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

    private static void paintBeach(ChunkAccess chunk, int lx, int lz, int surfaceY, int minY) {
        fillDepth(chunk, lx, lz, surfaceY, minY, 2, SAND);
        if (surfaceY - 3 > minY && isSolidRockBlock(getBlockUnchecked(chunk, lx, surfaceY - 3, lz))) {
            setBlockUnchecked(chunk, lx, surfaceY - 3, lz, SANDSTONE);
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
        if (slope >= 0.85f) {
            if (waterSurface >= surfaceY - 2.0f) {
                BlockState bankRock = patchNoise > 0.10f ? ANDESITE : STONE;
                fillDepth(chunk, lx, lz, surfaceY, minY, 4, bankRock);
            } else {
                setBlockIfSolid(chunk, lx, surfaceY, lz, GRASS_BLOCK);
                fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, STONE);
            }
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
            setBlockIfSolid(chunk, lx, surfaceY, lz, shore);
            fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, sub);
            return;
        }
        setBlockIfSolid(chunk, lx, surfaceY, lz, GRASS_BLOCK);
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
            setBlockIfSolid(chunk, lx, surfaceY, lz, SNOW_BLOCK);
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
            setBlockIfSolid(chunk, lx, surfaceY, lz, SNOW_BLOCK);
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
        if (biome == BiomeId.ARID_DESERT_DUNES) {
            fillDepth(chunk, lx, lz, surfaceY, minY, 3, SAND);
            fillDepth(chunk, lx, lz, surfaceY - 3, minY, 3, SANDSTONE);
            return;
        }
        BlockState top = selectSoilTop(biome, surfaceY, sea, slope, patchNoise);
        BlockState filler = selectSoilFiller(biome, wx, wz, slope, patchNoise, seed);
        setBlockIfSolid(chunk, lx, surfaceY, lz, top);
        fillDepth(chunk, lx, lz, surfaceY - 1, minY, 3, filler);
    }

    private static BlockState selectSoilTop(
            BiomeId biome,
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
            case SAVANNA_STEPPE -> patchNoise > 0.26f ? COARSE_DIRT : GRASS_BLOCK;
            case SUNLIT_BIRCH_VALLEY -> patchNoise > 0.52f ? MOSS_BLOCK : GRASS_BLOCK;
            case ANCIENT_PINE_FOREST -> patchNoise > 0.22f ? PODZOL : GRASS_BLOCK;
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
            case ANCIENT_PINE_FOREST -> (SeededHash.hash2D(wx >> 2, wz >> 2, seed) & 7L) == 0L ? COARSE_DIRT : DIRT;
            default -> DIRT;
        };
    }

    private static BlockState selectStratifiedCliff(RockProvince province, BiomeId biome, int bandY) {
        if (biome == BiomeId.ARID_DESERT_DUNES) {
            int m = Math.floorMod(bandY, 24);
            if (m < 14) {
                return SANDSTONE;
            }
            return m < 20 ? RED_SANDSTONE : TERRACOTTA;
        }
        int mod24 = Math.floorMod(bandY, 24);
        int mod32 = Math.floorMod(bandY, 32);
        return switch (province) {
            case GRANITE_SHIELD -> {
                if (mod24 < 5) {
                    yield GRANITE;
                }
                yield mod24 < 12 ? ANDESITE : STONE;
            }
            case LIMESTONE_KARST -> mod24 < 6 ? CALCITE : (mod24 < 10 ? ANDESITE : STONE);
            case SEDIMENTARY_BASIN -> {
                if (mod32 < 2) {
                    yield TERRACOTTA;
                }
                yield mod32 < 8 ? SANDSTONE : STONE;
            }
            case BASALT_VOLCANIC -> mod24 < 6 ? TUFF : ANDESITE;
        };
    }

    private static BlockState selectSubmergedBed(
            SurfaceColumn col,
            int wx,
            int wz,
            float patchNoise,
            long seed
    ) {
        if (col.waterKind == HydroTileData.WATER_RIVER || col.waterKind == HydroTileData.WATER_WATERFALL) {
            return (SeededHash.hash2D(wx >> 1, wz >> 1, seed) & 3L) == 0L ? SAND : GRAVEL;
        }
        if (col.geothermalHeat > 0.28f && col.waterKind == HydroTileData.WATER_OCEAN) {
            return patchNoise > 0.15f ? TUFF : (patchNoise < -0.15f ? SMOOTH_BASALT : BASALT);
        }
        if (col.biome == BiomeId.CORAL_REEF_SHALLOWS) {
            return SAND;
        }
        return (SeededHash.hash2D(wx >> 1, wz >> 1, seed) & 1L) == 0L ? GRAVEL : SAND;
    }

    private static boolean isSolidRockBlock(BlockState existing) {
        return existing != AIR && existing != WATER && existing != LAVA;
    }

    private static void setBlockIfSolid(ChunkAccess chunk, int lx, int wy, int lz, BlockState state) {
        if (isSolidRockBlock(getBlockUnchecked(chunk, lx, wy, lz))) {
            setBlockUnchecked(chunk, lx, wy, lz, state);
        }
    }

    private static void fillDepth(ChunkAccess chunk, int lx, int lz, int startY, int minY, int count, BlockState state) {
        int endY = Math.max(minY + 1, startY - count + 1);
        for (int y = startY; y >= endY; y--) {
            if (!isSolidRockBlock(getBlockUnchecked(chunk, lx, y, lz))) {
                break;
            }
            setBlockUnchecked(chunk, lx, y, lz, state);
        }
    }

    private static BlockState getBlockUnchecked(ChunkAccess chunk, int lx, int wy, int lz) {
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(wy));
        return section.getBlockState(lx, wy & 15, lz);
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
        // 3D caves and seabed vents are handled inside fillFromNoise so fluids and heightmaps stay unified.
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion level) {
        ChunkPos chunkPos = level.getCenter();
        int spawnY = level.getMaxBuildHeight() - 1;
        WorldTerrainSampler active = this.sampler.get();
        if (active != null) {
            SurfaceColumn col = new SurfaceColumn();
            active.sampleColumn(chunkPos.getMinBlockX() + 8, chunkPos.getMinBlockZ() + 8, new WorldTerrainSampler.Scratch(), col);
            spawnY = Math.clamp(col.surfaceBlockY(), level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
        }
        Holder<Biome> biome = level.getBiome(chunkPos.getWorldPosition().atY(spawnY));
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
        int topY = active.sampleTopSolidOrWaterY(x, z, includeWater, new WorldTerrainSampler.Scratch(), new SurfaceColumn());
        int clamped = Math.clamp(topY, level.getMinBuildHeight() + 1, level.getMaxBuildHeight() - 1);
        return clamped + 1;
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
                "EWG [%s] %s | %s | y=%.1f ws=%.1f Q=%.0f | hot=%.2fms | cache=%.1f/%dMB",
                presetId, col.biome, col.rockProvince, col.surfaceHeight, col.waterSurface,
                col.flowFlux, averageHotChunkMs(), cacheMb, cacheBudgetMb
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