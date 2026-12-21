package com.entityexep.entitys_worldgen.core.cave;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.ModuleToggles;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.MacroSample;
import com.entityexep.entitys_worldgen.core.macro.MacroTerrainSampler;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaveIntegrityTest {

    private static WorldPresetConfig withModules(WorldPresetConfig base, ModuleToggles modules) {
        return new WorldPresetConfig(
                base.id(), base.heightRange(), modules,
                base.continentScaleBlocks(), base.mountainScaleBlocks(), base.landFraction(),
                base.oceanDepthScale(), base.mountainHeightScale(), base.ridgeSharpness(),
                base.domainWarpBlocks(), base.temperatureScaleBlocks(), base.moistureScaleBlocks(),
                base.erosionStrength(), base.riverFrequency(), base.fantasyRarity()
        );
    }

    private static GeologicalCaveSampler.ColumnContext column(
            float surfaceY,
            float cont,
            float temp,
            float moist,
            float geo,
            RockProvince province,
            byte waterKind
    ) {
        GeologicalCaveSampler.ColumnContext ctx = new GeologicalCaveSampler.ColumnContext();
        ctx.surfaceHeight = surfaceY;
        ctx.surfaceSlope = 0.25f;
        ctx.continentalness = cont;
        ctx.surfaceTemp = temp;
        ctx.surfaceMoist = moist;
        ctx.plateConvergence = 0.55f;
        ctx.plateTransform = 0.45f;
        ctx.geothermalHeat = geo;
        ctx.waterKind = waterKind;
        ctx.nearSurfaceWater = waterKind != HydroTileData.WATER_DRY;
        ctx.setFromDiscreteProvince(province);
        return ctx;
    }

    private static GeologicalCaveSampler.ChunkCaveContext uniformChunkContext(GeologicalCaveSampler.ColumnContext src) {
        GeologicalCaveSampler.ChunkCaveContext ctx = new GeologicalCaveSampler.ChunkCaveContext();
        for (int gz = 0; gz < GeologicalCaveSampler.GRID_XZ; gz++) {
            for (int gx = 0; gx < GeologicalCaveSampler.GRID_XZ; gx++) {
                GeologicalCaveSampler.ColumnContext dst = ctx.column(gx, gz);
                dst.surfaceHeight = src.surfaceHeight;
                dst.surfaceSlope = src.surfaceSlope;
                dst.continentalness = src.continentalness;
                dst.surfaceTemp = src.surfaceTemp;
                dst.surfaceMoist = src.surfaceMoist;
                dst.plateConvergence = src.plateConvergence;
                dst.plateTransform = src.plateTransform;
                dst.geothermalHeat = src.geothermalHeat;
                dst.karstWeight = src.karstWeight;
                dst.graniteWeight = src.graniteWeight;
                dst.sedimentaryWeight = src.sedimentaryWeight;
                dst.basaltWeight = src.basaltWeight;
                dst.waterKind = src.waterKind;
                dst.nearSurfaceWater = src.nearSurfaceWater;
            }
        }
        return ctx;
    }

    @Test
    void cavesDisabledReturnsAllSolid() {
        ModuleToggles noCaves = new ModuleToggles(true, true, false, false, true, true, true, true);
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, withModules(WorldPresetConfig.balancedContinents(), noCaves));
        GeologicalCaveSampler.ColumnContext col = column(120.0f, 0.40f, 0.5f, 0.5f, 0.2f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        GeologicalCaveSampler.ChunkCaveGrid grid = new GeologicalCaveSampler.ChunkCaveGrid(sampler.heightRange());
        sampler.fillChunkGrid(0, 0, uniformChunkContext(col), grid);

        assertFalse(grid.isActive());
        CaveSample sample = new CaveSample();
        for (int y = -248; y <= 100; y += 8) {
            sampler.sampleBlock(4, y, 4, col, grid, sample);
            assertFalse(sample.isCarved());
            assertFalse(sample.nearVoid);
            sampler.samplePoint(4, y, 4, col, sample);
            assertFalse(sample.isCarved());
        }
    }

    @Test
    void bedrockIsNeverBreachedAcrossHeightPresets() {
        CaveSample sample = new CaveSample();
        for (WorldPresetConfig preset : List.of(
                WorldPresetConfig.balancedContinents(),
                WorldPresetConfig.vanillaHeightLite()
        )) {
            GeologicalCaveSampler sampler = new GeologicalCaveSampler(77L, preset);
            GeologicalCaveSampler.ColumnContext col = column(110.0f, 0.45f, 0.5f, 0.5f, 0.8f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
            GeologicalCaveSampler.ChunkCaveGrid grid = new GeologicalCaveSampler.ChunkCaveGrid(preset.heightRange());
            sampler.fillChunkGrid(0, 0, uniformChunkContext(col), grid);

            int minY = preset.heightRange().minY();
            for (int y = minY; y <= minY + GeologicalCaveSampler.BEDROCK_PROTECT_MARGIN; y++) {
                for (int lz = 0; lz < 16; lz += 3) {
                    for (int lx = 0; lx < 16; lx += 3) {
                        sampler.sampleBlock(lx, y, lz, col, grid, sample);
                        assertFalse(sample.isCarved(), "Bedrock carved in " + preset.id() + " at y=" + y);
                        sampler.samplePoint(lx, y, lz, col, sample);
                        assertFalse(sample.isCarved(), "Point bedrock carved in " + preset.id() + " at y=" + y);
                    }
                }
            }
        }
    }

    @Test
    void coverThicknessStrictlyEnforcedAndCliffPortalsStayAwayFromWater() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext probeLand = column(110.0f, 0.45f, 0.5f, 0.5f, 0.1f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);

        int entranceX = Integer.MIN_VALUE;
        int entranceZ = 0;
        for (int wz = -1000; wz <= 1000 && entranceX == Integer.MIN_VALUE; wz += 8) {
            for (int wx = -1000; wx <= 1000; wx += 8) {
                if (sampler.surfaceEntranceOpenness(wx, wz, probeLand) > 0.7f) {
                    entranceX = wx;
                    entranceZ = wz;
                    break;
                }
            }
        }
        assertNotEquals(Integer.MIN_VALUE, entranceX, "Failed to find a test surface entrance cell");

        CaveSample sample = new CaveSample();
        for (byte waterKind : new byte[]{HydroTileData.WATER_RIVER, HydroTileData.WATER_WATERFALL, HydroTileData.WATER_LAKE}) {
            GeologicalCaveSampler.ColumnContext wet = column(110.0f, 0.45f, 0.5f, 0.5f, 0.1f, RockProvince.LIMESTONE_KARST, waterKind);
            wet.surfaceSlope = 1.5f;
            assertEquals(GeologicalCaveSampler.RIVER_LAKE_COVER, sampler.requiredCoverBlocks(entranceX, entranceZ, wet));
            for (int y = 99; y <= 112; y++) {
                sampler.samplePoint(entranceX, y, entranceZ, wet, sample);
                assertFalse(sample.isCarved(), "River/lake cover breached at y=" + y);
            }
        }

        GeologicalCaveSampler.ColumnContext ocean = column(30.0f, -0.35f, 0.5f, 0.5f, 0.1f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN);
        ocean.surfaceSlope = 1.5f;
        assertEquals(GeologicalCaveSampler.OCEAN_COVER, sampler.requiredCoverBlocks(entranceX, entranceZ, ocean));
        for (int y = 25; y <= 32; y++) {
            sampler.samplePoint(entranceX, y, entranceZ, ocean, sample);
            assertFalse(sample.isCarved(), "Ocean cover breached at y=" + y);
        }

        // Steep dry cliffs allow natural hillside cave portals (cover relaxes to 0).
        GeologicalCaveSampler.ColumnContext cliff = column(110.0f, 0.45f, 0.5f, 0.5f, 0.1f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        cliff.surfaceSlope = 1.35f;
        assertEquals(0, sampler.requiredCoverBlocks(0, 0, cliff));

        int dryChecked = 0;
        for (int wz = -256; wz <= 256; wz += 16) {
            for (int wx = -256; wx <= 256; wx += 16) {
                if (sampler.surfaceEntranceOpenness(wx, wz, probeLand) > 0.0f) {
                    continue;
                }
                dryChecked++;
                assertEquals(GeologicalCaveSampler.LAND_COVER, sampler.requiredCoverBlocks(wx, wz, probeLand));
                for (int y = 103; y <= 112; y++) {
                    sampler.samplePoint(wx, y, wz, probeLand, sample);
                    assertFalse(sample.isCarved(), "Land cover breached at (" + wx + "," + y + "," + wz + ")");
                }
            }
        }
        assertTrue(dryChecked > 400);
    }

    @Test
    void entranceMouthsStayOpenOnChunkGridAcrossAllMod8SurfacePhases() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext probe = column(110.0f, 0.45f, 0.5f, 0.5f, 0.05f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);

        int mouthX = Integer.MIN_VALUE;
        int mouthZ = 0;
        float bestOpen = -1.0f;
        for (int wz = -600; wz <= 600; wz += 4) {
            for (int wx = -600; wx <= 600; wx += 4) {
                float op = sampler.surfaceEntranceOpenness(wx, wz, probe);
                if (op > bestOpen) {
                    bestOpen = op;
                    mouthX = wx;
                    mouthZ = wz;
                }
            }
        }
        assertTrue(bestOpen > 0.85f, "Failed to find strong surface entrance mouth");

        int chunkMinX = Math.floorDiv(mouthX, 16) * 16;
        int chunkMinZ = Math.floorDiv(mouthZ, 16) * 16;
        int lx = Math.floorMod(mouthX, 16);
        int lz = Math.floorMod(mouthZ, 16);

        CaveSample sample = new CaveSample();
        GeologicalCaveSampler.ChunkCaveGrid grid = new GeologicalCaveSampler.ChunkCaveGrid(sampler.heightRange());
        // Regression guard against the old wy <= surfaceHeight + 1.5 grid-cap sealing bug at mod-8 phases!
        for (int surfY : new int[]{108, 110, 112, 114}) {
            GeologicalCaveSampler.ColumnContext col = column((float) surfY, 0.45f, 0.5f, 0.5f, 0.05f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);
            sampler.fillChunkGrid(chunkMinX, chunkMinZ, uniformChunkContext(col), grid);
            int reqCover = sampler.requiredCoverBlocks(mouthX, mouthZ, col);
            assertEquals(0, reqCover, "Expected zero cover at center of mouth");
            sampler.sampleBlock(lx, surfY, lz, reqCover, col, grid, sample);
            assertTrue(sample.isCarved(), "Mouth was capped at surfaceY=" + surfY + " on 4x8x4 ChunkCaveGrid");
        }
    }

    @Test
    void multipleDistinctCaveBiomesAppearNearSpawnOnOnePlate() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext granite = column(135.0f, 0.35f, 0.5f, 0.5f, 0.05f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        Set<CaveType> seen = EnumSet.noneOf(CaveType.class);

        for (int z = -512; z <= 512; z += 32) {
            for (int x = -512; x <= 512; x += 32) {
                CaveType tTop = sampler.caveBiomeAt(x, 20, z, granite);
                CaveType tMid = sampler.caveBiomeAt(x, -45, z, granite);
                if (tTop != CaveType.NONE) {
                    seen.add(tTop);
                }
                if (tMid != CaveType.NONE) {
                    seen.add(tMid);
                }
            }
        }
        assertTrue(seen.contains(CaveType.HYPOGENE_MAZE), "Expected HYPOGENE_MAZE in cave mosaic, got " + seen);
        assertTrue(seen.size() >= 6, "Expected >= 6 distinct cave biomes within 1024x1024 on one plate, got " + seen);
    }

    @Test
    void surfaceMacroProvidesFiveLowlandBiomesAndDeepOceansWithoutUnfinishedAnomalies() {
        MacroTerrainSampler macro = new MacroTerrainSampler(42L, WorldPresetConfig.balancedContinents());
        MacroTerrainSampler.Scratch scratch = new MacroTerrainSampler.Scratch();
        Set<BiomeId> seen = EnumSet.noneOf(BiomeId.class);

        for (int z = -4096; z <= 4096; z += 128) {
            for (int x = -4096; x <= 4096; x += 128) {
                MacroSample s = macro.sample(x, z, scratch);
                seen.add(s.biome());
                assertNotEquals(BiomeId.VOLCANIC_CALDERA, s.biome());
                assertNotEquals(BiomeId.PRISMATIC_CRYSTAL_HOLLOW, s.biome());
            }
        }
        assertTrue(seen.contains(BiomeId.TEMPERATE_MEADOW_VALLEY), "Missing TEMPERATE_MEADOW_VALLEY");
        assertTrue(seen.contains(BiomeId.SUNLIT_BIRCH_VALLEY), "Missing SUNLIT_BIRCH_VALLEY");
        assertTrue(seen.contains(BiomeId.ANCIENT_PINE_FOREST), "Missing ANCIENT_PINE_FOREST");
        assertTrue(seen.contains(BiomeId.SAVANNA_STEPPE), "Missing SAVANNA_STEPPE");
        assertTrue(seen.contains(BiomeId.ARID_DESERT_DUNES), "Missing ARID_DESERT_DUNES");
        assertTrue(seen.contains(BiomeId.DEEP_OCEAN), "Missing DEEP_OCEAN");
    }

    @Test
    void zeroVerticalLavaWallsAndStrictOceanBasaltCap() {
        CaveSample sample = new CaveSample();
        for (WorldPresetConfig preset : List.of(
                WorldPresetConfig.balancedContinents(),
                WorldPresetConfig.vanillaHeightLite()
        )) {
            GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, preset);
            GeologicalCaveSampler.ColumnContext land = column(120.0f, 0.45f, 0.5f, 0.5f, 0.85f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
            GeologicalCaveSampler.ColumnContext ocean = column(35.0f, -0.40f, 0.5f, 0.5f, 0.05f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN);
            int lavaY = sampler.globalLavaY();
            int minScanY = preset.heightRange().minY() + 6;

            for (int z = -256; z <= 256; z += 32) {
                for (int x = -256; x <= 256; x += 32) {
                    for (int y = minScanY; y <= 60; y += 2) {
                        sampler.samplePoint(x, y, z, land, sample);
                        if (y > lavaY) {
                            assertNotEquals(CaveSample.FILL_LAVA, sample.fillKind,
                                    "Lava above global flat plane in " + preset.id() + " at y=" + y);
                        }
                        if (y <= -40) {
                            assertNotEquals(CaveSample.FILL_WATER, sample.fillKind,
                                    "Karst water too deep at y=" + y);
                        }

                        sampler.samplePoint(x, y, z, ocean, sample);
                        if (y <= -40) {
                            assertNotEquals(CaveSample.FILL_WATER, sample.fillKind,
                                    "Ocean grotto water breached basalt cap at y=" + y);
                        }
                    }
                }
            }
        }
    }

    @Test
    void sdfShellWrapsAroundCarvedVoidAndUndergroundRiverToggleWorks() {
        WorldPresetConfig base = WorldPresetConfig.balancedContinents();
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, base);
        ModuleToggles noUnderRivers = new ModuleToggles(true, true, true, false, true, true, true, true);
        GeologicalCaveSampler drySampler = new GeologicalCaveSampler(42L, withModules(base, noUnderRivers));

        GeologicalCaveSampler.ColumnContext karst = column(120.0f, 0.40f, 0.30f, 0.75f, 0.0f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);
        CaveSample sample = new CaveSample();
        boolean foundShellWall = false;
        int wetWater = 0;
        int dryWater = 0;

        for (int z = -256; z <= 256; z += 8) {
            for (int x = -256; x <= 256; x += 8) {
                for (int y = 10; y <= 40; y += 4) {
                    sampler.samplePoint(x, y, z, karst, sample);
                    if (sample.fillKind == CaveSample.FILL_WATER) {
                        wetWater++;
                    }
                    if (!sample.isCarved() && sample.nearVoid && sample.type != CaveType.NONE) {
                        foundShellWall = true;
                    }
                    drySampler.samplePoint(x, y, z, karst, sample);
                    if (sample.fillKind == CaveSample.FILL_WATER) {
                        dryWater++;
                    }
                }
            }
        }
        assertTrue(foundShellWall, "Expected 360-degree SDF shell metadata around cave walls");
        assertTrue(wetWater > 8, "Expected KARST_RIVER underground river water, got " + wetWater);
        assertEquals(0, dryWater, "undergroundRiversEnabled=false must suppress karst river water");
    }

    @Test
    void oceanVentFieldProducesSmokersLostCityAndBlueHolesSafely() {
        int sea = 63;
        OceanVentField vents = new OceanVentField(42L, sea);
        OceanVentField.Sample sample = new OceanVentField.Sample();

        vents.sampleColumn(100, 100, 80, 0.9f, 0.9f, 0.9f, sample);
        assertEquals(OceanVentField.FeatureKind.NONE, sample.kind);

        int smokers = 0;
        int smokerThroats = 0;
        int lostCity = 0;
        int lostFlanges = 0;
        int blueHoles = 0;

        for (int z = -1400; z <= 1400; z += 4) {
            for (int x = -1400; x <= 1400; x += 4) {
                vents.sampleColumn(x, z, -20, 0.40f, 0.05f, 0.50f, sample);
                if (sample.kind == OceanVentField.FeatureKind.BLACK_SMOKER) {
                    assertTrue(sample.chimneyTopY <= sea - 5, "Smoker breached sea surface");
                    if (sample.inChimney) {
                        smokers++;
                    }
                    if (sample.inThroat) {
                        assertTrue(sample.throatFloorY < sample.chimneyTopY);
                        smokerThroats++;
                    }
                }

                vents.sampleColumn(x, z, -20, 0.02f, 0.35f, 0.05f, sample);
                if (sample.kind == OceanVentField.FeatureKind.LOST_CITY_TOWER) {
                    assertTrue(sample.chimneyTopY <= sea - 5, "Lost City spire breached sea surface");
                    if (sample.inChimney) {
                        lostCity++;
                        for (int wy = sample.effectiveSurfaceY; wy <= sample.chimneyTopY; wy++) {
                            if (sample.hasLostCityFlange(wy)) {
                                lostFlanges++;
                            }
                        }
                    }
                }

                vents.sampleColumn(x, z, 54, 0.02f, 0.02f, 0.02f, sample);
                if (sample.inBlueHole) {
                    assertTrue(sample.effectiveSurfaceY < 54);
                    assertTrue(sample.effectiveSurfaceY >= -34, "Blue hole breached ocean basalt cap");
                    blueHoles++;
                }
            }
        }
        assertTrue(smokers > 10 && smokerThroats > 2, "Expected Black Smoker chimneys with hollow throats");
        assertTrue(lostCity > 10 && lostFlanges > 10, "Expected Lost City carbonate spires with flanges");
        assertTrue(blueHoles > 10, "Expected shallow-shelf Marine Blue Holes");
    }

    @Test
    void chunkGridMatchesAtSharedBoundaryAndIsThreadSafe() throws Exception {
        HeightRange range = HeightRange.extendedDefault();
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(1337L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext col = column(160.0f, 0.45f, 0.5f, 0.5f, 0.25f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        GeologicalCaveSampler.ChunkCaveContext chunkCtx = uniformChunkContext(col);

        GeologicalCaveSampler.ChunkCaveGrid left = new GeologicalCaveSampler.ChunkCaveGrid(range);
        GeologicalCaveSampler.ChunkCaveGrid right = new GeologicalCaveSampler.ChunkCaveGrid(range);
        sampler.fillChunkGrid(0, 0, chunkCtx, left);
        sampler.fillChunkGrid(16, 0, chunkCtx, right);

        for (int gz = 0; gz < GeologicalCaveSampler.GRID_XZ; gz++) {
            for (int gy = 0; gy < left.maxNodesY; gy++) {
                assertEquals(left.densityAt(4, gy, gz), right.densityAt(0, gy, gz), 0.0f);
                assertEquals(left.typeAt(4, gy, gz), right.typeAt(0, gy, gz));
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<float[]>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                tasks.add(() -> {
                    CaveSample sample = new CaveSample();
                    float[] out = new float[16 * 16];
                    int ptr = 0;
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            sampler.sampleBlock(lx, -130, lz, col, left, sample);
                            out[ptr++] = sample.isCarved() ? sample.density : -1.0f;
                        }
                    }
                    return out;
                });
            }
            List<Future<float[]>> futures = pool.invokeAll(tasks);
            float[] ref = futures.get(0).get();
            for (Future<float[]> f : futures) {
                assertArrayEquals(ref, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}