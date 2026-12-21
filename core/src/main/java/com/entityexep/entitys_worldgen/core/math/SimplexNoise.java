package com.entityexep.entitys_worldgen.core.math;

/**
 * Stateless, thread-safe, allocation-free 2D and 3D Simplex noise with double-precision
 * coordinates, rotated octaves, exact analytical 2D gradients, and properly normalized
 * gradient-weighted (Swiss-style) eroded FBM / ridged evaluators.
 */
public final class SimplexNoise {

    private static final double F2 = 0.5 * (Math.sqrt(3.0) - 1.0);
    private static final double G2 = (3.0 - Math.sqrt(3.0)) / 6.0;
    private static final double SCALE_2D = 99.2043; // Exact peak normalization for 16 unit gradients (r^2 < 0.5)

    private static final double F3 = 1.0 / 3.0;
    private static final double G3 = 1.0 / 6.0;
    private static final double SCALE_3D = 32.0; // Canonical scale for 12 equal-length edge gradients (r^2 < 0.6)

    // 37-degree rotation matrix applied between 2D octaves to break lattice alignment.
    private static final double ROT_COS = 0.79863551;
    private static final double ROT_SIN = 0.60181502;
    // Keeps accumulated Simplex gradient magnitudes in a gentle, well-behaved damping range.
    private static final double GRAD_ACCUM_SCALE = 0.25;

    private static final double[] GRAD2_X = new double[16];
    private static final double[] GRAD2_Y = new double[16];

    private static final double[] GRAD3_X = {1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0};
    private static final double[] GRAD3_Y = {1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1};
    private static final double[] GRAD3_Z = {0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1};

    static {
        for (int i = 0; i < 16; i++) {
            double angle = i * (Math.PI / 8.0);
            GRAD2_X[i] = Math.cos(angle);
            GRAD2_Y[i] = Math.sin(angle);
        }
    }

    private SimplexNoise() {
    }

    /**
     * Reusable immutable descriptor for 2D/3D fractal noise layers.
     */
    public record FractalSpec(
            int octaves,
            double baseFrequency,
            double lacunarity,
            double gain,
            double sharpness
    ) {
        public static FractalSpec fbm(int octaves, double baseFrequency, double lacunarity, double gain) {
            return new FractalSpec(octaves, baseFrequency, lacunarity, gain, 1.0);
        }
    }

    /**
     * Caller-owned reusable container holding a 2D noise value and its exact analytical derivatives.
     */
    public static final class GradResult {
        public double value;
        public double dx;
        public double dz;
    }

    /**
     * Evaluates 2D Simplex noise in [-1, 1].
     */
    public static double sample2D(double x, double z, long seed) {
        double s = (x + z) * F2;
        int i = SeededHash.fastFloor(x + s);
        int j = SeededHash.fastFloor(z + s);

        double t = (i + j) * G2;
        double x0 = x - (i - t);
        double z0 = z - (j - t);

        int i1 = x0 > z0 ? 1 : 0;
        int j1 = 1 - i1;

        double x1 = x0 - i1 + G2;
        double z1 = z0 - j1 + G2;
        double x2 = x0 - 1.0 + 2.0 * G2;
        double z2 = z0 - 1.0 + 2.0 * G2;

        double sum = corner2D(x0, z0, i, j, seed)
                + corner2D(x1, z1, i + i1, j + j1, seed)
                + corner2D(x2, z2, i + 1, j + 1, seed);

        return Math.clamp(sum * SCALE_2D, -1.0, 1.0);
    }

    private static double corner2D(double cx, double cz, int ix, int iz, long seed) {
        double tt = 0.5 - cx * cx - cz * cz;
        if (tt <= 0.0) {
            return 0.0;
        }
        tt *= tt;
        int idx = (int) (SeededHash.hash2D(ix, iz, seed) & 15L);
        return tt * tt * (GRAD2_X[idx] * cx + GRAD2_Y[idx] * cz);
    }

    /**
     * Evaluates 2D Simplex noise together with its exact analytical gradient (d/dx, d/dz).
     * Writes directly into {@code out} with zero heap allocations.
     */
    public static void sample2DGrad(double x, double z, long seed, GradResult out) {
        double s = (x + z) * F2;
        int i = SeededHash.fastFloor(x + s);
        int j = SeededHash.fastFloor(z + s);

        double t = (i + j) * G2;
        double x0 = x - (i - t);
        double z0 = z - (j - t);

        int i1 = x0 > z0 ? 1 : 0;
        int j1 = 1 - i1;

        double x1 = x0 - i1 + G2;
        double z1 = z0 - j1 + G2;
        double x2 = x0 - 1.0 + 2.0 * G2;
        double z2 = z0 - 1.0 + 2.0 * G2;

        out.value = 0.0;
        out.dx = 0.0;
        out.dz = 0.0;
        accumulateCorner2DGrad(x0, z0, i, j, seed, out);
        accumulateCorner2DGrad(x1, z1, i + i1, j + j1, seed, out);
        accumulateCorner2DGrad(x2, z2, i + 1, j + 1, seed, out);

        out.value *= SCALE_2D;
        out.dx *= SCALE_2D;
        out.dz *= SCALE_2D;
    }

    private static void accumulateCorner2DGrad(double cx, double cz, int ix, int iz, long seed, GradResult out) {
        double tt = 0.5 - cx * cx - cz * cz;
        if (tt <= 0.0) {
            return;
        }
        double tt2 = tt * tt;
        double tt3 = tt2 * tt;
        double tt4 = tt2 * tt2;
        int idx = (int) (SeededHash.hash2D(ix, iz, seed) & 15L);
        double gx = GRAD2_X[idx];
        double gz = GRAD2_Y[idx];
        double dot = gx * cx + gz * cz;

        out.value += tt4 * dot;
        out.dx += -8.0 * tt3 * cx * dot + tt4 * gx;
        out.dz += -8.0 * tt3 * cz * dot + tt4 * gz;
    }

    /**
     * Evaluates 3D Simplex noise in [-1, 1].
     */
    public static double sample3D(double x, double y, double z, long seed) {
        double s = (x + y + z) * F3;
        int i = SeededHash.fastFloor(x + s);
        int j = SeededHash.fastFloor(y + s);
        int k = SeededHash.fastFloor(z + s);

        double t = (i + j + k) * G3;
        double x0 = x - (i - t);
        double y0 = y - (j - t);
        double z0 = z - (k - t);

        int rank = (x0 >= y0 ? 4 : 0) | (y0 >= z0 ? 2 : 0) | (x0 >= z0 ? 1 : 0);
        int i1 = simplexOffset1I(rank);
        int j1 = simplexOffset1J(rank);
        int k1 = simplexOffset1K(rank);
        int i2 = simplexOffset2I(rank);
        int j2 = simplexOffset2J(rank);
        int k2 = simplexOffset2K(rank);

        double x1 = x0 - i1 + G3;
        double y1 = y0 - j1 + G3;
        double z1 = z0 - k1 + G3;
        double x2 = x0 - i2 + 2.0 * G3;
        double y2 = y0 - j2 + 2.0 * G3;
        double z2 = z0 - k2 + 2.0 * G3;
        double x3 = x0 - 1.0 + 3.0 * G3;
        double y3 = y0 - 1.0 + 3.0 * G3;
        double z3 = z0 - 1.0 + 3.0 * G3;

        double sum = corner3D(x0, y0, z0, i, j, k, seed)
                + corner3D(x1, y1, z1, i + i1, j + j1, k + k1, seed)
                + corner3D(x2, y2, z2, i + i2, j + j2, k + k2, seed)
                + corner3D(x3, y3, z3, i + 1, j + 1, k + 1, seed);

        return Math.clamp(sum * SCALE_3D, -1.0, 1.0);
    }

    private static int simplexOffset1I(int r) {
        return (r == 7 || r == 5) ? 1 : 0;
    }

    private static int simplexOffset1J(int r) {
        return (r == 2 || r == 3) ? 1 : 0;
    }

    private static int simplexOffset1K(int r) {
        return (r == 4 || r == 0) ? 1 : 0;
    }

    private static int simplexOffset2I(int r) {
        return (r == 7 || r == 5 || r == 4 || r == 3) ? 1 : 0;
    }

    private static int simplexOffset2J(int r) {
        return (r == 7 || r == 3 || r == 2 || r == 0) ? 1 : 0;
    }

    private static int simplexOffset2K(int r) {
        return (r == 5 || r == 4 || r == 2 || r == 0) ? 1 : 0;
    }

    private static double corner3D(double cx, double cy, double cz, int ix, int iy, int iz, long seed) {
        double tt = 0.6 - cx * cx - cy * cy - cz * cz;
        if (tt <= 0.0) {
            return 0.0;
        }
        tt *= tt;
        long h = SeededHash.hash3D(ix, iy, iz, seed);
        int idx = (int) (((h >>> 32) * 12L) >>> 32);
        return tt * tt * (GRAD3_X[idx] * cx + GRAD3_Y[idx] * cy + GRAD3_Z[idx] * cz);
    }

    /**
     * Normalized 2D Fractal Brownian Motion with inter-octave rotation, returning [-1, 1].
     */
    public static double fbm2D(double x, double z, long seed, FractalSpec spec) {
        if (spec.octaves() <= 0) {
            return 0.0;
        }
        double px = x * spec.baseFrequency();
        double pz = z * spec.baseFrequency();
        double lac = spec.lacunarity();
        double gain = spec.gain();
        double sum = 0.0;
        double norm = 0.0;
        double amp = 1.0;

        for (int o = 0; o < spec.octaves(); o++) {
            long octaveSeed = SeededHash.deriveSeed(seed, o + 1L);
            sum += sample2D(px, pz, octaveSeed) * amp;
            norm += amp;
            double nx = (ROT_COS * px - ROT_SIN * pz) * lac;
            double nz = (ROT_SIN * px + ROT_COS * pz) * lac;
            px = nx;
            pz = nz;
            amp *= gain;
        }
        return Math.clamp(sum / norm, -1.0, 1.0);
    }

    /**
     * Properly normalized gradient-weighted eroded FBM (Quilez/Swiss style).
     * Accumulates octave derivatives in the common world orientation frame.
     */
    public static void erodedFbm2D(
            double x,
            double z,
            long seed,
            FractalSpec spec,
            double slopeDamping,
            GradResult tmp,
            GradResult out
    ) {
        if (spec.octaves() <= 0) {
            out.value = 0.0;
            out.dx = 0.0;
            out.dz = 0.0;
            return;
        }
        double freq = spec.baseFrequency();
        double px = x * freq;
        double pz = z * freq;
        double cumCos = 1.0;
        double cumSin = 0.0;
        double lac = spec.lacunarity();
        double gain = spec.gain();

        double sum = 0.0;
        double weightNorm = 0.0;
        double amp = 1.0;
        double dSumX = 0.0;
        double dSumZ = 0.0;
        double outDx = 0.0;
        double outDz = 0.0;

        for (int o = 0; o < spec.octaves(); o++) {
            long octaveSeed = SeededHash.deriveSeed(seed, 50L + o);
            sample2DGrad(px, pz, octaveSeed, tmp);

            // Rotate each octave's gradient into the common world frame before damping/summing.
            double dirX = cumCos * tmp.dx + cumSin * tmp.dz;
            double dirZ = -cumSin * tmp.dx + cumCos * tmp.dz;
            double wdx = freq * dirX;
            double wdz = freq * dirZ;
            dSumX += dirX * GRAD_ACCUM_SCALE;
            dSumZ += dirZ * GRAD_ACCUM_SCALE;
            double gradSq = dSumX * dSumX + dSumZ * dSumZ;
            double weight = amp / (1.0 + slopeDamping * gradSq);

            sum += tmp.value * weight;
            outDx += wdx * weight;
            outDz += wdz * weight;
            weightNorm += weight;

            double nx = (ROT_COS * px - ROT_SIN * pz) * lac;
            double nz = (ROT_SIN * px + ROT_COS * pz) * lac;
            px = nx;
            pz = nz;
            double nCos = cumCos * ROT_COS - cumSin * ROT_SIN;
            double nSin = cumSin * ROT_COS + cumCos * ROT_SIN;
            cumCos = nCos;
            cumSin = nSin;
            freq *= lac;
            amp *= gain;
        }

        double invNorm = 1.0 / Math.max(1e-6, weightNorm);
        out.value = Math.clamp(sum * invNorm, -1.0, 1.0);
        out.dx = outDx * invNorm;
        out.dz = outDz * invNorm;
    }

    /**
     * Properly normalized gradient-weighted ridged multifractal returning full [0, 1] range
     * with world-space derivatives accumulated in the common orientation frame.
     */
    public static void erodedRidged2D(
            double x,
            double z,
            long seed,
            FractalSpec spec,
            double slopeDamping,
            GradResult tmp,
            GradResult out
    ) {
        if (spec.octaves() <= 0) {
            out.value = 0.0;
            out.dx = 0.0;
            out.dz = 0.0;
            return;
        }
        double freq = spec.baseFrequency();
        double px = x * freq;
        double pz = z * freq;
        double cumCos = 1.0;
        double cumSin = 0.0;
        double lac = spec.lacunarity();
        double gain = spec.gain();
        double sharp = spec.sharpness();

        double sum = 0.0;
        double weightNorm = 0.0;
        double amp = 1.0;
        double ridgeWeight = 1.0;
        double dSumX = 0.0;
        double dSumZ = 0.0;
        double outDx = 0.0;
        double outDz = 0.0;

        for (int o = 0; o < spec.octaves(); o++) {
            long octaveSeed = SeededHash.deriveSeed(seed, 200L + o);
            sample2DGrad(px, pz, octaveSeed, tmp);

            double sign = tmp.value >= 0.0 ? -1.0 : 1.0;
            double base = SeededHash.clamp01(1.0 - Math.abs(tmp.value));
            double shaped = Math.pow(base, sharp);
            double dShapedDb = sharp * Math.pow(Math.max(1e-4, base), sharp - 1.0);

            double localDx = tmp.dx * sign * dShapedDb;
            double localDz = tmp.dz * sign * dShapedDb;
            double rawDirX = cumCos * tmp.dx + cumSin * tmp.dz;
            double rawDirZ = -cumSin * tmp.dx + cumCos * tmp.dz;
            dSumX += rawDirX * GRAD_ACCUM_SCALE;
            dSumZ += rawDirZ * GRAD_ACCUM_SCALE;
            double gradSq = dSumX * dSumX + dSumZ * dSumZ;
            double erodedAmp = amp / (1.0 + slopeDamping * gradSq);
            double totalW = erodedAmp * ridgeWeight;

            double rVal = shaped * ridgeWeight;
            sum += shaped * totalW;
            double wdx = freq * (cumCos * localDx + cumSin * localDz);
            double wdz = freq * (-cumSin * localDx + cumCos * localDz);
            outDx += wdx * totalW;
            outDz += wdz * totalW;
            weightNorm += erodedAmp;

            ridgeWeight = SeededHash.clamp01(rVal * 1.85);

            double nx = (ROT_COS * px - ROT_SIN * pz) * lac;
            double nz = (ROT_SIN * px + ROT_COS * pz) * lac;
            px = nx;
            pz = nz;
            double nCos = cumCos * ROT_COS - cumSin * ROT_SIN;
            double nSin = cumSin * ROT_COS + cumCos * ROT_SIN;
            cumCos = nCos;
            cumSin = nSin;
            freq *= lac;
            amp *= gain;
        }

        double invNorm = 1.0 / Math.max(1e-6, weightNorm);
        out.value = SeededHash.clamp01(sum * invNorm);
        out.dx = outDx * invNorm;
        out.dz = outDz * invNorm;
    }

    /**
     * Rotated billow noise producing rounded massifs, rolling domes, and dunes in [0, 1].
     */
    public static double billow2D(double x, double z, long seed, FractalSpec spec) {
        if (spec.octaves() <= 0) {
            return 0.0;
        }
        double px = x * spec.baseFrequency();
        double pz = z * spec.baseFrequency();
        double lac = spec.lacunarity();
        double gain = spec.gain();
        double sum = 0.0;
        double norm = 0.0;
        double amp = 1.0;

        for (int o = 0; o < spec.octaves(); o++) {
            long octaveSeed = SeededHash.deriveSeed(seed, 300L + o);
            sum += Math.abs(sample2D(px, pz, octaveSeed)) * amp;
            norm += amp;
            double nx = (ROT_COS * px - ROT_SIN * pz) * lac;
            double nz = (ROT_SIN * px + ROT_COS * pz) * lac;
            px = nx;
            pz = nz;
            amp *= gain;
        }
        return SeededHash.clamp01(sum / norm);
    }

    /**
     * Normalized 3D Fractal Brownian Motion returning [-1, 1].
     */
    public static double fbm3D(double x, double y, double z, long seed, FractalSpec spec) {
        if (spec.octaves() <= 0) {
            return 0.0;
        }
        double sum = 0.0;
        double norm = 0.0;
        double amp = 1.0;
        double freq = spec.baseFrequency();
        for (int o = 0; o < spec.octaves(); o++) {
            long octaveSeed = SeededHash.deriveSeed(seed, 400L + o);
            sum += sample3D(x * freq, y * freq, z * freq, octaveSeed) * amp;
            norm += amp;
            freq *= spec.lacunarity();
            amp *= spec.gain();
        }
        return Math.clamp(sum / norm, -1.0, 1.0);
    }
}