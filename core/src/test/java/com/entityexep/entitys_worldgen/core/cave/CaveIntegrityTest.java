package com.entityexep.entitys_worldgen.core.cave;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.ModuleToggles;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;
import com.entityexep.entitys_worldgen.core.tile.TileKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
            float conv,
            float transform,
            float geo,
            RockProvince province,
            byte waterKind
    ) {
        GeologicalCaveSampler.ColumnContext ctx = new GeologicalCaveSampler.ColumnContext();
        ctx.surfaceHeight = surfaceY;
        ctx.continentalness = cont;
        ctx.plateConvergence = conv;
        ctx.plateTransform = transform;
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
                dst.continentalness = src.continentalness;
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
        GeologicalCaveSampler.ColumnContext col = column(120.0f, 0.45f, 0.7f, 0.6f, 0.8f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
        GeologicalCaveSampler.ChunkCaveGrid grid = new GeologicalCaveSampler.ChunkCaveGrid(sampler.heightRange());
        sampler.fillChunkGrid(0, 0, uniformChunkContext(col), grid);

        assertFalse(grid.isActive());
        CaveSample sample = new CaveSample();
        for (int y = -120; y <= 100; y += 8) {
            sampler.sampleBlock(4, y, 4, col, grid, sample);
            assertFalse(sample.isCarved());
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
            GeologicalCaveSampler.ColumnContext col = column(110.0f, 0.50f, 0.8f, 0.7f, 0.9f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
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
    void coverThicknessStrictlyEnforcedEvenAtEntranceCoords() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext probeLand = column(110.0f, 0.45f, 0.6f, 0.5f, 0.1f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);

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
        assertTrue(entranceX != Integer.MIN_VALUE, "Failed to find a test surface entrance cell");

        CaveSample sample = new CaveSample();
        for (byte waterKind : new byte[]{HydroTileData.WATER_RIVER, HydroTileData.WATER_WATERFALL, HydroTileData.WATER_LAKE}) {
            GeologicalCaveSampler.ColumnContext wet = column(110.0f, 0.45f, 0.6f, 0.5f, 0.1f, RockProvince.LIMESTONE_KARST, waterKind);
            assertEquals(GeologicalCaveSampler.RIVER_LAKE_COVER, sampler.requiredCoverBlocks(entranceX, entranceZ, wet));
            for (int y = 99; y <= 112; y++) {
                sampler.samplePoint(entranceX, y, entranceZ, wet, sample);
                assertFalse(sample.isCarved(), "River/lake cover breached at y=" + y);
            }
        }

        GeologicalCaveSampler.ColumnContext ocean = column(30.0f, -0.35f, 0.2f, 0.2f, 0.1f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN);
        assertEquals(GeologicalCaveSampler.OCEAN_COVER, sampler.requiredCoverBlocks(entranceX, entranceZ, ocean));
        for (int y = 25; y <= 32; y++) {
            sampler.samplePoint(entranceX, y, entranceZ, ocean, sample);
            assertFalse(sample.isCarved(), "Ocean cover breached at y=" + y);
        }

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
        assertTrue(dryChecked > 500);
    }

    @Test
    void diagonalEntranceShaftConnectsDownPastFiftyBlocksToKarstHorizon() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext karst = column(120.0f, 0.45f, 0.2f, 0.2f, 0.05f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);

        int mouthX = Integer.MIN_VALUE;
        int mouthZ = 0;
        for (int wz = -1000; wz <= 1000 && mouthX == Integer.MIN_VALUE; wz += 8) {
            for (int wx = -1000; wx <= 1000; wx += 8) {
                if (sampler.surfaceEntranceOpenness(wx, wz, karst) > 0.8f) {
                    mouthX = wx;
                    mouthZ = wz;
                    break;
                }
            }
        }
        assertTrue(mouthX != Integer.MIN_VALUE, "Failed to find an active karst entrance mouth");

        CaveSample sample = new CaveSample();
        int levelsOpen = 0;
        int totalLevels = 0;
        for (int y = 110; y >= 36; y -= 4) {
            totalLevels++;
            boolean anyOpen = false;
            for (int dz = -44; dz <= 44 && !anyOpen; dz += 4) {
                for (int dx = -44; dx <= 44; dx += 4) {
                    sampler.samplePoint(mouthX + dx, y, mouthZ + dz, karst, sample);
                    if (sample.isCarved()) {
                        anyOpen = true;
                        break;
                    }
                }
            }
            if (anyOpen) {
                levelsOpen++;
            }
        }
        assertEquals(totalLevels, levelsOpen, "Entrance shaft disconnected before reaching karst horizon");
    }

    @Test
    void allFiveCaveTypesGenerateWithExpectedFluids() {
        WorldPresetConfig base = WorldPresetConfig.balancedContinents();
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, base);
        ModuleToggles noUnderRivers = new ModuleToggles(true, true, true, false, true, true, true, true);
        GeologicalCaveSampler dryKarstSampler = new GeologicalCaveSampler(42L, withModules(base, noUnderRivers));
        CaveSample sample = new CaveSample();

        GeologicalCaveSampler.ColumnContext karst = column(110.0f, 0.45f, 0.2f, 0.2f, 0.05f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);
        int karstCarved = 0;
        int karstWater = 0;
        int karstDryWater = 0;
        for (int z = 0; z < 512; z += 16) {
            for (int x = 0; x < 512; x += 16) {
                for (int y = -36; y <= 56; y += 4) {
                    sampler.samplePoint(x, y, z, karst, sample);
                    if (sample.type == CaveType.KARST_RIVER) {
                        karstCarved++;
                        if (sample.fillKind == CaveSample.FILL_WATER) {
                            karstWater++;
                        }
                    }
                    dryKarstSampler.samplePoint(x, y, z, karst, sample);
                    if (sample.fillKind == CaveSample.FILL_WATER) {
                        karstDryWater++;
                    }
                }
            }
        }
        assertTrue(karstCarved > 40, "Expected KARST_RIVER volume, got " + karstCarved);
        assertTrue(karstWater > 8, "Expected karst underground river water, got " + karstWater);
        assertEquals(0, karstDryWater, "undergroundRiversEnabled=false must suppress karst river water");

        GeologicalCaveSampler.ColumnContext mtn = column(290.0f, 0.55f, 0.6f, 0.4f, 0.05f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        int cathedralCount = countType(sampler, mtn, 0, 512, 90, 240, CaveType.MOUNTAIN_CATHEDRAL);
        assertTrue(cathedralCount > 80, "Expected MOUNTAIN_CATHEDRAL volume, got " + cathedralCount);

        GeologicalCaveSampler.ColumnContext tect = column(110.0f, 0.40f, 0.75f, 0.65f, 0.05f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        int tectCount = countType(sampler, tect, 0, 512, -110, 55, CaveType.TECTONIC_GALLERY);
        assertTrue(tectCount > 50, "Expected TECTONIC_GALLERY volume, got " + tectCount);

        GeologicalCaveSampler.ColumnContext ocean = column(35.0f, -0.40f, 0.2f, 0.2f, 0.05f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN);
        int grottoCount = 0;
        for (int z = 0; z < 512; z += 16) {
            for (int x = 0; x < 512; x += 16) {
                for (int y = -36; y <= 28; y += 4) {
                    sampler.samplePoint(x, y, z, ocean, sample);
                    if (sample.type == CaveType.FLOODED_GROTTO) {
                        grottoCount++;
                        assertEquals(CaveSample.FILL_WATER, sample.fillKind);
                    }
                }
            }
        }
        assertTrue(grottoCount > 40, "Expected FLOODED_GROTTO volume, got " + grottoCount);

        GeologicalCaveSampler.ColumnContext volc = column(120.0f, 0.45f, 0.3f, 0.2f, 0.85f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
        int volcLava = 0;
        int volcTotal = 0;
        for (int z = 0; z < 512; z += 16) {
            for (int x = 0; x < 512; x += 16) {
                for (int y = -118; y <= 30; y += 4) {
                    sampler.samplePoint(x, y, z, volc, sample);
                    if (sample.type == CaveType.VOLCANIC_MAGMA) {
                        volcTotal++;
                        if (sample.fillKind == CaveSample.FILL_LAVA) {
                            volcLava++;
                        }
                    }
                }
            }
        }
        assertTrue(volcTotal > 80, "Expected VOLCANIC_MAGMA volume, got " + volcTotal);
        assertTrue(volcLava > 20, "Expected volcanic lava volume, got " + volcLava);
    }

    @Test
    void mountainCathedralCreatesTallHallsWithPillars() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext mtn = column(290.0f, 0.55f, 0.6f, 0.4f, 0.05f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
        CaveSample sample = new CaveSample();

        int maxSpan = 0;
        boolean foundInteriorPillar = false;
        for (int z = -256; z < 768; z += 12) {
            for (int x = -256; x < 768; x += 12) {
                int run = 0;
                int bestRun = 0;
                for (int y = 78; y <= 240; y++) {
                    sampler.samplePoint(x, y, z, mtn, sample);
                    if (sample.type == CaveType.MOUNTAIN_CATHEDRAL && sample.isCarved()) {
                        run++;
                        if (run > bestRun) {
                            bestRun = run;
                        }
                    } else {
                        run = 0;
                    }
                }
                if (bestRun > maxSpan) {
                    maxSpan = bestRun;
                }
                if (bestRun >= 30 && !foundInteriorPillar) {
                    sampler.samplePoint(x + 8, 160, z, mtn, sample);
                    boolean n1 = sample.isCarved();
                    sampler.samplePoint(x - 8, 160, z, mtn, sample);
                    boolean n2 = sample.isCarved();
                    sampler.samplePoint(x, 160, z + 8, mtn, sample);
                    boolean n3 = sample.isCarved();
                    if (!n1 || !n2 || !n3) {
                        foundInteriorPillar = true;
                    }
                }
            }
        }
        assertTrue(maxSpan >= 30, "Expected cathedral vertical hall >= 30 blocks, got " + maxSpan);
        assertTrue(foundInteriorPillar, "Expected natural rock pillars flanking tall cathedral halls");
    }

    @Test
    void karstAndOceanWaterStaySeparatedFromDeepLava() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext karst = column(110.0f, 0.45f, 0.2f, 0.2f, 0.05f, RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);
        GeologicalCaveSampler.ColumnContext ocean = column(35.0f, -0.40f, 0.2f, 0.2f, 0.05f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN);
        CaveSample sample = new CaveSample();

        int safeTopY = GeologicalCaveSampler.GLOBAL_LAVA_Y + 10;
        for (int z = -256; z <= 256; z += 16) {
            for (int x = -256; x <= 256; x += 16) {
                for (int y = -120; y <= safeTopY; y += 2) {
                    sampler.samplePoint(x, y, z, karst, sample);
                    assertTrue(sample.fillKind != CaveSample.FILL_WATER, "Karst water too close to lava at y=" + y);
                    sampler.samplePoint(x, y, z, ocean, sample);
                    assertTrue(sample.fillKind != CaveSample.FILL_WATER, "Ocean grotto water too close to lava at y=" + y);
                    if (y >= -46) {
                        assertTrue(sample.type != CaveType.VOLCANIC_MAGMA,
                                "Sub-oceanic volcanic magma breached basalt cap at y=" + y);
                    }
                }
            }
        }
    }

    @Test
    void volcanicMagmaPocketsMaintainExactFlatLavaSurfacePerCell() {
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(42L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext volc = column(120.0f, 0.45f, 0.2f, 0.2f, 0.90f, RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
        CaveSample sample = new CaveSample();
        int cellSize = (int) GeologicalCaveSampler.MAGMA_CELL_SIZE;
        Map<Long, Integer> lavaSurfaceByCell = new HashMap<>();

        for (int z = -660; z <= 660; z += 6) {
            for (int x = -660; x <= 660; x += 6) {
                int expectedLavaY = sampler.magmaPocketLavaYAt(x, z, volc.surfaceHeight);
                if (expectedLavaY == Integer.MIN_VALUE) {
                    continue;
                }
                int maxLavaHere = Integer.MIN_VALUE;
                for (int y = GeologicalCaveSampler.GLOBAL_LAVA_Y + 1; y <= 20; y++) {
                    sampler.samplePoint(x, y, z, volc, sample);
                    if (sample.fillKind == CaveSample.FILL_LAVA) {
                        maxLavaHere = y;
                    }
                }
                if (maxLavaHere > Integer.MIN_VALUE) {
                    assertTrue(maxLavaHere <= expectedLavaY,
                            "Lava exceeded pocket level at (" + x + ", " + z + ")");
                    sampler.samplePoint(x, maxLavaHere + 1, z, volc, sample);
                    // Only free lava-to-air surfaces define the lake surface; outer rims press against solid basalt ceilings.
                    if (sample.fillKind == CaveSample.FILL_AIR) {
                        long key = TileKey.pack(Math.floorDiv(x, cellSize), Math.floorDiv(z, cellSize));
                        Integer prev = lavaSurfaceByCell.putIfAbsent(key, maxLavaHere);
                        if (prev != null) {
                            assertEquals(prev, maxLavaHere,
                                    "Sloped magma pocket lava surface inside cell at (" + x + ", " + z + ")");
                        }
                        assertEquals(expectedLavaY, maxLavaHere);
                    }
                }
            }
        }
        assertFalse(lavaSurfaceByCell.isEmpty(), "Expected at least one open geothermal magma pocket surface");
    }

    @Test
    void chunkGridMatchesAtSharedBoundaryAndIsThreadSafe() throws Exception {
        HeightRange range = HeightRange.extendedDefault();
        GeologicalCaveSampler sampler = new GeologicalCaveSampler(1337L, WorldPresetConfig.balancedContinents());
        GeologicalCaveSampler.ColumnContext col = column(160.0f, 0.50f, 0.65f, 0.45f, 0.35f, RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY);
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
                            sampler.sampleBlock(lx, 12, lz, col, left, sample);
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

    private static int countType(
            GeologicalCaveSampler sampler,
            GeologicalCaveSampler.ColumnContext col,
            int minXZ,
            int maxXZ,
            int minY,
            int maxY,
            CaveType target
    ) {
        CaveSample sample = new CaveSample();
        int count = 0;
        for (int z = minXZ; z < maxXZ; z += 16) {
            for (int x = minXZ; x < maxXZ; x += 16) {
                for (int y = minY; y <= maxY; y += 4) {
                    sampler.samplePoint(x, y, z, col, sample);
                    if (sample.type == target && sample.isCarved()) {
                        count++;
                    }
                }
            }
        }
        return count;
    }
}