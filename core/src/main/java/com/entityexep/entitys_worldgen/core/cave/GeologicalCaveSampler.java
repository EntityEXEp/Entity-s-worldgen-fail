package com.entityexep.entitys_worldgen.core.cave;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;
import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;

import java.util.Arrays;

/**
 * Speleogenesis v5.2: organic, multi-horizon real-world cave engine on a 4x8x4 trilinear grid:
 * - Pinch-and-swell passage width/height modulation plus 2-octave 3D rock fracture roughness
 *   (damped near floors so passages stay walkable while walls look naturally ragged, never "metro")
 * - Shallow Hillside/Mountain Horizon (H_hill) + 4th ramp linking hills directly to deep networks
 * - Steep rocky cliff breakout portals (surfaceSlope >= 0.88 away from water) plus fixed
 *   185m surface entrance ramps extending through the coarse ceiling node so mouths never self-seal
 */
public final class GeologicalCaveSampler {

    public static final int STEP_XZ = 4;
    public static final int STEP_Y = 8;
    public static final int GRID_XZ = 5;

    public static final int BEDROCK_PROTECT_MARGIN = 5;
    public static final int RIVER_LAKE_COVER = 12;
    public static final int LAND_COVER = 8;
    public static final int OCEAN_COVER = 6;
    public static final float SHELL_BAND = -0.18f;
    public static final int GLOBAL_LAVA_Y = -54;

    private static final float SOLID_SENTINEL = -0.55f;
    private static final float DENSITY_LIMIT = 0.55f;
    private static final float ENV_PENALTY = 0.65f;
    private static final float SMOOTH_UNION_K = 0.08f;

    public static final double ENTRANCE_CELL_SIZE = 185.0;
    private static final double ENTRANCE_SPAWN_CHANCE = 0.34;
    private static final double ENTRANCE_MAX_DROP = 130.0;
    private static final int MAX_CACHED_ENTRANCES = 4;

    private static final long OFFSET_Z_SALT = 0x7A4B2E19C3D5F681L;
    private static final long ACTIVE_SALT = 0x9E3779B97F4A7C15L;
    private static final long SIZE_SALT = 0x2545F4914F6CDD1DL;
    private static final long ANGLE_SALT = 0xD1B54A32D192ED03L;

    private final HeightRange range;
    private final int minY;
    private final int maxY;
    private final float seaLevel;
    private final int globalLavaY;
    private final boolean cavesEnabled;
    private final boolean undergroundRiversEnabled;

    private final float[] horizonBaseY = new float[4];
    private final float[] horizonAmpY = new float[4];
    private final float[] horizonTunnelW = new float[4];
    private final float[] horizonTunnelH = new float[4];
    private final float[] horizonHallAddW = new float[4];
    private final float[] horizonHallAddH = new float[4];
    private final float[] rampTopY = new float[4];
    private final float[] rampBotY = new float[4];

    private final long[] seedHFloor = new long[4];
    private final long[] seedHWarp = new long[4];
    private final long[] seedHPath = new long[4];
    private final long[] seedHRoom = new long[4];
    private final long[] seedHPillar = new long[4];
    private final long[] seedHSwell = new long[4];

    private final long[] seedRWarp = new long[4];
    private final long[] seedRPath = new long[4];
    private final long[] seedRSlope = new long[4];

    private final long seedRoughCoarse;
    private final long seedRoughFine;
    private final long seedMazeWarp;
    private final long seedBiomeTemp;
    private final long seedBiomeMoist;
    private final long seedAquifer;
    private final long seedEntranceCell;
    private final long seedEntranceWarp;

    public GeologicalCaveSampler(long worldSeed, WorldPresetConfig config) {
        this.range = config.heightRange();
        this.minY = range.minY();
        this.maxY = range.maxBlockY();
        this.seaLevel = (float) range.seaLevel();
        this.cavesEnabled = config.modules().cavesEnabled();
        this.undergroundRiversEnabled = config.modules().undergroundRiversEnabled();

        if (minY <= -240) {
            this.globalLavaY = -202;
            initHorizons(
                    new float[]{28.0f, -45.0f, -130.0f, -208.0f},
                    new float[]{11.0f, 16.0f, 20.0f, 4.0f},
                    new float[]{0.135f, 0.145f, 0.165f, 0.145f},
                    new float[]{9.0f, 11.0f, 14.0f, 16.0f},
                    new float[]{0.21f, 0.24f, 0.29f, 0.30f},
                    new float[]{18.0f, 22.0f, 28.0f, 22.0f},
                    new float[]{32.0f, -42.0f, -126.0f, 102.0f},
                    new float[]{-47.0f, -132.0f, -200.0f, 26.0f}
            );
        } else if (minY <= -112) {
            this.globalLavaY = -104;
            initHorizons(
                    new float[]{26.0f, -38.0f, -74.0f, -110.0f},
                    new float[]{10.0f, 12.0f, 10.0f, 3.0f},
                    new float[]{0.135f, 0.145f, 0.155f, 0.140f},
                    new float[]{9.0f, 11.0f, 13.0f, 14.0f},
                    new float[]{0.21f, 0.23f, 0.26f, 0.26f},
                    new float[]{16.0f, 20.0f, 22.0f, 18.0f},
                    new float[]{28.0f, -36.0f, -72.0f, 96.0f},
                    new float[]{-40.0f, -76.0f, -102.0f, 24.0f}
            );
        } else {
            this.globalLavaY = GLOBAL_LAVA_Y;
            initHorizons(
                    new float[]{26.0f, -14.0f, -36.0f, -58.0f},
                    new float[]{8.0f, 9.0f, 6.0f, 2.0f},
                    new float[]{0.135f, 0.145f, 0.150f, 0.135f},
                    new float[]{9.0f, 10.0f, 11.0f, 11.0f},
                    new float[]{0.20f, 0.22f, 0.24f, 0.22f},
                    new float[]{16.0f, 18.0f, 18.0f, 14.0f},
                    new float[]{28.0f, -12.0f, -34.0f, 88.0f},
                    new float[]{-16.0f, -38.0f, -52.0f, 24.0f}
            );
        }

        for (int i = 0; i < 4; i++) {
            long base = 9200L + i * 16L;
            this.seedHFloor[i] = SeededHash.deriveSeed(worldSeed, base + 1L);
            this.seedHWarp[i] = SeededHash.deriveSeed(worldSeed, base + 2L);
            this.seedHPath[i] = SeededHash.deriveSeed(worldSeed, base + 3L);
            this.seedHRoom[i] = SeededHash.deriveSeed(worldSeed, base + 4L);
            this.seedHPillar[i] = SeededHash.deriveSeed(worldSeed, base + 5L);
            this.seedHSwell[i] = SeededHash.deriveSeed(worldSeed, base + 6L);
        }
        for (int i = 0; i < 4; i++) {
            long base = 9300L + i * 16L;
            this.seedRWarp[i] = SeededHash.deriveSeed(worldSeed, base + 1L);
            this.seedRPath[i] = SeededHash.deriveSeed(worldSeed, base + 2L);
            this.seedRSlope[i] = SeededHash.deriveSeed(worldSeed, base + 3L);
        }

        this.seedRoughCoarse = SeededHash.deriveSeed(worldSeed, 9401L);
        this.seedRoughFine = SeededHash.deriveSeed(worldSeed, 9408L);
        this.seedMazeWarp = SeededHash.deriveSeed(worldSeed, 9407L);
        this.seedBiomeTemp = SeededHash.deriveSeed(worldSeed, 9402L);
        this.seedBiomeMoist = SeededHash.deriveSeed(worldSeed, 9403L);
        this.seedAquifer = SeededHash.deriveSeed(worldSeed, 9404L);
        this.seedEntranceCell = SeededHash.deriveSeed(worldSeed, 9405L);
        this.seedEntranceWarp = SeededHash.deriveSeed(worldSeed, 9406L);
    }

    @SuppressWarnings("java:S107")
    private void initHorizons(
            float[] baseY,
            float[] ampY,
            float[] tunW,
            float[] tunH,
            float[] hallW,
            float[] hallH,
            float[] rTop,
            float[] rBot
    ) {
        System.arraycopy(baseY, 0, horizonBaseY, 0, 4);
        System.arraycopy(ampY, 0, horizonAmpY, 0, 4);
        System.arraycopy(tunW, 0, horizonTunnelW, 0, 4);
        System.arraycopy(tunH, 0, horizonTunnelH, 0, 4);
        System.arraycopy(hallW, 0, horizonHallAddW, 0, 4);
        System.arraycopy(hallH, 0, horizonHallAddH, 0, 4);
        System.arraycopy(rTop, 0, rampTopY, 0, 4);
        System.arraycopy(rBot, 0, rampBotY, 0, 4);
    }

    public boolean cavesEnabled() {
        return cavesEnabled;
    }

    public boolean undergroundRiversEnabled() {
        return undergroundRiversEnabled;
    }

    public HeightRange heightRange() {
        return range;
    }

    public int globalLavaY() {
        return globalLavaY;
    }

    public static final class ColumnContext {
        public float surfaceHeight;
        public float surfaceSlope;
        public float continentalness;
        public float plateConvergence;
        public float plateTransform;
        public float geothermalHeat;
        public float surfaceTemp = 0.5f;
        public float surfaceMoist = 0.5f;
        public float karstWeight;
        public float graniteWeight;
        public float sedimentaryWeight;
        public float basaltWeight;
        public byte waterKind = HydroTileData.WATER_DRY;
        public boolean nearSurfaceWater;

        public void reset() {
            this.surfaceHeight = 0.0f;
            this.surfaceSlope = 0.0f;
            this.continentalness = 0.0f;
            this.plateConvergence = 0.0f;
            this.plateTransform = 0.0f;
            this.geothermalHeat = 0.0f;
            this.surfaceTemp = 0.5f;
            this.surfaceMoist = 0.5f;
            this.karstWeight = 0.0f;
            this.graniteWeight = 0.0f;
            this.sedimentaryWeight = 0.0f;
            this.basaltWeight = 0.0f;
            this.waterKind = HydroTileData.WATER_DRY;
            this.nearSurfaceWater = false;
        }

        public void setFromDiscreteProvince(RockProvince province) {
            this.karstWeight = province == RockProvince.LIMESTONE_KARST ? 1.0f : 0.0f;
            this.graniteWeight = province == RockProvince.GRANITE_SHIELD ? 1.0f : 0.0f;
            this.sedimentaryWeight = province == RockProvince.SEDIMENTARY_BASIN ? 1.0f : 0.0f;
            this.basaltWeight = province == RockProvince.BASALT_VOLCANIC ? 1.0f : 0.0f;
        }
    }

    public static final class ChunkCaveContext {
        private final ColumnContext[] columns = new ColumnContext[GRID_XZ * GRID_XZ];

        public ChunkCaveContext() {
            for (int i = 0; i < columns.length; i++) {
                columns[i] = new ColumnContext();
            }
        }

        public ColumnContext column(int gx, int gz) {
            return columns[gz * GRID_XZ + gx];
        }
    }

    public static final class ChunkCaveGrid {
        public final int minY;
        public final int maxY;
        public final int maxNodesY;
        final float[] density;
        final byte[] typeOrdinal;
        final float[] aquiferY = new float[GRID_XZ * GRID_XZ];
        final int[] colMaxNodeY = new int[GRID_XZ * GRID_XZ];
        int chunkMinX;
        int chunkMinZ;
        boolean active;

        public ChunkCaveGrid(HeightRange range) {
            this.minY = range.minY();
            this.maxY = range.maxBlockY();
            this.maxNodesY = (range.height() >> 3) + 1;
            int totalNodes = GRID_XZ * GRID_XZ * maxNodesY;
            this.density = new float[totalNodes];
            this.typeOrdinal = new byte[totalNodes];
        }

        public int nodeIndex(int gx, int gy, int gz) {
            return (gz * GRID_XZ + gx) * maxNodesY + gy;
        }

        public int nodeWorldY(int gy) {
            return minY + (gy << 3);
        }

        public float densityAt(int gx, int gy, int gz) {
            return density[nodeIndex(gx, gy, gz)];
        }

        public CaveType typeAt(int gx, int gy, int gz) {
            return CaveType.byOrdinal(typeOrdinal[nodeIndex(gx, gy, gz)]);
        }

        public boolean isActive() {
            return active;
        }
    }

    private static final class ColumnHorizons {
        final float[] hFloorY = new float[4];
        final float[] hU = new float[4];
        final float[] hCeilH = new float[4];
        final float[] hHall = new float[4];
        final float[] hPillarCut = new float[4];
        final float[] rFloorY = new float[4];
        final float[] rU = new float[4];
        boolean hillActive;
        float hillFloorY;
        float hillU;
        float hillCeilH;
        float hillPillarCut;
        float karstU;
        float karstBarrier;
        float mazeU;
        float mazeGate;
        float breakdownLift;
    }

    private static final class EntranceCandidates {
        int count;
        final double[] mouthX = new double[MAX_CACHED_ENTRANCES];
        final double[] mouthZ = new double[MAX_CACHED_ENTRANCES];
        final double[] cosA = new double[MAX_CACHED_ENTRANCES];
        final double[] sinA = new double[MAX_CACHED_ENTRANCES];
        final double[] driftSpeed = new double[MAX_CACHED_ENTRANCES];
    }

    public void fillChunkGrid(int chunkMinX, int chunkMinZ, ChunkCaveContext ctx, ChunkCaveGrid grid) {
        grid.chunkMinX = chunkMinX;
        grid.chunkMinZ = chunkMinZ;
        if (!cavesEnabled) {
            grid.active = false;
            Arrays.fill(grid.density, SOLID_SENTINEL);
            Arrays.fill(grid.typeOrdinal, (byte) 0);
            return;
        }
        grid.active = true;

        EntranceCandidates entBuf = new EntranceCandidates();
        ColumnHorizons hBuf = new ColumnHorizons();
        int minNodeWorldY = minY + BEDROCK_PROTECT_MARGIN + 1;

        for (int gz = 0; gz < GRID_XZ; gz++) {
            int wz = chunkMinZ + (gz << 2);
            for (int gx = 0; gx < GRID_XZ; gx++) {
                int wx = chunkMinX + (gx << 2);
                int colIdx = gz * GRID_XZ + gx;
                fillCoarseColumn(wx, wz, ctx.column(gx, gz), colIdx, minNodeWorldY, hBuf, entBuf, grid);
            }
        }
    }

    @SuppressWarnings("java:S107")
    private void fillCoarseColumn(
            int wx,
            int wz,
            ColumnContext col,
            int colIdx,
            int minNodeWorldY,
            ColumnHorizons hBuf,
            EntranceCandidates entBuf,
            ChunkCaveGrid grid
    ) {
        float aquifer = computeKarstAquiferY(wx, wz);
        grid.aquiferY[colIdx] = aquifer;

        // Extend one full coarse node above surfaceHeight so open mouths/portals never get sealed downward.
        int topWorldY = Math.min(maxY, (int) Math.ceil(col.surfaceHeight) + STEP_Y + 4);
        int maxGy = Math.clamp((topWorldY - minY + STEP_Y - 1) >> 3, 0, grid.maxNodesY - 1);
        grid.colMaxNodeY[colIdx] = maxGy;
        int base = colIdx * grid.maxNodesY;

        double bt = computeBiasedCaveTemp(wx, wz, col);
        double bm = computeBiasedCaveMoist(wx, wz, col);
        boolean isOceanCol = isOcean(col);
        CaveType baseLandBiome = resolveLandRegionBiome(bt, bm);

        precomputeColumnHorizons(wx, wz, col, aquifer, baseLandBiome, bt, bm, hBuf);

        entBuf.count = 0;
        if (!isRiverOrLake(col.waterKind) && !isOceanCol && !col.nearSurfaceWater && col.surfaceHeight >= seaLevel + 10.0f) {
            collectNearbyEntrances(wx, wz, entBuf);
        }

        for (int gy = 0; gy <= maxGy; gy++) {
            int wy = minY + (gy << 3);
            if (wy < minNodeWorldY - STEP_Y) {
                grid.density[base + gy] = SOLID_SENTINEL;
                grid.typeOrdinal[base + gy] = 0;
                continue;
            }
            CaveType type = resolveBiomeAtY(wy, col, isOceanCol, baseLandBiome, bt);
            float d = evaluateColumnY(wx, wy, wz, col, isOceanCol, aquifer, type, hBuf, entBuf);
            grid.density[base + gy] = d;
            grid.typeOrdinal[base + gy] = (byte) type.ordinal();
        }

        if (maxGy + 1 < grid.maxNodesY) {
            Arrays.fill(grid.density, base + maxGy + 1, base + grid.maxNodesY, SOLID_SENTINEL);
            Arrays.fill(grid.typeOrdinal, base + maxGy + 1, base + grid.maxNodesY, (byte) 0);
        }
    }

    public boolean isCellAllDeepSolid(int localX, int worldY, int localZ, ChunkCaveGrid grid) {
        if (!grid.active || worldY < minY || worldY > maxY) {
            return true;
        }
        int iy0 = (worldY - minY) >> 3;
        int dy = (iy0 + 1 < grid.maxNodesY) ? 1 : 0;
        int ix0 = localX >> 2;
        int iz0 = localZ >> 2;

        int i000 = grid.nodeIndex(ix0, iy0, iz0);
        int i100 = grid.nodeIndex(ix0 + 1, iy0, iz0);
        int i010 = grid.nodeIndex(ix0, iy0, iz0 + 1);
        int i110 = grid.nodeIndex(ix0 + 1, iy0, iz0 + 1);

        return grid.density[i000] <= SHELL_BAND
                && grid.density[i100] <= SHELL_BAND
                && grid.density[i010] <= SHELL_BAND
                && grid.density[i110] <= SHELL_BAND
                && grid.density[i000 + dy] <= SHELL_BAND
                && grid.density[i100 + dy] <= SHELL_BAND
                && grid.density[i010 + dy] <= SHELL_BAND
                && grid.density[i110 + dy] <= SHELL_BAND;
    }

    public void sampleBlock(
            int localX,
            int worldY,
            int localZ,
            ColumnContext col,
            ChunkCaveGrid grid,
            CaveSample out
    ) {
        if (!grid.active || worldY <= minY + BEDROCK_PROTECT_MARGIN || worldY > maxY) {
            out.setSolid();
            return;
        }
        int requiredCover = requiredCoverBlocks(grid.chunkMinX + localX, grid.chunkMinZ + localZ, col);
        sampleBlock(localX, worldY, localZ, requiredCover, col, grid, out);
    }

    @SuppressWarnings("java:S107")
    public void sampleBlock(
            int localX,
            int worldY,
            int localZ,
            int requiredCover,
            ColumnContext col,
            ChunkCaveGrid grid,
            CaveSample out
    ) {
        if (!grid.active || worldY <= minY + BEDROCK_PROTECT_MARGIN || worldY > maxY
                || worldY > col.surfaceHeight - requiredCover) {
            out.setSolid();
            return;
        }

        int relY = worldY - minY;
        int iy0 = relY >> 3;
        int dy = (iy0 + 1 < grid.maxNodesY) ? 1 : 0;
        float ty = (relY & 7) * 0.125f;

        int ix0 = localX >> 2;
        int ix1 = ix0 + 1;
        float tx = (localX & 3) * 0.25f;

        int iz0 = localZ >> 2;
        int iz1 = iz0 + 1;
        float tz = (localZ & 3) * 0.25f;

        int i000 = grid.nodeIndex(ix0, iy0, iz0);
        int i100 = grid.nodeIndex(ix1, iy0, iz0);
        int i010 = grid.nodeIndex(ix0, iy0, iz1);
        int i110 = grid.nodeIndex(ix1, iy0, iz1);
        int i001 = i000 + dy;
        int i101 = i100 + dy;
        int i011 = i010 + dy;
        int i111 = i110 + dy;

        float d000 = grid.density[i000];
        float d100 = grid.density[i100];
        float d010 = grid.density[i010];
        float d110 = grid.density[i110];
        float d001 = grid.density[i001];
        float d101 = grid.density[i101];
        float d011 = grid.density[i011];
        float d111 = grid.density[i111];

        if (d000 <= SHELL_BAND && d100 <= SHELL_BAND && d010 <= SHELL_BAND && d110 <= SHELL_BAND
                && d001 <= SHELL_BAND && d101 <= SHELL_BAND && d011 <= SHELL_BAND && d111 <= SHELL_BAND) {
            out.setSolid();
            return;
        }

        float c00 = SeededHash.lerp(d000, d100, tx);
        float c10 = SeededHash.lerp(d010, d110, tx);
        float c01 = SeededHash.lerp(d001, d101, tx);
        float c11 = SeededHash.lerp(d011, d111, tx);
        float d = SeededHash.lerp(SeededHash.lerp(c00, c10, tz), SeededHash.lerp(c01, c11, tz), ty);
        if (d <= SHELL_BAND) {
            out.setSolid();
            return;
        }

        CaveType type = selectDominantCornerType(grid, i000, i100, i010, i110, i001, i101, i011, i111);
        if (d <= 0.0f) {
            out.setShell(d, type);
            return;
        }
        float aquifer = interpolateAquifer(grid, ix0, ix1, iz0, iz1, tx, tz);
        byte fill = resolveFillKind(worldY, type, aquifer);
        out.set(d, type, fill);
    }

    public void samplePoint(int worldX, int worldY, int worldZ, ColumnContext col, CaveSample out) {
        if (!cavesEnabled || worldY <= minY + BEDROCK_PROTECT_MARGIN || worldY > maxY) {
            out.setSolid();
            return;
        }
        int requiredCover = requiredCoverBlocks(worldX, worldZ, col);
        if (worldY > col.surfaceHeight - requiredCover) {
            out.setSolid();
            return;
        }

        float aquifer = computeKarstAquiferY(worldX, worldZ);
        double bt = computeBiasedCaveTemp(worldX, worldZ, col);
        double bm = computeBiasedCaveMoist(worldX, worldZ, col);
        boolean isOceanCol = isOcean(col);
        CaveType baseLandBiome = resolveLandRegionBiome(bt, bm);

        ColumnHorizons hBuf = new ColumnHorizons();
        precomputeColumnHorizons(worldX, worldZ, col, aquifer, baseLandBiome, bt, bm, hBuf);

        EntranceCandidates entBuf = new EntranceCandidates();
        if (!isRiverOrLake(col.waterKind) && !isOceanCol && !col.nearSurfaceWater && col.surfaceHeight >= seaLevel + 10.0f) {
            collectNearbyEntrances(worldX, worldZ, entBuf);
        }

        CaveType type = resolveBiomeAtY(worldY, col, isOceanCol, baseLandBiome, bt);
        float d = evaluateColumnY(worldX, worldY, worldZ, col, isOceanCol, aquifer, type, hBuf, entBuf);
        if (d <= SHELL_BAND) {
            out.setSolid();
            return;
        }
        if (d <= 0.0f) {
            out.setShell(d, type);
            return;
        }
        out.set(d, type, resolveFillKind(worldY, type, aquifer));
    }

    public CaveType caveBiomeAt(int worldX, int worldY, int worldZ, ColumnContext col) {
        double bt = computeBiasedCaveTemp(worldX, worldZ, col);
        double bm = computeBiasedCaveMoist(worldX, worldZ, col);
        return resolveBiomeAtY(worldY, col, isOcean(col), resolveLandRegionBiome(bt, bm), bt);
    }

    public int requiredCoverBlocks(int worldX, int worldZ, ColumnContext col) {
        if (isRiverOrLake(col.waterKind)) {
            return RIVER_LAKE_COVER;
        }
        if (isOcean(col)) {
            return OCEAN_COVER;
        }
        int cover = LAND_COVER;
        float entrance = surfaceEntranceOpenness(worldX, worldZ, col);
        if (entrance > 0.12f) {
            double openT = SeededHash.smoothstep(0.12, 0.56, entrance);
            cover = Math.min(cover, (int) Math.round(LAND_COVER * (1.0 - openT)));
        }
        // Steep dry rocky cliffs naturally allow hillside tunnels to break out into valley walls.
        if (!col.nearSurfaceWater && col.surfaceHeight >= seaLevel + 16.0f && col.surfaceSlope >= 0.88f) {
            double cliffT = SeededHash.smoothstep(0.88, 1.25, col.surfaceSlope);
            cover = Math.min(cover, (int) Math.round(LAND_COVER * (1.0 - cliffT)));
        }
        return cover;
    }

    public float surfaceEntranceOpenness(double worldX, double worldZ, ColumnContext col) {
        if (isRiverOrLake(col.waterKind) || isOcean(col) || col.nearSurfaceWater || col.surfaceHeight < seaLevel + 10.0f) {
            return 0.0f;
        }
        double coastFade = SeededHash.smoothstep(seaLevel + 10.0, seaLevel + 20.0, col.surfaceHeight);
        double px = worldX / ENTRANCE_CELL_SIZE;
        double pz = worldZ / ENTRANCE_CELL_SIZE;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);
        double warp = SimplexNoise.sample2D(worldX * 0.025, worldZ * 0.025, seedEntranceWarp) * 0.020;
        double best = 0.0;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long h = SeededHash.hash2D(cx, cz, seedEntranceCell);
                if (SeededHash.toUnitDouble(SeededHash.mix64(h ^ ACTIVE_SALT)) >= ENTRANCE_SPAWN_CHANCE) {
                    continue;
                }
                double ox = cx + 0.24 + 0.52 * SeededHash.toUnitDouble(h);
                double oz = cz + 0.24 + 0.52 * SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedEntranceCell ^ OFFSET_Z_SALT));
                double ddx = px - ox;
                double ddz = pz - oz;
                // Distinct 6.5-8.5m radius mouth funnel easily spotted while exploring.
                double radiusNorm = 0.050 + 0.018 * SeededHash.toUnitDouble(SeededHash.mix64(h ^ SIZE_SALT));
                double dist = Math.sqrt(ddx * ddx + ddz * ddz) + warp;
                double openness = 1.0 - SeededHash.smoothstep(radiusNorm * 0.30, radiusNorm, dist);
                if (openness > best) {
                    best = openness;
                }
            }
        }
        return (float) (best * coastFade);
    }

    private double computeBiasedCaveTemp(double wx, double wz, ColumnContext col) {
        double raw = SimplexNoise.sample2D(wx / 480.0, wz / 480.0, seedBiomeTemp) * 0.5 + 0.5;
        double bias = (col.basaltWeight - 0.25) * 0.14
                + col.geothermalHeat * 0.12
                - col.karstWeight * 0.12
                + (col.surfaceTemp - 0.5) * 0.10;
        return Math.clamp(raw + bias, 0.0, 1.0);
    }

    private double computeBiasedCaveMoist(double wx, double wz, ColumnContext col) {
        double raw = SimplexNoise.sample2D(wx / 440.0, wz / 440.0, seedBiomeMoist) * 0.5 + 0.5;
        double bias = col.karstWeight * 0.12
                - col.sedimentaryWeight * 0.14
                + (col.surfaceMoist - 0.5) * 0.12;
        return Math.clamp(raw + bias, 0.0, 1.0);
    }

    private static CaveType resolveLandRegionBiome(double bt, double bm) {
        if (bt > 0.58) {
            if (bm > 0.53) {
                return CaveType.LUSH_CENOTE;
            }
            return bm < 0.42 ? CaveType.VOLCANIC_PYRODUCT : CaveType.SANDSTONE_CANYON;
        }
        if (bt < 0.42) {
            if (bm > 0.52) {
                return CaveType.KARST_RIVER;
            }
            return bm < 0.42 ? CaveType.HYPOGENE_MAZE : CaveType.GRAND_CATHEDRAL;
        }
        if (bm > 0.58) {
            return CaveType.GRAND_CATHEDRAL;
        }
        return bm < 0.36 ? CaveType.SANDSTONE_CANYON : CaveType.TECTONIC_FISSURE;
    }

    private CaveType resolveBiomeAtY(
            int wy,
            ColumnContext col,
            boolean isOceanCol,
            CaveType baseLandBiome,
            double bt
    ) {
        if (isOceanCol) {
            return wy >= -42 ? CaveType.FLOODED_GROTTO : CaveType.VOLCANIC_PYRODUCT;
        }
        boolean glacialSurface = col.surfaceTemp < 0.18f && col.surfaceHeight >= seaLevel + 115.0f;
        if (glacialSurface && wy >= col.surfaceHeight - 62.0f && wy >= 65) {
            return CaveType.GLACIAL_CONDUIT;
        }
        double mantleTop = globalLavaY + 18.0 + (bt - 0.5) * 24.0;
        if (wy <= mantleTop) {
            return CaveType.VOLCANIC_PYRODUCT;
        }
        if (col.continentalness > 0.25f && col.surfaceHeight > seaLevel + 95.0f && wy >= seaLevel + 16) {
            return CaveType.GRAND_CATHEDRAL;
        }
        if (baseLandBiome == CaveType.KARST_RIVER && (wy < -24 || wy > 64)) {
            return CaveType.GRAND_CATHEDRAL;
        }
        return baseLandBiome;
    }

    @SuppressWarnings("java:S107")
    private void precomputeColumnHorizons(
            int wx,
            int wz,
            ColumnContext col,
            float aquiferY,
            CaveType baseLandBiome,
            double bt,
            double bm,
            ColumnHorizons out
    ) {
        for (int i = 0; i < 4; i++) {
            double fy = horizonBaseY[i]
                    + horizonAmpY[i] * SimplexNoise.sample2D(wx / 240.0, wz / 240.0, seedHFloor[i]);
            if (i == 0 && baseLandBiome == CaveType.KARST_RIVER) {
                fy = aquiferY + 2.5;
            }
            if (i == 3) {
                fy = Math.min(fy, globalLavaY - 4.0);
            }
            out.hFloorY[i] = (float) fy;

            double warpX = wx + 34.0 * SimplexNoise.sample2D(wx / 145.0, wz / 145.0, seedHWarp[i]);
            double warpZ = wz + 34.0 * SimplexNoise.sample2D(wx / 145.0 + 3.7, wz / 145.0 - 2.1, seedHWarp[i]);
            double path = SimplexNoise.sample2D(warpX / 135.0, warpZ / 135.0, seedHPath[i]);

            // Pinch-and-swell passage width/height modulation prevents uniform "metro tube" geometry.
            double swell = SimplexNoise.sample2D(wx / 40.0, wz / 40.0, seedHSwell[i]) * 0.5 + 0.5;
            double swellWidthMult = 0.72 + 0.58 * swell;
            double swellHeightMult = 0.78 + 0.48 * swell;

            double rm = SimplexNoise.sample2D(wx / 185.0, wz / 185.0, seedHRoom[i]) * 0.5 + 0.5;
            double hallBoost = (baseLandBiome == CaveType.GRAND_CATHEDRAL || baseLandBiome == CaveType.LUSH_CENOTE)
                    ? 0.08 : 0.0;
            double hall = SeededHash.smoothstep(0.60 - hallBoost, 0.88 - hallBoost, rm);
            out.hHall[i] = (float) hall;

            double halfW = horizonTunnelW[i] * swellWidthMult + horizonHallAddW[i] * hall;
            if (baseLandBiome == CaveType.SANDSTONE_CANYON && i <= 1) {
                halfW *= 0.68;
            }
            out.hU[i] = (float) (Math.abs(path) / halfW);

            double archH = horizonTunnelH[i] * swellHeightMult + horizonHallAddH[i] * hall;
            if ((baseLandBiome == CaveType.SANDSTONE_CANYON || baseLandBiome == CaveType.TECTONIC_FISSURE) && i <= 1) {
                archH *= 1.65;
            }
            out.hCeilH[i] = (float) archH;

            if (hall > 0.05) {
                double pil = Math.abs(SimplexNoise.sample2D(wx / 30.0, wz / 30.0, seedHPillar[i]));
                out.hPillarCut[i] = (float) (Math.max(0.0, 0.12 - pil) * 4.5 * hall);
            } else {
                out.hPillarCut[i] = 0.0f;
            }

            if (i == 0) {
                out.karstU = (float) (Math.abs(path) / (0.068 * swellWidthMult));
            }
        }

        if (baseLandBiome == CaveType.GRAND_CATHEDRAL && out.hHall[2] > 0.1f) {
            double moundN = SimplexNoise.sample2D(wx / 46.0, wz / 46.0, seedHPillar[1]) * 0.5 + 0.5;
            out.breakdownLift = (float) (out.hHall[2] * moundN * 5.0);
        } else {
            out.breakdownLift = 0.0f;
        }

        if (baseLandBiome == CaveType.HYPOGENE_MAZE) {
            double mw1 = SimplexNoise.sample2D(wx / 90.0, wz / 90.0, seedMazeWarp) * 0.16;
            double mw2 = SimplexNoise.sample2D(wx / 90.0 + 7.1, wz / 90.0 - 4.3, seedMazeWarp) * 0.16;
            double u = (0.866 * wx + 0.500 * wz) / 42.0 + mw1;
            double v = (-0.500 * wx + 0.866 * wz) / 42.0 + mw2;
            double du = Math.abs(Math.sin(u * Math.PI)) / 0.17;
            double dv = Math.abs(Math.sin(v * Math.PI)) / 0.17;
            out.mazeU = (float) Math.min(du, dv);
            double mGate = SimplexNoise.sample2D(wx / 160.0, wz / 160.0, seedHRoom[3]) * 0.5 + 0.5;
            out.mazeGate = (float) SeededHash.smoothstep(0.32, 0.62, mGate);
        } else {
            out.mazeU = 9.0f;
            out.mazeGate = 0.0f;
        }

        out.karstBarrier = (bt >= 0.42 && bt <= 0.46 && bm >= 0.50)
                ? (float) (1.0 - SeededHash.smoothstep(0.42, 0.46, bt))
                : 0.0f;

        for (int r = 0; r < 4; r++) {
            double rx = wx + 28.0 * SimplexNoise.sample2D(wx / 170.0, wz / 170.0, seedRWarp[r]);
            double rz = wz + 28.0 * SimplexNoise.sample2D(wx / 170.0 + 5.1, wz / 170.0, seedRWarp[r]);
            double rp = SimplexNoise.sample2D(rx / 185.0, rz / 185.0, seedRPath[r]);
            double slopeT = SimplexNoise.sample2D(wx / 260.0, wz / 260.0, seedRSlope[r]) * 0.5 + 0.5;
            out.rFloorY[r] = (float) SeededHash.lerp(rampBotY[r], rampTopY[r], slopeT);
            out.rU[r] = (float) (Math.abs(rp) / 0.088);
        }

        // Shallow Hillside & Mountain Horizon (H_hill) breaks naturally onto steep valley walls & cliffs.
        if (col.surfaceHeight >= seaLevel + 20.0f && !col.nearSurfaceWater) {
            out.hillActive = true;
            double mtnFloor = seaLevel + 14.0 + Math.max(0.0, col.surfaceHeight - (seaLevel + 20.0)) * 0.34
                    + 12.0 * SimplexNoise.sample2D(wx / 240.0, wz / 240.0, seedHFloor[0]);
            double maxFloor = Math.max(seaLevel + 10.0, col.surfaceHeight - 20.0);
            out.hillFloorY = (float) Math.clamp(mtnFloor, seaLevel + 8.0, maxFloor);

            double mx = wx + 32.0 * SimplexNoise.sample2D(wx / 135.0, wz / 135.0, seedHWarp[1]);
            double mz = wz + 32.0 * SimplexNoise.sample2D(wx / 135.0 + 2.3, wz / 135.0, seedHWarp[1]);
            double mp = SimplexNoise.sample2D(mx / 128.0, mz / 128.0, seedHPath[2]);
            double rm = SimplexNoise.sample2D(wx / 175.0, wz / 175.0, seedHRoom[1]) * 0.5 + 0.5;
            double mtnScale = col.surfaceHeight > seaLevel + 95.0 ? 0.52 : 0.72;
            double hall = SeededHash.smoothstep(mtnScale, mtnScale + 0.28, rm);
            double swell = 0.75 + 0.50 * (SimplexNoise.sample2D(wx / 38.0, wz / 38.0, seedHSwell[1]) * 0.5 + 0.5);
            out.hillU = (float) (Math.abs(mp) / (0.145 * swell + 0.24 * hall));
            out.hillCeilH = (float) (10.0 * swell + 22.0 * hall);
            if (hall > 0.05) {
                double pil = Math.abs(SimplexNoise.sample2D(wx / 32.0, wz / 32.0, seedHPillar[2]));
                out.hillPillarCut = (float) (Math.max(0.0, 0.125 - pil) * 4.5 * hall);
            } else {
                out.hillPillarCut = 0.0f;
            }
        } else {
            out.hillActive = false;
        }
    }

    @SuppressWarnings("java:S107")
    private float evaluateColumnY(
            int wx,
            int wy,
            int wz,
            ColumnContext col,
            boolean isOceanCol,
            float aquiferY,
            CaveType type,
            ColumnHorizons h,
            EntranceCandidates entBuf
    ) {
        double combined = SOLID_SENTINEL;
        double nearestFloorDist = 99.0;

        // 1. 4 Flat-floored arched horizons (H0..H3).
        for (int i = 0; i < 4; i++) {
            double floorY = h.hFloorY[i] + ((i == 2 && type == CaveType.GRAND_CATHEDRAL) ? h.breakdownLift : 0.0);
            double dy = wy - floorY;
            if (dy < -4.0 || dy > h.hCeilH[i] + 4.0 || h.hU[i] > 1.35f) {
                continue;
            }
            if (Math.abs(dy) < Math.abs(nearestFloorDist)) {
                nearestFloorDist = dy;
            }
            double uHoriz = h.hU[i];
            if (type == CaveType.VOLCANIC_PYRODUCT && dy > 0.5 && dy < 5.5) {
                double bench = 0.18 * Math.exp(-((dy - 2.6) / 1.4) * ((dy - 2.6) / 1.4));
                uHoriz += bench * Math.min(1.0, dy / 1.5);
            }
            double d = evalFlatArchSdf(uHoriz, dy, h.hCeilH[i]) - h.hPillarCut[i];
            if (i == 0 && !isOceanCol && h.hHall[0] > 0.10f) {
                double roofGuard = SeededHash.smoothstep(col.surfaceHeight - 10.0, col.surfaceHeight - 20.0, wy);
                double mixed = SeededHash.lerp(1.0, roofGuard, h.hHall[0]);
                d -= (1.0 - mixed) * ENV_PENALTY;
            }
            combined = Math.max(combined, d);
        }

        // 2. Karst keyhole entrenched river slot around aquiferY.
        if (type == CaveType.KARST_RIVER && h.karstU < 1.35f && wy >= -30 && wy <= 56) {
            double kDy = wy - (aquiferY - 5.0);
            if (kDy >= -3.5 && kDy <= 12.0) {
                double trench = evalFlatArchSdf(h.karstU, kDy, 10.0);
                combined = smoothMaxD(combined, trench, SMOOTH_UNION_K);
            }
        }

        // 3. Hypogene rectilinear joint-controlled maze along Horizons 1 & 2.
        if (type == CaveType.HYPOGENE_MAZE && h.mazeGate > 0.05f && h.mazeU < 1.35f) {
            for (int hi = 1; hi <= 2; hi++) {
                double mDy = wy - h.hFloorY[hi];
                if (mDy >= -3.5 && mDy <= 14.0) {
                    if (Math.abs(mDy) < Math.abs(nearestFloorDist)) {
                        nearestFloorDist = mDy;
                    }
                    double mazeSdf = evalFlatArchSdf(h.mazeU, mDy, 11.0) - (1.0 - h.mazeGate) * ENV_PENALTY;
                    combined = smoothMaxD(combined, mazeSdf, SMOOTH_UNION_K);
                }
            }
        }

        // 4. 4 Inter-horizon winding ramps (linking H_hill<->H0<->H1<->H2<->H3).
        for (int r = 0; r < 4; r++) {
            if (h.rU[r] > 1.35f) {
                continue;
            }
            double rDy = wy - h.rFloorY[r];
            if (rDy >= -3.5 && rDy <= 12.5) {
                double ramp = evalFlatArchSdf(h.rU[r], rDy, 10.0);
                combined = smoothMaxD(combined, ramp, SMOOTH_UNION_K);
            }
        }

        // 5. Shallow Hillside & Mountain Horizon (breaks horizontally out of steep valley cliffs!).
        if (h.hillActive && h.hillU < 1.35f && wy >= seaLevel + 6) {
            double hDy = wy - h.hillFloorY;
            if (hDy >= -3.5 && hDy <= h.hillCeilH + 4.0) {
                if (Math.abs(hDy) < Math.abs(nearestFloorDist)) {
                    nearestFloorDist = hDy;
                }
                double hSdf = evalFlatArchSdf(h.hillU, hDy, h.hillCeilH) - h.hillPillarCut;
                combined = smoothMaxD(combined, hSdf, SMOOTH_UNION_K);
            }
        }

        // 6. 2-octave 3D rock fracture roughness inside wall/ceiling band (damped near floor to stay walkable).
        if (combined > -0.32 && combined < 0.32) {
            double rCoarse = SimplexNoise.sample3D(wx / 15.0, wy / 10.0, wz / 15.0, seedRoughCoarse);
            double rFine = SimplexNoise.sample3D(wx / 7.5, wy / 6.0, wz / 7.5, seedRoughFine);
            double wallWeight = 0.28 + 0.72 * SeededHash.smoothstep(-0.5, 2.5, nearestFloorDist);
            combined += (rCoarse * 0.14 + rFine * 0.05) * wallWeight;
        }

        // 7. Ocean basalt cap & karst water barrier seals.
        if (isOceanCol) {
            double grottoCap = SeededHash.smoothstep(-38.0, -28.0, wy);
            double mantleCap = SeededHash.smoothstep(-48.0, -58.0, wy);
            combined -= (1.0 - Math.max(grottoCap, mantleCap)) * ENV_PENALTY;
        } else if (h.karstBarrier > 0.0f && wy <= aquiferY + 2.0f) {
            combined -= h.karstBarrier * 0.45;
        }

        // 8. Surface entrance shafts extending above surfaceHeight so coarse 4x8x4 interpolation never caps mouths.
        if (entBuf.count > 0) {
            float connectFloor = h.hillActive ? h.hillFloorY : h.hFloorY[0];
            float targetY = Math.max(connectFloor + 1.0f, col.surfaceHeight - (float) ENTRANCE_MAX_DROP);
            float shaft = evaluateTypedEntrance(wx, wy, wz, col.surfaceHeight, targetY, type, entBuf);
            if (shaft > SOLID_SENTINEL + 0.01f) {
                combined = smoothMaxD(combined, shaft, SMOOTH_UNION_K);
            }
        }

        return (float) Math.clamp(combined, -DENSITY_LIMIT, DENSITY_LIMIT);
    }

    private static double evalFlatArchSdf(double uHoriz, double dy, double ceilH) {
        double vNorm = Math.max(0.0, dy) / Math.max(4.0, ceilH);
        double arch = (1.0 - Math.sqrt(uHoriz * uHoriz + vNorm * vNorm)) * 0.65;
        double below = Math.max(0.0, -dy - 0.5) * 0.38;
        return Math.clamp(arch - below, -DENSITY_LIMIT, DENSITY_LIMIT);
    }

    private byte resolveFillKind(int worldY, CaveType type, float aquiferY) {
        if (worldY <= globalLavaY) {
            return CaveSample.FILL_LAVA;
        }
        if (type == CaveType.FLOODED_GROTTO && worldY < seaLevel) {
            return CaveSample.FILL_WATER;
        }
        if (type == CaveType.KARST_RIVER && undergroundRiversEnabled && worldY <= aquiferY && worldY >= -28) {
            return CaveSample.FILL_WATER;
        }
        return CaveSample.FILL_AIR;
    }

    private void collectNearbyEntrances(int wx, int wz, EntranceCandidates out) {
        out.count = 0;
        int ix = SeededHash.fastFloor(wx / ENTRANCE_CELL_SIZE);
        int iz = SeededHash.fastFloor(wz / ENTRANCE_CELL_SIZE);

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long h = SeededHash.hash2D(cx, cz, seedEntranceCell);
                if (SeededHash.toUnitDouble(SeededHash.mix64(h ^ ACTIVE_SALT)) >= ENTRANCE_SPAWN_CHANCE) {
                    continue;
                }
                double mouthX = (cx + 0.24 + 0.52 * SeededHash.toUnitDouble(h)) * ENTRANCE_CELL_SIZE;
                double mouthZ = (cz + 0.24 + 0.52 * SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedEntranceCell ^ OFFSET_Z_SALT))) * ENTRANCE_CELL_SIZE;
                if (Math.abs(wx - mouthX) > 72.0 || Math.abs(wz - mouthZ) > 72.0) {
                    continue;
                }
                if (out.count >= MAX_CACHED_ENTRANCES) {
                    return;
                }
                int slot = out.count;
                double angle = SeededHash.toUnitDouble(SeededHash.mix64(h ^ ANGLE_SALT)) * (Math.PI * 2.0);
                out.mouthX[slot] = mouthX;
                out.mouthZ[slot] = mouthZ;
                out.cosA[slot] = Math.cos(angle);
                out.sinA[slot] = Math.sin(angle);
                out.driftSpeed[slot] = 0.42 + 0.14 * SeededHash.toUnitDouble(SeededHash.mix64(h ^ SIZE_SALT));
                out.count = slot + 1;
            }
        }
    }

    @SuppressWarnings("java:S107")
    private static float evaluateTypedEntrance(
            int wx,
            int wy,
            int wz,
            float surfaceHeight,
            float targetY,
            CaveType type,
            EntranceCandidates entBuf
    ) {
        // Extend upward past surfaceHeight + STEP_Y + 4 so coarse 4x8x4 interpolation never caps mouths.
        if (wy > surfaceHeight + STEP_Y + 4.0f || wy < targetY - 4.0f) {
            return SOLID_SENTINEL;
        }
        double drop = Math.max(0.0, surfaceHeight - wy);
        if (drop > ENTRANCE_MAX_DROP) {
            return SOLID_SENTINEL;
        }

        boolean verticalPit = type == CaveType.LUSH_CENOTE || type == CaveType.GLACIAL_CONDUIT;
        double driftScale = verticalPit ? 0.25 : 1.0;
        double driftDist = Math.max(0.0, drop - 6.0) * driftScale;
        double wobbleAmp = (verticalPit ? 0.6 : 1.6) * SeededHash.smoothstep(6.0, 24.0, drop);
        double wobbleSin = Math.sin(drop * 0.08) * wobbleAmp;
        double wobbleCos = Math.cos(drop * 0.08) * wobbleAmp;
        double mouthFlare = (1.0 - SeededHash.smoothstep(0.0, 14.0, drop)) * (verticalPit ? 2.5 : 2.0);
        double radius = (type == CaveType.GLACIAL_CONDUIT ? 5.5 : 6.2) + mouthFlare;

        float best = SOLID_SENTINEL;
        for (int i = 0; i < entBuf.count; i++) {
            double drift = Math.min(52.0, driftDist * entBuf.driftSpeed[i]);
            double curX = entBuf.mouthX[i] + entBuf.cosA[i] * drift + wobbleSin;
            double curZ = entBuf.mouthZ[i] + entBuf.sinA[i] * drift + wobbleCos;
            double ox = wx - curX;
            double oz = wz - curZ;
            double dist = Math.sqrt(ox * ox + oz * oz);
            float sdf = (float) Math.clamp((radius - dist) / 7.5, -DENSITY_LIMIT, DENSITY_LIMIT);
            if (sdf > best) {
                best = sdf;
            }
        }
        return best;
    }

    private float computeKarstAquiferY(double worldX, double worldZ) {
        return (float) (25.0 + SimplexNoise.sample2D(worldX / 520.0, worldZ / 520.0, seedAquifer) * 4.5);
    }

    private boolean isOcean(ColumnContext col) {
        return col.waterKind == HydroTileData.WATER_OCEAN || col.surfaceHeight < seaLevel - 0.5f;
    }

    private static boolean isRiverOrLake(byte waterKind) {
        return waterKind == HydroTileData.WATER_RIVER
                || waterKind == HydroTileData.WATER_WATERFALL
                || waterKind == HydroTileData.WATER_LAKE;
    }

    private static float interpolateAquifer(
            ChunkCaveGrid grid,
            int ix0,
            int ix1,
            int iz0,
            int iz1,
            float tx,
            float tz
    ) {
        float a00 = grid.aquiferY[iz0 * GRID_XZ + ix0];
        float a10 = grid.aquiferY[iz0 * GRID_XZ + ix1];
        float a01 = grid.aquiferY[iz1 * GRID_XZ + ix0];
        float a11 = grid.aquiferY[iz1 * GRID_XZ + ix1];
        return SeededHash.lerp(SeededHash.lerp(a00, a10, tx), SeededHash.lerp(a01, a11, tx), tz);
    }

    @SuppressWarnings("java:S107")
    private static CaveType selectDominantCornerType(
            ChunkCaveGrid grid,
            int i000,
            int i100,
            int i010,
            int i110,
            int i001,
            int i101,
            int i011,
            int i111
    ) {
        float bestD = Float.NEGATIVE_INFINITY;
        byte bestOrd = 0;

        if (grid.typeOrdinal[i000] != 0 && grid.density[i000] > bestD) {
            bestD = grid.density[i000];
            bestOrd = grid.typeOrdinal[i000];
        }
        if (grid.typeOrdinal[i100] != 0 && grid.density[i100] > bestD) {
            bestD = grid.density[i100];
            bestOrd = grid.typeOrdinal[i100];
        }
        if (grid.typeOrdinal[i010] != 0 && grid.density[i010] > bestD) {
            bestD = grid.density[i010];
            bestOrd = grid.typeOrdinal[i010];
        }
        if (grid.typeOrdinal[i110] != 0 && grid.density[i110] > bestD) {
            bestD = grid.density[i110];
            bestOrd = grid.typeOrdinal[i110];
        }
        if (grid.typeOrdinal[i001] != 0 && grid.density[i001] > bestD) {
            bestD = grid.density[i001];
            bestOrd = grid.typeOrdinal[i001];
        }
        if (grid.typeOrdinal[i101] != 0 && grid.density[i101] > bestD) {
            bestD = grid.density[i101];
            bestOrd = grid.typeOrdinal[i101];
        }
        if (grid.typeOrdinal[i011] != 0 && grid.density[i011] > bestD) {
            bestD = grid.density[i011];
            bestOrd = grid.typeOrdinal[i011];
        }
        if (grid.typeOrdinal[i111] != 0 && grid.density[i111] > bestD) {
            bestOrd = grid.typeOrdinal[i111];
        }
        return CaveType.byOrdinal(bestOrd);
    }

    private static double smoothMaxD(double a, double b, double k) {
        double h = Math.clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
        return a + (b - a) * h + k * h * (1.0 - h);
    }
}