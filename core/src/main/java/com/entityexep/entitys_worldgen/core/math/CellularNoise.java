package com.entityexep.entitys_worldgen.core.math;

/**
 * Stateless, thread-safe, zero-allocation 2D Voronoi/Worley noise.
 * Used for tectonic plate boundaries (F2 - F1), subduction trenches,
 * volcanic caldera centers, and rare rounded fantasy anomalies.
 */
public final class CellularNoise {

    private static final long OFFSET_Z_SALT = 0x7A4B2E19C3D5F681L;

    private CellularNoise() {
    }

    /**
     * Caller-owned reusable container to avoid heap allocations in hot sampling loops.
     */
    public static final class CellResult {
        public double f1;
        public double f2;
        public long cellHash;

        public double edgeDistance() {
            return Math.max(0.0, f2 - f1);
        }
    }

    /**
     * Evaluates F1 (nearest center), F2 (second nearest center), and nearest cell hash.
     * Results are written directly into {@code out}.
     */
    public static void sampleInto(
            double x,
            double z,
            double frequency,
            double jitter,
            long seed,
            CellResult out
    ) {
        double px = x * frequency;
        double pz = z * frequency;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);
        long seedZ = SeededHash.deriveSeed(seed, OFFSET_Z_SALT);

        double best1 = Double.MAX_VALUE;
        double best2 = Double.MAX_VALUE;
        long bestHash = 0L;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long hx = SeededHash.hash2D(cx, cz, seed);
                long hz = SeededHash.hash2D(cx, cz, seedZ);
                double ox = (SeededHash.toUnitDouble(hx) - 0.5) * jitter + 0.5;
                double oz = (SeededHash.toUnitDouble(hz) - 0.5) * jitter + 0.5;

                double ddx = (cx + ox) - px;
                double ddz = (cz + oz) - pz;
                double distSq = ddx * ddx + ddz * ddz;

                if (distSq < best1) {
                    best2 = best1;
                    best1 = distSq;
                    bestHash = hx;
                } else if (distSq < best2) {
                    best2 = distSq;
                }
            }
        }

        out.f1 = Math.sqrt(best1);
        out.f2 = Math.sqrt(best2);
        out.cellHash = bestHash;
    }

    /**
     * Convenience helper returning distance to nearest cell center (F1).
     */
    public static double nearestDistance(double x, double z, double frequency, double jitter, long seed) {
        double px = x * frequency;
        double pz = z * frequency;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);
        long seedZ = SeededHash.deriveSeed(seed, OFFSET_Z_SALT);
        double bestSq = Double.MAX_VALUE;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long hx = SeededHash.hash2D(cx, cz, seed);
                long hz = SeededHash.hash2D(cx, cz, seedZ);
                double ox = (SeededHash.toUnitDouble(hx) - 0.5) * jitter + 0.5;
                double oz = (SeededHash.toUnitDouble(hz) - 0.5) * jitter + 0.5;
                double ddx = (cx + ox) - px;
                double ddz = (cz + oz) - pz;
                double distSq = ddx * ddx + ddz * ddz;
                if (distSq < bestSq) {
                    bestSq = distSq;
                }
            }
        }
        return Math.sqrt(bestSq);
    }
}