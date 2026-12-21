package com.entityexep.entitys_worldgen.core.math;

/**
 * Deterministic, stateless, allocation-free bit-mixing and math utilities.
 * Safe for concurrent invocation across arbitrary worker threads.
 */
public final class SeededHash {

    private static final long GOLDEN_GAMMA = 0x9E3779B97F4A7C15L;
    private static final long MIX_A = 0xBF58476D1CE4E5B9L;
    private static final long MIX_B = 0x94D049BB133111EBL;

    private SeededHash() {
    }

    /**
     * SplitMix64 finalizer producing well-distributed 64-bit hashes.
     */
    public static long mix64(long value) {
        long h = (value ^ (value >>> 30)) * MIX_A;
        h = (h ^ (h >>> 27)) * MIX_B;
        return h ^ (h >>> 31);
    }

    public static long deriveSeed(long worldSeed, long salt) {
        return mix64(worldSeed ^ (salt * GOLDEN_GAMMA));
    }

    public static long hash2D(int x, int z, long seed) {
        long h = seed ^ (x * GOLDEN_GAMMA) ^ (z * MIX_A);
        return mix64(h);
    }

    public static long hash3D(int x, int y, int z, long seed) {
        long h = seed ^ (x * GOLDEN_GAMMA) ^ (y * MIX_A) ^ (z * MIX_B);
        return mix64(h);
    }

    /**
     * Converts a 64-bit hash to a uniform float in [0, 1).
     */
    public static float toUnitFloat(long hash) {
        return (hash >>> 40) * (1.0f / (1L << 24));
    }

    /**
     * Converts a 64-bit hash to a uniform double in [0, 1).
     */
    public static double toUnitDouble(long hash) {
        return (hash >>> 11) * (1.0 / (1L << 53));
    }

    public static int fastFloor(double value) {
        int i = (int) value;
        return value < i ? i - 1 : i;
    }

    public static double clamp01(double value) {
        return Math.clamp(value, 0.0, 1.0);
    }

    public static float clamp01(float value) {
        return Math.clamp(value, 0.0f, 1.0f);
    }

    public static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    public static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    public static double smoothstep(double edge0, double edge1, double x) {
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }

    public static double smootherstep(double edge0, double edge1, double x) {
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }
}