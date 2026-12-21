package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.sampler.SurfaceColumn;
import com.entityexep.entitys_worldgen.core.sampler.WorldTerrainSampler;
import com.entityexep.entitys_worldgen.core.tile.BoundedTileCache;
import com.entityexep.entitys_worldgen.core.tile.TileKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HydrologyIntegrityTest {

    @Test
    void tileKeyPackUnpackHandlesNegatives() {
        int[][] samples = {{0, 0}, {-1, -1}, {-12345, 67890}, {Integer.MIN_VALUE, Integer.MAX_VALUE}};
        for (int[] s : samples) {
            long key = TileKey.pack(s[0], s[1]);
            assertEquals(s[0], TileKey.unpackX(key));
            assertEquals(s[1], TileKey.unpackZ(key));
        }
    }

    @Test
    void riversNeverFlowUphillInsideTile() {
        HydroTileProvider provider = new HydroTileProvider(
                42L, WorldPresetConfig.balancedContinents(), 128, 64, 16, 64
        );
        HydroTileData tile = provider.getTile(0, 0);
        int size = tile.gridSize;
        int[] dx = {-1, 1, 0, 0, -1, 1, -1, 1};
        int[] dz = {0, 0, -1, 1, -1, -1, 1, 1};

        for (int z = 1; z < size - 1; z++) {
            for (int x = 1; x < size - 1; x++) {
                int idx = tile.index(x, z);
                byte kind = tile.waterKind[idx];
                if (kind != HydroTileData.WATER_RIVER && kind != HydroTileData.WATER_WATERFALL) {
                    continue;
                }
                float h = tile.height[idx];
                float ws = tile.waterSurface[idx];
                assertTrue(Float.isFinite(h), "Non-finite river bed height at " + idx);
                assertTrue(Float.isFinite(ws), "Non-finite water surface at " + idx);
                assertTrue(ws >= h - 0.01f, "Water surface below riverbed at " + idx);

                boolean hasOutlet = false;
                for (int d = 0; d < 8; d++) {
                    int nIdx = tile.index(x + dx[d], z + dz[d]);
                    if (tile.waterSurface[nIdx] <= ws + 0.01f) {
                        hasOutlet = true;
                        break;
                    }
                }
                assertTrue(hasOutlet, "River cell trapped with no downhill/level neighbor at (" + x + ", " + z + ")");
            }
        }
    }

    @Test
    void riverWaterNeverFloatsAboveBaseTerrain() {
        WorldTerrainSampler sampler = new WorldTerrainSampler(42L, WorldPresetConfig.balancedContinents(), 64);
        WorldTerrainSampler.Scratch scratch = new WorldTerrainSampler.Scratch();
        SurfaceColumn col = new SurfaceColumn();
        float sea = (float) sampler.heightRange().seaLevel();
        // Allows up to 1.5 blocks for flat cross-section leveling on sloped sub-cell banks sealed by BANK_SEAL_WIDTH.
        float maxBankSealTolerance = 1.5f;

        for (int wz = -256; wz < 768; wz += 4) {
            for (int wx = -256; wx < 768; wx += 4) {
                sampler.sampleColumn(wx, wz, scratch, col);
                if (col.waterKind == HydroTileData.WATER_RIVER || col.waterKind == HydroTileData.WATER_WATERFALL) {
                    float cap = Math.max(sea, col.baseHeight) + maxBankSealTolerance;
                    assertTrue(col.waterSurface <= cap,
                            "Floating river water at (" + wx + ", " + wz + "): ws=" + col.waterSurface
                                    + " baseHeight=" + col.baseHeight);
                }
            }
        }
    }

    @Test
    void tileBoundarySeamMatchesNaturalInteriorSlope() {
        HydroTileProvider provider = new HydroTileProvider(
                42L, WorldPresetConfig.balancedContinents(), 128, 64, 16, 64
        );
        HydroTileData left = provider.getTile(0, 0);
        HydroTileData right = provider.getTile(1, 0);
        int size = left.gridSize;

        float maxInteriorDiff = 0.0f;
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size - 1; x++) {
                float d = Math.abs(left.height[z * size + (x + 1)] - left.height[z * size + x]);
                if (d > maxInteriorDiff) {
                    maxInteriorDiff = d;
                }
            }
        }

        float maxSeamDiff = 0.0f;
        for (int z = 0; z < size; z++) {
            float d = Math.abs(right.height[z * size] - left.height[z * size + (size - 1)]);
            if (d > maxSeamDiff) {
                maxSeamDiff = d;
            }
        }

        assertTrue(maxSeamDiff <= Math.max(32.0f, maxInteriorDiff * 1.25f),
                "Seam diff " + maxSeamDiff + " exceeded interior max " + maxInteriorDiff);
    }

    @Test
    void sixteenThreadsProduceIdenticalTileOnce() throws Exception {
        HydroTileProvider provider = new HydroTileProvider(
                1337L, WorldPresetConfig.balancedContinents(), 128, 64, 16, 64
        );
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Callable<HydroTileData>> tasks = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                tasks.add(() -> provider.getTile(0, 0));
            }
            List<Future<HydroTileData>> futures = pool.invokeAll(tasks);
            HydroTileData reference = futures.get(0).get();
            for (Future<HydroTileData> f : futures) {
                HydroTileData current = f.get();
                assertArrayEquals(reference.height, current.height);
                assertArrayEquals(reference.waterSurface, current.waterSurface);
                assertArrayEquals(reference.waterKind, current.waterKind);
            }
            assertEquals(1L, provider.cache().misses());
            assertTrue(provider.cache().currentBytes() <= provider.cache().maxBytes());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void boundedCacheStrictlyEnforcesMemoryLimit() {
        BoundedTileCache<byte[]> cache = new BoundedTileCache<>(4096L, arr -> arr.length);
        for (int i = 0; i < 20; i++) {
            cache.getOrCompute(i, k -> new byte[1024]);
            assertTrue(cache.currentBytes() <= 4096L);
        }
        assertTrue(cache.evictions() >= 15L);
    }

    @Test
    void tilesStayWithinVanillaLiteAndExtendedBounds() {
        for (WorldPresetConfig preset : List.of(
                WorldPresetConfig.balancedContinents(),
                WorldPresetConfig.vanillaHeightLite()
        )) {
            HeightRange range = preset.heightRange();
            HydroTileProvider provider = new HydroTileProvider(99L, preset, 128, 64, 16, 64);
            HydroTileData tile = provider.getTile(0, 0);
            for (float h : tile.height) {
                assertTrue(Float.isFinite(h));
                assertTrue(h >= range.minY() && h <= range.maxBlockY(),
                        "Height " + h + " out of bounds for preset " + preset.id());
            }
        }
    }
}