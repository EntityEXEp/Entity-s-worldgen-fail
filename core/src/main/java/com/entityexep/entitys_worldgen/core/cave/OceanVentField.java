package com.entityexep.entitys_worldgen.core.cave;

import com.entityexep.entitys_worldgen.core.math.SeededHash;

/**
 * Stateless, thread-safe, zero-allocation seafloor geology field placing:
 * - BLACK_SMOKER: clustered 8-19m sulfide chimneys on divergent ridges / volcanic arcs
 * - LOST_CITY_TOWER: tall 14-32m chalky carbonate towers with tiered flanges on ocean flanks
 * - BLUE_HOLE: steep 28-40m submerged karst sinkholes on shallow ocean shelves and coral reefs
 *
 * Evaluated strictly inside ocean columns (zero CPU cost on land).
 * All clusters stay interior to 220m cells so no 3x3 neighbor scan is required.
 */
public final class OceanVentField {

    public enum FeatureKind {
        NONE,
        BLACK_SMOKER,
        LOST_CITY_TOWER,
        BLUE_HOLE
    }

    private static final double CELL_SIZE_BLOCKS = 220.0;
    private static final int MAX_CHIMNEYS_PER_FIELD = 5;
    private static final long ACTIVE_SALT = 0x9E3779B97F4A7C15L;
    private static final long OFFSET_Z_SALT = 0x7A4B2E19C3D5F681L;
    private static final long KIND_SALT = 0x517CC1B727220A95L;
    private static final long CHIMNEY_SALT = 0x2545F4914F6CDD1DL;

    private final long seedField;
    private final int seaLevel;

    public OceanVentField(long worldSeed, int seaLevel) {
        this.seedField = SeededHash.deriveSeed(worldSeed, 9601L);
        this.seaLevel = seaLevel;
    }

    public static final class Sample {
        public FeatureKind kind = FeatureKind.NONE;
        public int effectiveSurfaceY;
        public int chimneyTopY;
        public int throatFloorY;
        public boolean inChimney;
        public boolean inThroat;
        public boolean inMound;
        public boolean inBlueHole;

        public void reset(int originalSurfaceY) {
            this.kind = FeatureKind.NONE;
            this.effectiveSurfaceY = originalSurfaceY;
            this.chimneyTopY = originalSurfaceY;
            this.throatFloorY = originalSurfaceY;
            this.inChimney = false;
            this.inThroat = false;
            this.inMound = false;
            this.inBlueHole = false;
        }

        public boolean hasLostCityFlange(int wy) {
            if (kind != FeatureKind.LOST_CITY_TOWER || !inChimney) {
                return false;
            }
            int rel = wy - effectiveSurfaceY;
            return rel > 2 && Math.floorMod(rel, 6) == 0;
        }
    }

    public void sampleColumn(
            int worldX,
            int worldZ,
            int baseSurfaceY,
            float plateDivergence,
            float plateTransform,
            float geothermalHeat,
            Sample out
    ) {
        out.reset(baseSurfaceY);
        if (baseSurfaceY >= seaLevel - 2) {
            return;
        }

        double px = worldX / CELL_SIZE_BLOCKS;
        double pz = worldZ / CELL_SIZE_BLOCKS;
        int cx = SeededHash.fastFloor(px);
        int cz = SeededHash.fastFloor(pz);

        long h = SeededHash.hash2D(cx, cz, seedField);
        double activeRoll = SeededHash.toUnitDouble(SeededHash.mix64(h ^ ACTIVE_SALT));

        double fieldX = (cx + 0.25 + 0.50 * SeededHash.toUnitDouble(h)) * CELL_SIZE_BLOCKS;
        double fieldZ = (cz + 0.25 + 0.50 * SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedField ^ OFFSET_Z_SALT))) * CELL_SIZE_BLOCKS;
        double dx = worldX - fieldX;
        double dz = worldZ - fieldZ;
        double distSq = dx * dx + dz * dz;
        if (distSq > 30.0 * 30.0) {
            return;
        }

        if (baseSurfaceY >= seaLevel - 13 && baseSurfaceY <= seaLevel - 3) {
            if (activeRoll < 0.20) {
                evalBlueHole(dx, dz, baseSurfaceY, h, out);
            }
            return;
        }

        if (baseSurfaceY > seaLevel - 14) {
            return;
        }
        boolean volcanicRidge = plateDivergence > 0.12f || geothermalHeat > 0.24f;
        double spawnThreshold = volcanicRidge ? 0.52 : (plateTransform > 0.12f ? 0.40 : 0.24);
        if (activeRoll >= spawnThreshold) {
            return;
        }

        double kindRoll = SeededHash.toUnitDouble(SeededHash.mix64(h ^ KIND_SALT));
        boolean isBlackSmoker = volcanicRidge ? (kindRoll < 0.78) : (kindRoll < 0.35);
        evalVentCluster(worldX, worldZ, fieldX, fieldZ, Math.sqrt(distSq), baseSurfaceY, isBlackSmoker, h, out);
    }

    private void evalBlueHole(double dx, double dz, int baseSurfaceY, long h, Sample out) {
        double dist = Math.sqrt(dx * dx + dz * dz);
        double sizeRoll = SeededHash.toUnitDouble(SeededHash.mix64(h ^ CHIMNEY_SALT));
        double radius = 10.0 + sizeRoll * 6.0;
        if (dist > radius + 2.0) {
            return;
        }
        int holeDepth = (int) Math.round(28.0 + sizeRoll * 12.0);
        int floorY = Math.max(-34, baseSurfaceY - holeDepth);
        if (floorY >= baseSurfaceY - 8) {
            return;
        }

        double edgeT = SeededHash.smoothstep(radius - 1.5, radius + 2.0, dist);
        int carvedY = (int) Math.round(SeededHash.lerp(floorY, baseSurfaceY, edgeT));
        if (carvedY < baseSurfaceY) {
            out.kind = FeatureKind.BLUE_HOLE;
            out.effectiveSurfaceY = carvedY;
            out.inBlueHole = true;
        }
    }

    @SuppressWarnings("java:S107")
    private void evalVentCluster(
            int wx,
            int wz,
            double fieldX,
            double fieldZ,
            double fieldDist,
            int baseSurfaceY,
            boolean blackSmoker,
            long h,
            Sample out
    ) {
        int maxAllowedTop = seaLevel - 5;
        if (baseSurfaceY + 5 >= maxAllowedTop) {
            return;
        }

        double moundRadius = blackSmoker ? 20.0 : 24.0;
        double moundPeak = blackSmoker ? 4.0 : 3.0;
        int moundLift = (int) Math.round(moundPeak * Math.exp(-(fieldDist * fieldDist) / (moundRadius * moundRadius * 0.45)));
        int moundTopY = Math.min(maxAllowedTop - 4, baseSurfaceY + moundLift);

        out.kind = blackSmoker ? FeatureKind.BLACK_SMOKER : FeatureKind.LOST_CITY_TOWER;
        out.effectiveSurfaceY = moundTopY;
        out.inMound = moundLift > 0;

        int count = 3 + (int) ((h >>> 58) % (MAX_CHIMNEYS_PER_FIELD - 2));
        int bestChimTop = moundTopY;
        int bestThroatFloor = moundTopY;
        boolean hitChim = false;
        boolean hitThroat = false;

        for (int i = 0; i < count; i++) {
            long ch = SeededHash.mix64(h ^ (CHIMNEY_SALT * (i + 1L)));
            double ang = SeededHash.toUnitDouble(ch) * (Math.PI * 2.0);
            double radOff = (i == 0) ? 1.5 : (4.5 + 11.5 * SeededHash.toUnitDouble(SeededHash.mix64(ch ^ ACTIVE_SALT)));
            double cx = fieldX + Math.cos(ang) * radOff;
            double cz = fieldZ + Math.sin(ang) * radOff;

            double ddx = wx - cx;
            double ddz = wz - cz;
            double cDist = Math.sqrt(ddx * ddx + ddz * ddz);
            double baseR = blackSmoker ? 3.2 : 3.4;
            if (cDist > baseR) {
                continue;
            }

            double hRoll = SeededHash.toUnitDouble(SeededHash.mix64(ch ^ KIND_SALT));
            int rawHeight = blackSmoker ? (8 + (int) (hRoll * 12.0)) : (14 + (int) (hRoll * 19.0));
            int spireTop = Math.min(maxAllowedTop, moundTopY + rawHeight);
            if (spireTop <= moundTopY + 3) {
                continue;
            }

            double taperRate = blackSmoker ? 0.12 : 0.08;
            int maxLocalHeight = (int) Math.floor((baseR - cDist) / taperRate);
            int colTop = Math.min(spireTop, moundTopY + Math.max(1, maxLocalHeight));

            if (colTop > bestChimTop) {
                bestChimTop = colTop;
                hitChim = true;
                if (blackSmoker && cDist <= 1.15 && colTop - moundTopY >= 4) {
                    hitThroat = true;
                    bestThroatFloor = Math.max(moundTopY + 1, colTop - 3);
                } else {
                    hitThroat = false;
                }
            }
        }

        if (hitChim) {
            out.inChimney = true;
            out.chimneyTopY = bestChimTop;
            out.inThroat = hitThroat;
            out.throatFloorY = bestThroatFloor;
        }
    }
}