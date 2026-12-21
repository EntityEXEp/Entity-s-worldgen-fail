package com.entityexep.entitys_worldgen.core.cave;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;
import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;

import java.util.Arrays;

/**
 * Speleogenesis v2.1: stateless, thread-safe 3D geological cave generator supporting 5 systems:
 * - KARST_RIVER: phreatic upper oval + entrenched vadose canyon ("keyhole" cross-section)
 *   carrying underground rivers along limestone bedding planes
 * - MOUNTAIN_CATHEDRAL: towering 30-65 block halls under high peaks with bedding ledges,
 *   breakdown floor mounds, and thick flared natural rock pillars
 * - TECTONIC_GALLERY: multi-level strata galleries linked by strike-aligned anisotropic fault fissures
 * - FLOODED_GROTTO: flank-margin flattened submarine mixing chambers and ocean tubes
 * - VOLCANIC_MAGMA: flat-floored arched pyroducts (lava tubes), deep mantle magma chambers
 *   (global lava at y <= -54), and isolated flat-surface cellular magma bowls under land
 *
 * Optimizations:
 * - Entrance cell 3x3 lookups are hoisted once per coarse 5x5 column (zero per-Y cell hashing)
 * - Callers hoist requiredCoverBlocks() once per (x, z) column via the 7-arg sampleBlock overload
 */
public final class GeologicalCaveSampler {

    public static final int STEP_XZ = 4;
    public static final int STEP_Y = 8;
    public static final int GRID_XZ = 5;

    public static final int BEDROCK_PROTECT_MARGIN = 5;
    public static final int RIVER_LAKE_COVER = 12;
    public static final int LAND_COVER = 8;
    public static final int OCEAN_COVER = 6;
    public static final int GLOBAL_LAVA_Y = -54;

    private static final float SOLID_SENTINEL = -0.55f;
    private static final float DENSITY_LIMIT = 0.55f;
    private static final float ENV_PENALTY = 0.65f;
    private static final float TECTONIC_ENV_PENALTY = 0.55f;
    private static final float SMOOTH_UNION_K = 0.12f;

    public static final double MAGMA_CELL_SIZE = 220.0;
    private static final double MAGMA_SPAWN_CHANCE = 0.35;
    private static final int MAGMA_POCKET_MIN_Y = -42;
    private static final int MAGMA_POCKET_SPAN_Y = 58; // [-42, 15]

    public static final double ENTRANCE_CELL_SIZE = 260.0;
    private static final double ENTRANCE_SPAWN_CHANCE = 0.24;
    private static final double ENTRANCE_MAX_DROP = 150.0;
    private static final int MAX_CACHED_ENTRANCES = 4;

    private static final long OFFSET_Z_SALT = 0x7A4B2E19C3D5F681L;
    private static final long ACTIVE_SALT = 0x9E3779B97F4A7C15L;
    private static final long LEVEL_SALT = 0x517CC1B727220A95L;
    private static final long SIZE_SALT = 0x2545F4914F6CDD1DL;
    private static final long ANGLE_SALT = 0xD1B54A32D192ED03L;

    private final HeightRange range;
    private final int minY;
    private final int maxY;
    private final float seaLevel;
    private final boolean cavesEnabled;
    private final boolean undergroundRiversEnabled;

    private final long seedKarstA;
    private final long seedKarstB;
    private final long seedAquifer;
    private final long seedCathA;
    private final long seedCathB;
    private final long seedCathPillar;
    private final long seedTectA;
    private final long seedTectB;
    private final long seedTectFissure;
    private final long seedGrottoA;
    private final long seedGrottoB;
    private final long seedVolcA;
    private final long seedVolcB;
    private final long seedPyroFloor;
    private final long seedMagmaCell;
    private final long seedEntranceCell;
    private final long seedEntranceWarp;

    public GeologicalCaveSampler(long worldSeed, WorldPresetConfig config) {
        this.range = config.heightRange();
        this.minY = range.minY();
        this.maxY = range.maxBlockY();
        this.seaLevel = (float) range.seaLevel();
        this.cavesEnabled = config.modules().cavesEnabled();
        this.undergroundRiversEnabled = config.modules().undergroundRiversEnabled();

        this.seedKarstA = SeededHash.deriveSeed(worldSeed, 9001L);
        this.seedKarstB = SeededHash.deriveSeed(worldSeed, 9002L);
        this.seedAquifer = SeededHash.deriveSeed(worldSeed, 9003L);
        this.seedCathA = SeededHash.deriveSeed(worldSeed, 9004L);
        this.seedCathB = SeededHash.deriveSeed(worldSeed, 9005L);
        this.seedCathPillar = SeededHash.deriveSeed(worldSeed, 9006L);
        this.seedTectA = SeededHash.deriveSeed(worldSeed, 9007L);
        this.seedTectB = SeededHash.deriveSeed(worldSeed, 9008L);
        this.seedTectFissure = SeededHash.deriveSeed(worldSeed, 9009L);
        this.seedGrottoA = SeededHash.deriveSeed(worldSeed, 9010L);
        this.seedGrottoB = SeededHash.deriveSeed(worldSeed, 9011L);
        this.seedVolcA = SeededHash.deriveSeed(worldSeed, 9012L);
        this.seedVolcB = SeededHash.deriveSeed(worldSeed, 9013L);
        this.seedPyroFloor = SeededHash.deriveSeed(worldSeed, 9014L);
        this.seedMagmaCell = SeededHash.deriveSeed(worldSeed, 9015L);
        this.seedEntranceCell = SeededHash.deriveSeed(worldSeed, 9016L);
        this.seedEntranceWarp = SeededHash.deriveSeed(worldSeed, 9017L);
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

    /**
     * Per-column surface and tectonic inputs. Supports continuous rock-province weights [0..1]
     * so tectonic plate transitions pinch off caves smoothly instead of slicing vertical walls.
     */
    public static final class ColumnContext {
        public float surfaceHeight;
        public float continentalness;
        public float plateConvergence;
        public float plateTransform;
        public float geothermalHeat;
        public float karstWeight;
        public float graniteWeight;
        public float sedimentaryWeight;
        public float basaltWeight;
        public byte waterKind = HydroTileData.WATER_DRY;
        public boolean nearSurfaceWater;

        public void reset() {
            this.surfaceHeight = 0.0f;
            this.continentalness = 0.0f;
            this.plateConvergence = 0.0f;
            this.plateTransform = 0.0f;
            this.geothermalHeat = 0.0f;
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

    /**
     * Reusable 5x5 coarse-column input grid matching chunk boundaries (offsets 0, 4, 8, 12, 16).
     */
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

    /**
     * Reusable ~10.5 KB coarse 3D cave grid (4x8x4 spacing) with Y as the innermost stride-1 axis.
     * Read-only once {@link #fillChunkGrid} completes.
     */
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

    private static final class MagmaPocketInfo {
        boolean active;
        boolean insideLavaBowl;
        float normR;
        float lavaRimSeal;
        int lavaLevelY;

        void reset() {
            this.active = false;
            this.insideLavaBowl = false;
            this.normR = 99.0f;
            this.lavaRimSeal = 0.0f;
            this.lavaLevelY = GLOBAL_LAVA_Y;
        }
    }

    private static final class EntranceCandidates {
        int count;
        final double[] mouthX = new double[MAX_CACHED_ENTRANCES];
        final double[] mouthZ = new double[MAX_CACHED_ENTRANCES];
        final double[] cosA = new double[MAX_CACHED_ENTRANCES];
        final double[] sinA = new double[MAX_CACHED_ENTRANCES];
        final double[] driftSpeed = new double[MAX_CACHED_ENTRANCES];
    }

    private static final class EvalResult {
        float density;
        CaveType type = CaveType.NONE;
    }

    /**
     * Populates the sparse 4x8x4 cave grid for one 16x16 chunk.
     */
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

        MagmaPocketInfo pocketBuf = new MagmaPocketInfo();
        EntranceCandidates entBuf = new EntranceCandidates();
        EvalResult evalBuf = new EvalResult();
        int minNodeWorldY = minY + BEDROCK_PROTECT_MARGIN + 1;

        for (int gz = 0; gz < GRID_XZ; gz++) {
            int wz = chunkMinZ + (gz << 2);
            for (int gx = 0; gx < GRID_XZ; gx++) {
                int wx = chunkMinX + (gx << 2);
                int colIdx = gz * GRID_XZ + gx;
                fillCoarseColumn(wx, wz, ctx.column(gx, gz), colIdx, minNodeWorldY, pocketBuf, entBuf, evalBuf, grid);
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
            MagmaPocketInfo pocketBuf,
            EntranceCandidates entBuf,
            EvalResult evalBuf,
            ChunkCaveGrid grid
    ) {
        float aquifer = computeKarstAquiferY(wx, wz);
        grid.aquiferY[colIdx] = aquifer;

        int topWorldY = Math.min(maxY, (int) Math.ceil(col.surfaceHeight) + STEP_Y);
        int maxGy = Math.clamp((topWorldY - minY + STEP_Y - 1) >> 3, 0, grid.maxNodesY - 1);
        grid.colMaxNodeY[colIdx] = maxGy;

        int base = colIdx * grid.maxNodesY;
        float karstAct = computeKarstActivity(col);
        float cathedralAct = computeCathedralActivity(col);
        float tectonicAct = computeTectonicActivity(col);
        float grottoAct = computeGrottoActivity(col);
        float volcanicAct = computeVolcanicActivity(col);

        boolean anyArchetype = karstAct > 0.01f
                || cathedralAct > 0.01f
                || tectonicAct > 0.01f
                || grottoAct > 0.01f
                || volcanicAct > 0.01f;
        if (!anyArchetype) {
            Arrays.fill(grid.density, base, base + grid.maxNodesY, SOLID_SENTINEL);
            Arrays.fill(grid.typeOrdinal, base, base + grid.maxNodesY, (byte) 0);
            return;
        }

        if (volcanicAct > 0.01f && col.surfaceHeight >= seaLevel + 6.0f) {
            evaluateMagmaPocket2D(wx, wz, pocketBuf);
        } else {
            pocketBuf.reset();
        }

        // Hoist entrance 3x3 cell scan once per coarse column instead of repeating per Y node.
        CaveType entType = CaveType.NONE;
        entBuf.count = 0;
        if (!isRiverOrLake(col.waterKind) && !isOcean(col) && !col.nearSurfaceWater && col.surfaceHeight >= seaLevel + 10.0f) {
            entType = chooseEntranceType(karstAct, cathedralAct, volcanicAct, tectonicAct);
            if (entType != CaveType.NONE) {
                collectNearbyEntrances(wx, wz, entBuf);
            }
        }

        float pyroY = volcanicAct > 0.01f ? computePyroductHorizonY(wx, wz) : 0.0f;
        float cathCenterY = cathedralAct > 0.01f ? computeCathedralCenterY(wx, wz, col.surfaceHeight) : 0.0f;
        float cathHalfH = cathedralAct > 0.01f ? computeCathedralHalfHeight(wx, wz) : 0.0f;
        float entTargetY = entBuf.count > 0
                ? computeEntranceTargetY(entType, col.surfaceHeight, aquifer, cathCenterY, pyroY)
                : 0.0f;

        for (int gy = 0; gy <= maxGy; gy++) {
            int wy = minY + (gy << 3);
            if (wy < minNodeWorldY - STEP_Y) {
                grid.density[base + gy] = SOLID_SENTINEL;
                grid.typeOrdinal[base + gy] = 0;
                continue;
            }
            evaluateNodeDensity(wx, wy, wz, col, aquifer, pyroY,
                    karstAct, cathedralAct, cathCenterY, cathHalfH, tectonicAct, grottoAct, volcanicAct,
                    entType, entTargetY, entBuf, pocketBuf, evalBuf);
            grid.density[base + gy] = evalBuf.density;
            grid.typeOrdinal[base + gy] = (byte) evalBuf.type.ordinal();
        }

        if (maxGy + 1 < grid.maxNodesY) {
            Arrays.fill(grid.density, base + maxGy + 1, base + grid.maxNodesY, SOLID_SENTINEL);
            Arrays.fill(grid.typeOrdinal, base + maxGy + 1, base + grid.maxNodesY, (byte) 0);
        }
    }

    /**
     * Convenience overload computing {@code requiredCover} automatically.
     * For tight vertical column loops, hoist {@link #requiredCoverBlocks} once per (x, z) column
     * and call the 7-arg overload instead.
     */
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

    /**
     * Hot-path trilinear block query taking precomputed column {@code requiredCover}.
     * Avoids repeating 3x3 entrance hashing and 2D Simplex noise across every Y level.
     */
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
        int iy1 = Math.min(grid.maxNodesY - 1, iy0 + 1);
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
        int i001 = (iy1 == iy0) ? i000 : i000 + 1;
        int i101 = (iy1 == iy0) ? i100 : i100 + 1;
        int i011 = (iy1 == iy0) ? i010 : i010 + 1;
        int i111 = (iy1 == iy0) ? i110 : i110 + 1;

        float d000 = grid.density[i000];
        float d100 = grid.density[i100];
        float d010 = grid.density[i010];
        float d110 = grid.density[i110];
        float d001 = grid.density[i001];
        float d101 = grid.density[i101];
        float d011 = grid.density[i011];
        float d111 = grid.density[i111];

        if (d000 <= 0.0f && d100 <= 0.0f && d010 <= 0.0f && d110 <= 0.0f
                && d001 <= 0.0f && d101 <= 0.0f && d011 <= 0.0f && d111 <= 0.0f) {
            out.setSolid();
            return;
        }

        float c00 = SeededHash.lerp(d000, d100, tx);
        float c10 = SeededHash.lerp(d010, d110, tx);
        float c01 = SeededHash.lerp(d001, d101, tx);
        float c11 = SeededHash.lerp(d011, d111, tx);
        float d = SeededHash.lerp(SeededHash.lerp(c00, c10, tz), SeededHash.lerp(c01, c11, tz), ty);
        if (d <= 0.0f) {
            out.setSolid();
            return;
        }

        CaveType type = selectDominantCornerType(grid, i000, i100, i010, i110, i001, i101, i011, i111);
        float aquifer = interpolateAquifer(grid, ix0, ix1, iz0, iz1, tx, tz);
        byte fill = resolveFillKind(grid.chunkMinX + localX, worldY, grid.chunkMinZ + localZ, type, col, aquifer);
        out.set(d, type, fill);
    }

    /**
     * Exact single-point query sharing the exact math of {@link #fillChunkGrid}.
     * Intended for unit tests, diagnostics, and offline 2D cross-section exporters.
     */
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

        float karstAct = computeKarstActivity(col);
        float cathedralAct = computeCathedralActivity(col);
        float tectonicAct = computeTectonicActivity(col);
        float grottoAct = computeGrottoActivity(col);
        float volcanicAct = computeVolcanicActivity(col);
        if (karstAct <= 0.01f && cathedralAct <= 0.01f && tectonicAct <= 0.01f
                && grottoAct <= 0.01f && volcanicAct <= 0.01f) {
            out.setSolid();
            return;
        }

        float aquifer = computeKarstAquiferY(worldX, worldZ);
        float pyroY = volcanicAct > 0.01f ? computePyroductHorizonY(worldX, worldZ) : 0.0f;
        MagmaPocketInfo pocketBuf = new MagmaPocketInfo();
        if (volcanicAct > 0.01f && col.surfaceHeight >= seaLevel + 6.0f) {
            evaluateMagmaPocket2D(worldX, worldZ, pocketBuf);
        }

        EntranceCandidates entBuf = new EntranceCandidates();
        CaveType entType = CaveType.NONE;
        if (!isRiverOrLake(col.waterKind) && !isOcean(col) && !col.nearSurfaceWater && col.surfaceHeight >= seaLevel + 10.0f) {
            entType = chooseEntranceType(karstAct, cathedralAct, volcanicAct, tectonicAct);
            if (entType != CaveType.NONE) {
                collectNearbyEntrances(worldX, worldZ, entBuf);
            }
        }

        float cathCenterY = cathedralAct > 0.01f ? computeCathedralCenterY(worldX, worldZ, col.surfaceHeight) : 0.0f;
        float cathHalfH = cathedralAct > 0.01f ? computeCathedralHalfHeight(worldX, worldZ) : 0.0f;
        float entTargetY = entBuf.count > 0
                ? computeEntranceTargetY(entType, col.surfaceHeight, aquifer, cathCenterY, pyroY)
                : 0.0f;

        EvalResult eval = new EvalResult();
        evaluateNodeDensity(worldX, worldY, worldZ, col, aquifer, pyroY,
                karstAct, cathedralAct, cathCenterY, cathHalfH, tectonicAct, grottoAct, volcanicAct,
                entType, entTargetY, entBuf, pocketBuf, eval);
        if (eval.density <= 0.0f) {
            out.setSolid();
            return;
        }
        byte fill = resolveFillKind(worldX, worldY, worldZ, eval.type, col, aquifer);
        out.set(eval.density, eval.type, fill);
    }

    /**
     * Exact required solid cover thickness above caves at (worldX, worldZ).
     * Never relaxes beneath rivers, waterfalls, lakes, riverbanks, beaches, or oceans.
     */
    public int requiredCoverBlocks(int worldX, int worldZ, ColumnContext col) {
        if (isRiverOrLake(col.waterKind)) {
            return RIVER_LAKE_COVER;
        }
        if (isOcean(col)) {
            return OCEAN_COVER;
        }
        float entrance = surfaceEntranceOpenness(worldX, worldZ, col);
        if (entrance <= 0.15f) {
            return LAND_COVER;
        }
        double openT = SeededHash.smoothstep(0.15, 0.72, entrance);
        return (int) Math.round(LAND_COVER * (1.0 - openT));
    }

    /**
     * Deterministic 2D surface mouth openness mask in [0, 1].
     * Strictly 0 beneath rivers, lakes, riverbanks, beaches, oceans, and low coastlines.
     */
    public float surfaceEntranceOpenness(double worldX, double worldZ, ColumnContext col) {
        if (isRiverOrLake(col.waterKind) || isOcean(col) || col.nearSurfaceWater || col.surfaceHeight < seaLevel + 10.0f) {
            return 0.0f;
        }
        double coastFade = SeededHash.smoothstep(seaLevel + 10.0, seaLevel + 22.0, col.surfaceHeight);
        double px = worldX / ENTRANCE_CELL_SIZE;
        double pz = worldZ / ENTRANCE_CELL_SIZE;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);
        double warp = SimplexNoise.sample2D(worldX * 0.025, worldZ * 0.025, seedEntranceWarp) * 0.018;
        double best = 0.0;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long h = SeededHash.hash2D(cx, cz, seedEntranceCell);
                if (SeededHash.toUnitDouble(SeededHash.mix64(h ^ ACTIVE_SALT)) >= ENTRANCE_SPAWN_CHANCE) {
                    continue;
                }
                double ox = cx + 0.22 + 0.56 * SeededHash.toUnitDouble(h);
                double oz = cz + 0.22 + 0.56 * SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedEntranceCell ^ OFFSET_Z_SALT));
                double ddx = px - ox;
                double ddz = pz - oz;
                double radiusNorm = 0.052 + 0.022 * SeededHash.toUnitDouble(SeededHash.mix64(h ^ SIZE_SALT));
                double dist = Math.sqrt(ddx * ddx + ddz * ddz) + warp;
                double openness = 1.0 - SeededHash.smoothstep(radiusNorm * 0.35, radiusNorm, dist);
                if (openness > best) {
                    best = openness;
                }
            }
        }
        return (float) (best * coastFade);
    }

    /**
     * Pure stateless lookup returning the flat integer lava surface Y for an active cellular magma bowl
     * containing (worldX, worldZ), or {@code Integer.MIN_VALUE} when outside any bowl.
     */
    public int magmaPocketLavaYAt(double worldX, double worldZ, float surfaceHeight) {
        if (surfaceHeight < seaLevel + 6.0f) {
            return Integer.MIN_VALUE;
        }
        MagmaPocketInfo info = new MagmaPocketInfo();
        evaluateMagmaPocket2D(worldX, worldZ, info);
        return (info.active && info.insideLavaBowl) ? info.lavaLevelY : Integer.MIN_VALUE;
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
                double mouthX = (cx + 0.22 + 0.56 * SeededHash.toUnitDouble(h)) * ENTRANCE_CELL_SIZE;
                double mouthZ = (cz + 0.22 + 0.56 * SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedEntranceCell ^ OFFSET_Z_SALT))) * ENTRANCE_CELL_SIZE;
                if (Math.abs(wx - mouthX) > 64.0 || Math.abs(wz - mouthZ) > 64.0) {
                    continue;
                }
                int slot = out.count;
                if (slot >= MAX_CACHED_ENTRANCES) {
                    return;
                }
                double angle = SeededHash.toUnitDouble(SeededHash.mix64(h ^ ANGLE_SALT)) * (Math.PI * 2.0);
                out.mouthX[slot] = mouthX;
                out.mouthZ[slot] = mouthZ;
                out.cosA[slot] = Math.cos(angle);
                out.sinA[slot] = Math.sin(angle);
                out.driftSpeed[slot] = 0.28 + 0.14 * SeededHash.toUnitDouble(SeededHash.mix64(h ^ SIZE_SALT));
                out.count = slot + 1;
            }
        }
    }

    @SuppressWarnings("java:S107")
    private void evaluateNodeDensity(
            int wx,
            int wy,
            int wz,
            ColumnContext col,
            float aquiferY,
            float pyroY,
            float karstAct,
            float cathedralAct,
            float cathCenterY,
            float cathHalfH,
            float tectonicAct,
            float grottoAct,
            float volcanicAct,
            CaveType entType,
            float entTargetY,
            EntranceCandidates entBuf,
            MagmaPocketInfo pocket,
            EvalResult out
    ) {
        float combined = SOLID_SENTINEL;
        float bestRaw = SOLID_SENTINEL;
        CaveType bestType = CaveType.NONE;

        if (karstAct > 0.01f && wy >= -44 && wy <= 80) {
            float d = evaluateKarstKeyhole(wx, wy, wz, aquiferY, karstAct);
            if (d > bestRaw) {
                bestRaw = d;
                bestType = d > 0.0f ? CaveType.KARST_RIVER : bestType;
            }
            combined = combineDensities(combined, d);
        }

        if (cathedralAct > 0.01f && wy >= (int) (seaLevel + 10.0f)) {
            float d = evaluateMountainCathedral(wx, wy, wz, cathCenterY, cathHalfH, cathedralAct);
            if (d > bestRaw) {
                bestRaw = d;
                bestType = d > 0.0f ? CaveType.MOUNTAIN_CATHEDRAL : bestType;
            }
            combined = combineDensities(combined, d);
        }

        if (tectonicAct > 0.01f) {
            float d = evaluateTectonicGallery(wx, wy, wz, col, aquiferY, karstAct, pocket, tectonicAct);
            if (d > bestRaw) {
                bestRaw = d;
                bestType = d > 0.0f ? CaveType.TECTONIC_GALLERY : bestType;
            }
            combined = combineDensities(combined, d);
        }

        if (grottoAct > 0.01f && wy >= -42 && wy < (int) seaLevel) {
            float d = evaluateFloodedGrotto(wx, wy, wz, grottoAct);
            if (d > bestRaw) {
                bestRaw = d;
                bestType = d > 0.0f ? CaveType.FLOODED_GROTTO : bestType;
            }
            combined = combineDensities(combined, d);
        }

        if (volcanicAct > 0.01f) {
            float d = evaluateVolcanicMagma(wx, wy, wz, col.surfaceHeight, pyroY, pocket, volcanicAct);
            if (d > bestRaw) {
                bestRaw = d;
                bestType = d > 0.0f ? CaveType.VOLCANIC_MAGMA : bestType;
            }
            combined = combineDensities(combined, d);
        }

        if (entBuf.count > 0) {
            float shaft = evaluateDiagonalEntranceShaft(wx, wy, wz, col.surfaceHeight, entTargetY, entBuf);
            if (shaft > SOLID_SENTINEL + 0.01f) {
                if (shaft > bestRaw && shaft > 0.0f) {
                    bestType = entType;
                }
                combined = combineDensities(combined, shaft);
            }
        }

        out.density = Math.clamp(combined, -DENSITY_LIMIT, DENSITY_LIMIT);
        out.type = out.density > 0.0f ? bestType : CaveType.NONE;
    }

    private static float evaluateDiagonalEntranceShaft(
            int wx,
            int wy,
            int wz,
            float surfaceHeight,
            float targetY,
            EntranceCandidates entBuf
    ) {
        if (wy > surfaceHeight + 2.0f || wy < targetY - 6.0f) {
            return SOLID_SENTINEL;
        }
        double drop = Math.max(0.0, surfaceHeight - wy);
        if (drop > ENTRANCE_MAX_DROP) {
            return SOLID_SENTINEL;
        }

        // Stay straight and wide through the upper 10 blocks so the mouth never clips the LAND_COVER=8 roof.
        double driftDist = Math.max(0.0, drop - 10.0);
        double wobbleAmp = 2.0 * SeededHash.smoothstep(10.0, 28.0, drop);
        double wobbleSin = Math.sin(drop * 0.07) * wobbleAmp;
        double wobbleCos = Math.cos(drop * 0.07) * wobbleAmp;
        double mouthFlare = (1.0 - SeededHash.smoothstep(0.0, 16.0, drop)) * 4.5;
        double footFlare = (1.0 - SeededHash.smoothstep(0.0, 12.0, Math.abs(wy - targetY))) * 3.5;
        double radius = 6.8 + mouthFlare + footFlare;

        float best = SOLID_SENTINEL;
        for (int i = 0; i < entBuf.count; i++) {
            double drift = Math.min(34.0, driftDist * entBuf.driftSpeed[i]);
            double curX = entBuf.mouthX[i] + entBuf.cosA[i] * drift + wobbleSin;
            double curZ = entBuf.mouthZ[i] + entBuf.sinA[i] * drift + wobbleCos;
            double ox = wx - curX;
            double oz = wz - curZ;
            double dist = Math.sqrt(ox * ox + oz * oz);
            float sdf = (float) Math.clamp((radius - dist) / 8.0, -DENSITY_LIMIT, DENSITY_LIMIT);
            if (sdf > best) {
                best = sdf;
            }
        }
        return best;
    }

    private float computeEntranceTargetY(
            CaveType targetType,
            float surfaceHeight,
            float aquiferY,
            float cathCenterY,
            float pyroY
    ) {
        float raw = switch (targetType) {
            case MOUNTAIN_CATHEDRAL -> cathCenterY;
            case KARST_RIVER -> aquiferY + 6.0f;
            case VOLCANIC_MAGMA -> Math.max(-24.0f, pyroY);
            default -> Math.max(minY + 24.0f, Math.min(28.0f, surfaceHeight - 54.0f));
        };
        float clampedFloor = Math.max(minY + 18.0f, surfaceHeight - (float) ENTRANCE_MAX_DROP + 8.0f);
        return Math.clamp(raw, clampedFloor, Math.max(clampedFloor, surfaceHeight - 18.0f));
    }

    private static CaveType chooseEntranceType(float karstAct, float cathedralAct, float volcanicAct, float tectonicAct) {
        if (cathedralAct > 0.15f && cathedralAct >= karstAct && cathedralAct >= volcanicAct) {
            return CaveType.MOUNTAIN_CATHEDRAL;
        }
        if (karstAct > 0.15f && karstAct >= volcanicAct) {
            return CaveType.KARST_RIVER;
        }
        if (volcanicAct > 0.15f && volcanicAct >= tectonicAct) {
            return CaveType.VOLCANIC_MAGMA;
        }
        if (tectonicAct > 0.15f) {
            return CaveType.TECTONIC_GALLERY;
        }
        return CaveType.NONE;
    }

    private float evaluateKarstKeyhole(int wx, int wy, int wz, float aquiferY, float activity) {
        double yEnv = SeededHash.smoothstep(-42.0, -30.0, wy) * SeededHash.smoothstep(78.0, 56.0, wy);
        if (yEnv <= 0.0) {
            return SOLID_SENTINEL;
        }
        double ka = SimplexNoise.sample3D(wx / 120.0, (wy - aquiferY) / 95.0, wz / 120.0, seedKarstA);
        double kb = SimplexNoise.sample3D(wx / 98.0, (wy - aquiferY) / 88.0, wz / 98.0, seedKarstB);
        double corridorEnv = SeededHash.smoothstep(-0.32, 0.08, kb) * yEnv * activity;
        if (corridorEnv <= 0.0) {
            return SOLID_SENTINEL;
        }

        double phY = (wy - (aquiferY + 9.0)) / 10.5;
        double phreaticOval = (0.31 - Math.sqrt(ka * ka + (phY * 0.42) * (phY * 0.42))) * 1.4;

        double vaY = (wy - (aquiferY + 2.0)) / 9.5;
        double vadoseTrench = (0.145 - Math.abs(ka)) * 2.6 - Math.max(0.0, Math.abs(vaY) - 0.85) * 1.8;

        double keyhole = smoothMaxD(phreaticOval, vadoseTrench, 0.08);
        double chamber = (kb - 0.56) * 0.85 - Math.max(0.0, Math.abs(wy - (aquiferY + 8.0)) / 18.0 - 0.72) * 1.2;
        return (float) applyEnv(Math.max(keyhole, chamber), corridorEnv, ENV_PENALTY);
    }

    private float evaluateMountainCathedral(int wx, int wy, int wz, float centerY, float halfH, float activity) {
        double dyRel = (wy - centerY) / Math.max(18.0, halfH);
        double absDy = Math.abs(dyRel);
        if (absDy >= 1.04) {
            return SOLID_SENTINEL;
        }
        double env = (1.0 - SeededHash.smoothstep(0.76, 1.04, absDy)) * activity;
        if (env <= 0.0) {
            return SOLID_SENTINEL;
        }

        double ca = SimplexNoise.sample3D(wx / 125.0, wy / 95.0, wz / 125.0, seedCathA);
        double cb = SimplexNoise.sample3D(wx / 56.0, wy / 52.0, wz / 56.0, seedCathB);

        double strata = Math.sin((wy + ca * 6.0) * (Math.PI * 2.0 / 16.0)) * 0.045;
        double breakdown = SeededHash.smoothstep(-0.45, -1.0, dyRel) * (0.14 + 0.12 * cb);
        double cavern = (ca * 0.80 + cb * 0.20 + strata - breakdown) - 0.09;

        // Slightly broader column spacing and radius yields sturdy 4-10 block pillars instead of thin shards.
        double flare = 1.0 + 0.55 * (dyRel * dyRel);
        double pVal = Math.abs(SimplexNoise.sample3D(wx / 44.0, wy / 220.0, wz / 44.0, seedCathPillar));
        double pillar = Math.max(0.0, 0.138 * flare - pVal) * 4.8;
        return (float) applyEnv(cavern - pillar, env, ENV_PENALTY);
    }

    @SuppressWarnings("java:S107")
    private float evaluateTectonicGallery(
            int wx,
            int wy,
            int wz,
            ColumnContext col,
            float aquiferY,
            float karstAct,
            MagmaPocketInfo pocket,
            float activity
    ) {
        double sealEnv = 1.0;
        if (col.surfaceHeight < seaLevel + 6.0f && wy <= seaLevel + 2.0f) {
            sealEnv *= SeededHash.smoothstep(seaLevel - 2.0, seaLevel + 6.0, col.surfaceHeight);
        }
        if (karstAct > 0.15f && wy <= aquiferY + 4.0f) {
            sealEnv *= SeededHash.smoothstep(aquiferY, aquiferY + 4.0, wy);
        }
        if (pocket.active && wy <= pocket.lavaLevelY + 2) {
            sealEnv *= 1.0 - SeededHash.smoothstep(0.0, 0.35, pocket.lavaRimSeal);
        }
        double env = activity * sealEnv;
        if (env <= 0.0) {
            return SOLID_SENTINEL;
        }

        double ta = SimplexNoise.sample3D(wx / 96.0, wy / 64.0, wz / 96.0, seedTectA);
        double tb = SimplexNoise.sample3D(wx / 88.0, wy / 66.0, wz / 88.0, seedTectB);

        double levelWave = 0.5 + 0.5 * Math.cos((wy + ta * 16.0) * (Math.PI * 2.0 / 44.0));
        double levelEnv = SeededHash.smoothstep(0.24, 0.68, levelWave);
        double gallery = applyEnv((0.265 - Math.sqrt(ta * ta + tb * tb)) * 2.0, levelEnv * env, TECTONIC_ENV_PENALTY);

        double sx = (0.80 * wx + 0.60 * wz) / 290.0;
        double sz = (-0.60 * wx + 0.80 * wz) / 92.0;
        float stress = Math.clamp((col.plateConvergence + col.plateTransform * 0.85f) * 1.4f, 0.0f, 1.0f);
        double fissureGate = SeededHash.lerp(0.32, 1.0, SeededHash.smoothstep(0.08, 0.42, stress));
        double tf = SimplexNoise.sample3D(sx, wy / 260.0, sz, seedTectFissure);
        double fissureMod = SeededHash.smoothstep(0.08, 0.48, tb);
        double fissure = applyEnv((0.046 - Math.abs(tf)) * 4.8, fissureMod * fissureGate * env, TECTONIC_ENV_PENALTY);

        return (float) Math.max(gallery, fissure);
    }

    private float evaluateFloodedGrotto(int wx, int wy, int wz, float activity) {
        double env = SeededHash.smoothstep(-40.0, -28.0, wy) * activity;
        if (env <= 0.0) {
            return SOLID_SENTINEL;
        }

        double ga = SimplexNoise.sample3D(wx / 110.0, wy / 66.0, wz / 110.0, seedGrottoA);
        double gb = SimplexNoise.sample3D(wx / 96.0, wy / 60.0, wz / 96.0, seedGrottoB);
        double tube = (0.205 - Math.sqrt(ga * ga + gb * gb)) * 2.0;

        double lensWave = 0.5 + 0.5 * Math.cos((wy + 8.0 + ga * 10.0) * (Math.PI * 2.0 / 52.0));
        double mixingLens = applyEnv((ga - 0.50) * 1.1, SeededHash.smoothstep(0.24, 0.72, lensWave), TECTONIC_ENV_PENALTY);
        return (float) applyEnv(Math.max(tube, mixingLens), env, ENV_PENALTY);
    }

    @SuppressWarnings("java:S107")
    private float evaluateVolcanicMagma(
            int wx,
            int wy,
            int wz,
            float surfaceHeight,
            float pyroY,
            MagmaPocketInfo pocket,
            float activity
    ) {
        double env = activity;
        if (surfaceHeight < seaLevel + 6.0f) {
            env *= SeededHash.smoothstep(-46.0, -56.0, wy);
        }
        if (env <= 0.0) {
            return SOLID_SENTINEL;
        }

        double va = SimplexNoise.sample3D(wx / 110.0, wy / 72.0, wz / 110.0, seedVolcA);
        double vb = SimplexNoise.sample3D(wx / 98.0, wy / 66.0, wz / 98.0, seedVolcB);

        // Broader horizontal continuity produces longer arched lava tubes instead of sparse circular dots.
        double dyPyro = (wy - pyroY) / 11.5;
        double floorCut = Math.max(0.0, -0.35 - dyPyro) * 2.4;
        double archY = Math.max(0.0, dyPyro) * 0.52;
        double pyroArch = (0.31 - Math.sqrt(va * va + archY * archY)) * 1.65 - floorCut;
        double pyroEnv = SeededHash.smoothstep(-0.55, -0.05, vb) * SeededHash.smoothstep(0.98, 0.45, Math.abs(dyPyro));
        double pyroTube = applyEnv(pyroArch, pyroEnv, ENV_PENALTY);

        if (pocket.active && wy <= pocket.lavaLevelY + 2 && pocket.lavaRimSeal > 0.0f && !pocket.insideLavaBowl) {
            pyroTube -= pocket.lavaRimSeal * 1.05;
        }

        double deepBoost = SeededHash.smoothstep(-32.0, -82.0, wy);
        double chamber = ((va * 0.80 + vb * 0.20) - (0.64 - 0.22 * deepBoost)) * 1.15;
        double d = applyEnv(Math.max(pyroTube, chamber), env, ENV_PENALTY);

        if (pocket.active && surfaceHeight >= seaLevel + 6.0f) {
            double pShape = evaluateMagmaPocket3D(wy, surfaceHeight, va, pocket);
            if (pShape > d) {
                d = pShape;
            }
        }
        return (float) d;
    }

    private void evaluateMagmaPocket2D(double worldX, double worldZ, MagmaPocketInfo out) {
        out.reset();
        double px = worldX / MAGMA_CELL_SIZE;
        double pz = worldZ / MAGMA_CELL_SIZE;
        int cx = SeededHash.fastFloor(px);
        int cz = SeededHash.fastFloor(pz);
        long h = SeededHash.hash2D(cx, cz, seedMagmaCell);
        if (SeededHash.toUnitDouble(SeededHash.mix64(h ^ ACTIVE_SALT)) >= MAGMA_SPAWN_CHANCE) {
            return;
        }

        double ox = cx + 0.28 + 0.44 * SeededHash.toUnitDouble(h);
        double oz = cz + 0.28 + 0.44 * SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedMagmaCell ^ OFFSET_Z_SALT));
        double ddx = (px - ox) * MAGMA_CELL_SIZE;
        double ddz = (pz - oz) * MAGMA_CELL_SIZE;
        double dist = Math.sqrt(ddx * ddx + ddz * ddz);

        double radiusXZ = 24.0 + SeededHash.toUnitDouble(SeededHash.mix64(h ^ SIZE_SALT)) * 10.0;
        if (dist > radiusXZ + 10.0) {
            return;
        }

        double levelRoll = SeededHash.toUnitDouble(SeededHash.mix64(h ^ LEVEL_SALT));
        int lavaY = MAGMA_POCKET_MIN_Y + (int) Math.floor(levelRoll * MAGMA_POCKET_SPAN_Y);
        float normR = (float) (dist / radiusXZ);

        out.active = true;
        out.insideLavaBowl = normR <= 0.90f;
        out.lavaRimSeal = (float) SeededHash.smoothstep(0.82, 0.98, normR)
                * (1.0f - (float) SeededHash.smoothstep(1.06, 1.32, normR));
        out.lavaLevelY = lavaY;
        out.normR = normR;
    }

    private static double evaluateMagmaPocket3D(int wy, float surfaceHeight, double warpNoise, MagmaPocketInfo pocket) {
        double centerY = pocket.lavaLevelY + 2.0;
        double halfH = 12.0;
        if (centerY + halfH > surfaceHeight - 16.0) {
            return SOLID_SENTINEL;
        }
        double dy = (wy - centerY) / halfH;
        double ellip = pocket.normR * pocket.normR + dy * dy + warpNoise * 0.14;
        return Math.clamp((0.88 - ellip) * 0.72, -DENSITY_LIMIT, DENSITY_LIMIT);
    }

    private byte resolveFillKind(
            int worldX,
            int worldY,
            int worldZ,
            CaveType type,
            ColumnContext col,
            float aquiferY
    ) {
        if (worldY <= GLOBAL_LAVA_Y) {
            return CaveSample.FILL_LAVA;
        }
        return switch (type) {
            case FLOODED_GROTTO -> worldY < seaLevel ? CaveSample.FILL_WATER : CaveSample.FILL_AIR;
            case KARST_RIVER -> (undergroundRiversEnabled && worldY <= aquiferY)
                    ? CaveSample.FILL_WATER
                    : CaveSample.FILL_AIR;
            case VOLCANIC_MAGMA -> {
                int pocketLavaY = magmaPocketLavaYAt(worldX, worldZ, col.surfaceHeight);
                yield (pocketLavaY != Integer.MIN_VALUE && worldY <= pocketLavaY)
                        ? CaveSample.FILL_LAVA
                        : CaveSample.FILL_AIR;
            }
            default -> CaveSample.FILL_AIR;
        };
    }

    private float computeKarstAquiferY(double worldX, double worldZ) {
        return (float) (26.0 + SimplexNoise.sample2D(worldX / 520.0, worldZ / 520.0, seedAquifer) * 6.0);
    }

    private float computePyroductHorizonY(double worldX, double worldZ) {
        return (float) (-18.0 + SimplexNoise.sample2D(worldX / 380.0, worldZ / 380.0, seedPyroFloor) * 18.0);
    }

    private float computeCathedralCenterY(double worldX, double worldZ, float surfaceHeight) {
        double floorLimit = seaLevel + 14.0 + 20.0;
        double ceilLimit = Math.max(floorLimit + 1.0, surfaceHeight - LAND_COVER - 22.0);
        double offset = SimplexNoise.sample2D(worldX / 300.0, worldZ / 300.0, seedCathB) * 24.0;
        double target = seaLevel + 44.0 + Math.max(0.0, surfaceHeight - (seaLevel + 95.0)) * 0.45 + offset;
        return (float) Math.clamp(target, floorLimit, ceilLimit);
    }

    private float computeCathedralHalfHeight(double worldX, double worldZ) {
        return (float) (34.0 + SimplexNoise.sample2D(worldX / 240.0, worldZ / 240.0, seedCathA) * 7.0);
    }

    private float computeKarstActivity(ColumnContext col) {
        if (col.karstWeight <= 0.01f || col.surfaceHeight < seaLevel - 2.0f) {
            return 0.0f;
        }
        double coastGate = SeededHash.smoothstep(seaLevel - 2.0, seaLevel + 8.0, col.surfaceHeight);
        double heatSuppress = 1.0 - SeededHash.smoothstep(0.32, 0.50, col.geothermalHeat);
        return (float) (col.karstWeight * coastGate * heatSuppress);
    }

    private float computeCathedralActivity(ColumnContext col) {
        if (col.continentalness <= 0.25f || col.surfaceHeight <= seaLevel + 95.0f) {
            return 0.0f;
        }
        double contGate = SeededHash.smoothstep(0.25, 0.36, col.continentalness);
        double heightGate = SeededHash.smoothstep(seaLevel + 95.0, seaLevel + 125.0, col.surfaceHeight);
        return (float) (contGate * heightGate);
    }

    private float computeTectonicActivity(ColumnContext col) {
        float rock = Math.max(col.graniteWeight, col.sedimentaryWeight);
        if (rock <= 0.01f) {
            return 0.0f;
        }
        float stress = Math.clamp((col.plateConvergence + col.plateTransform * 0.85f) * 1.4f, 0.0f, 1.0f);
        return rock * (0.42f + 0.58f * stress);
    }

    private float computeGrottoActivity(ColumnContext col) {
        if (col.surfaceHeight >= seaLevel - 4.0f) {
            return 0.0f;
        }
        return (float) SeededHash.smoothstep(seaLevel - 4.0, seaLevel - 10.0, col.surfaceHeight);
    }

    private float computeVolcanicActivity(ColumnContext col) {
        double geoGate = SeededHash.smoothstep(0.40, 0.56, col.geothermalHeat);
        return (float) Math.max(geoGate, col.basaltWeight);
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

    private static double applyEnv(double rawDensity, double env, double penalty) {
        if (env <= 0.0) {
            return SOLID_SENTINEL;
        }
        return Math.clamp(rawDensity - (1.0 - env) * penalty, -DENSITY_LIMIT, DENSITY_LIMIT);
    }

    private static double smoothMaxD(double a, double b, double k) {
        double h = Math.clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
        return a + (b - a) * h + k * h * (1.0 - h);
    }

    private static float combineDensities(float a, float b) {
        if (a <= SOLID_SENTINEL + 0.01f) {
            return b;
        }
        if (b <= SOLID_SENTINEL + 0.01f) {
            return a;
        }
        float h = Math.clamp(0.5f + 0.5f * (b - a) / SMOOTH_UNION_K, 0.0f, 1.0f);
        return a + (b - a) * h + SMOOTH_UNION_K * h * (1.0f - h);
    }
}