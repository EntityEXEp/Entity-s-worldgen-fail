package com.entityexep.entitys_worldgen.core.macro;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise.FractalSpec;

/**
 * Places rare, unforgettable geological mega-anomalies evaluated BEFORE erosion and hydrology:
 * - Continental titan peaks (pyramidal alpine giants rising toward the world ceiling)
 * - Giant shield volcanoes with organic escarpments and summit calderas
 * - Abyssal ocean mega-trenches (Mariana-class deep marine chasms in open oceans)
 * All elevation and coast thresholds use smoothstep gates to eliminate sheer cutoff cliffs.
 */
public final class MegaLandmarkField {

    public enum LandmarkType {
        NONE,
        TITAN_PEAK,
        SHIELD_COLOSSUS,
        ABYSSAL_TRENCH
    }

    private static final double CELL_SIZE_BLOCKS = 11500.0;
    private static final double SPAWN_CHANCE = 0.45;
    private static final long KIND_SALT = 0x517CC1B727220A95L;
    private static final long ACTIVE_SALT = 0x9E3779B97F4A7C15L;
    private static final long OFFSET_Z_SALT = 0x7A4B2E19C3D5F681L;
    private static final long ANGLE_SALT = 0x2545F4914F6CDD1DL;

    private final long seedCellX;
    private final long seedCellZ;
    private final long seedMeta;
    private final long seedWarp;
    private final long seedFlutes;
    private final FractalSpec specWarp;
    private final FractalSpec specFlutes;
    private final HeightRange range;
    private final double targetPeakAboveSea;
    private final double targetTrenchDepth;

    public MegaLandmarkField(long worldSeed, HeightRange range) {
        this.seedCellX = SeededHash.deriveSeed(worldSeed, 7001L);
        this.seedCellZ = SeededHash.deriveSeed(worldSeed, 7002L);
        this.seedMeta = SeededHash.deriveSeed(worldSeed, 7003L);
        this.seedWarp = SeededHash.deriveSeed(worldSeed, 7004L);
        this.seedFlutes = SeededHash.deriveSeed(worldSeed, 7005L);
        this.specWarp = FractalSpec.fbm(3, 1.0 / 900.0, 2.05, 0.48);
        this.specFlutes = new FractalSpec(4, 1.0 / 520.0, 2.08, 0.50, 1.45);
        this.range = range;
        this.targetPeakAboveSea = (range.maxBlockY() - 10.0) - range.seaLevel();
        this.targetTrenchDepth = range.seaLevel() - (range.minY() + 12.0);
    }

    /**
     * Computes signed vertical displacement (positive = mountain/shield titan, negative = abyssal mega-trench).
     */
    public float evaluateLift(
            double worldX,
            double worldZ,
            double baseHeight,
            double continentalness,
            double mountainBelt,
            double geothermalHeat
    ) {
        double px = worldX / CELL_SIZE_BLOCKS;
        double pz = worldZ / CELL_SIZE_BLOCKS;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);
        double sea = range.seaLevel();

        double bestLift = 0.0;
        double bestDrop = 0.0;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long hActive = SeededHash.hash2D(cx, cz, seedMeta);
                if (SeededHash.toUnitDouble(SeededHash.mix64(hActive ^ ACTIVE_SALT)) >= SPAWN_CHANCE) {
                    continue;
                }

                long hx = SeededHash.hash2D(cx, cz, seedCellX);
                long hz = SeededHash.hash2D(cx, cz, seedCellZ ^ OFFSET_Z_SALT);
                double centerX = (cx + 0.22 + 0.56 * SeededHash.toUnitDouble(hx)) * CELL_SIZE_BLOCKS;
                double centerZ = (cz + 0.22 + 0.56 * SeededHash.toUnitDouble(hz)) * CELL_SIZE_BLOCKS;

                double ddx = worldX - centerX;
                double ddz = worldZ - centerZ;
                double distSq = ddx * ddx + ddz * ddz;
                if (distSq > 2800.0 * 2800.0) {
                    continue;
                }

                double kindRoll = SeededHash.toUnitDouble(SeededHash.mix64(hActive ^ KIND_SALT));
                if (kindRoll < 0.30 && continentalness < -0.18 && baseHeight < sea - 6.0) {
                    double angle = SeededHash.toUnitDouble(SeededHash.mix64(hActive ^ ANGLE_SALT)) * Math.PI;
                    double drop = evaluateAbyssalTrench(worldX, worldZ, ddx, ddz, angle, baseHeight, continentalness);
                    if (drop > bestDrop) {
                        bestDrop = drop;
                    }
                } else if (continentalness >= 0.14 && baseHeight > sea + 2.0) {
                    double coastSafety = SeededHash.smoothstep(0.14, 0.34, continentalness);
                    double heightSafety = SeededHash.smoothstep(sea + 2.0, sea + 20.0, baseHeight);
                    double rawDist = Math.sqrt(distSq);
                    double lift = kindRoll < 0.62
                            ? evaluateShieldColossus(worldX, worldZ, rawDist, baseHeight, geothermalHeat)
                            : evaluateTitanPeak(worldX, worldZ, rawDist, baseHeight, mountainBelt);
                    lift *= coastSafety * heightSafety;
                    if (lift > bestLift) {
                        bestLift = lift;
                    }
                }
            }
        }

        return (float) (bestLift - bestDrop);
    }

    private double evaluateTitanPeak(
            double worldX,
            double worldZ,
            double rawDist,
            double baseHeight,
            double mountainBelt
    ) {
        double radius = 1550.0;
        double warp = SimplexNoise.fbm2D(worldX, worldZ, seedWarp, specWarp) * 290.0;
        double r = (rawDist + warp) / radius;
        if (r >= 1.0) {
            return 0.0;
        }
        double beltGate = SeededHash.lerp(0.38, 1.0, SeededHash.smoothstep(0.10, 0.50, mountainBelt));
        double flutes = SimplexNoise.fbm2D(worldX, worldZ, seedFlutes, specFlutes) * 0.5 + 0.5;
        double shape = Math.pow(1.0 - r, 1.85) * (0.76 + 0.36 * flutes);
        double desiredExtra = Math.max(0.0, (range.seaLevel() + targetPeakAboveSea * 0.96) - baseHeight);
        return Math.min(desiredExtra, shape * targetPeakAboveSea * 0.80 * beltGate);
    }

    private double evaluateShieldColossus(
            double worldX,
            double worldZ,
            double rawDist,
            double baseHeight,
            double geothermalHeat
    ) {
        double radius = 2150.0;
        double warp = SimplexNoise.fbm2D(worldX, worldZ, seedWarp, specWarp) * 240.0;
        double r = (rawDist + warp) / radius;
        if (r >= 1.0) {
            return 0.0;
        }
        double geoBoost = SeededHash.lerp(0.75, 1.05, SeededHash.smoothstep(0.10, 0.55, geothermalHeat));
        double scarp = 1.0 - SeededHash.smoothstep(0.72, 0.98, r);
        double shield = Math.pow(1.0 - SeededHash.clamp01(r / 0.85), 1.15);
        double caldera = (1.0 - SeededHash.smoothstep(0.06, 0.19, r)) * 0.24;
        double flankDetail = SimplexNoise.fbm2D(worldX, worldZ, seedFlutes, specFlutes) * 0.06;

        double profile = Math.max(0.0, (scarp * 0.20 + shield * 0.80 - caldera + flankDetail * shield));
        double desiredCap = Math.max(0.0, (range.seaLevel() + targetPeakAboveSea * 0.90) - baseHeight);
        return Math.min(desiredCap, profile * targetPeakAboveSea * 0.74 * geoBoost);
    }

    private double evaluateAbyssalTrench(
            double worldX,
            double worldZ,
            double ddx,
            double ddz,
            double angle,
            double baseHeight,
            double continentalness
    ) {
        double ca = Math.cos(angle);
        double sa = Math.sin(angle);
        double along = ddx * ca + ddz * sa;
        double across = -ddx * sa + ddz * ca;
        double warp = SimplexNoise.fbm2D(worldX, worldZ, seedWarp, specWarp) * 260.0;

        // Curved elongated chasm (~4200m long x ~900m wide).
        double bend = Math.sin(along / 1200.0) * 320.0;
        double normAlong = Math.abs(along) / 2100.0;
        double normAcross = Math.abs(across + bend + warp) / 480.0;
        double dist = Math.sqrt(normAlong * normAlong + normAcross * normAcross);
        if (dist >= 1.0) {
            return 0.0;
        }
        double oceanSafety = SeededHash.smoothstep(-0.18, -0.34, continentalness);
        double depthSafety = SeededHash.smoothstep(range.seaLevel() - 6.0, range.seaLevel() - 26.0, baseHeight);
        double shape = Math.pow(1.0 - dist, 1.55);
        double maxCut = Math.max(0.0, baseHeight - (range.minY() + 12.0));
        return Math.min(maxCut, shape * targetTrenchDepth * 0.58 * oceanSafety * depthSafety);
    }
}