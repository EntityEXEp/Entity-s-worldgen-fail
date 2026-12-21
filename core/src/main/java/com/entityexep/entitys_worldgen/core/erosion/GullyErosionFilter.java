package com.entityexep.entitys_worldgen.core.erosion;

import com.entityexep.entitys_worldgen.core.math.SeededHash;

/**
 * Clean-room, stateless, seam-free local slope-aligned gully erosion filter.
 * Uses two broad, coherent 2D Procedural Phasor wavelet layers (Tricard et al. 2019 principles)
 * aligned perpendicular to the terrain gradient to sculpt natural alpine couloirs and ribs
 * without high-frequency fuzz or excessive CPU overhead.
 */
public final class GullyErosionFilter {

    private static final double TWO_PI = Math.PI * 2.0;
    private static final double ENVELOPE_FALLOFF = 2.6;
    private static final long OFFSET_Z_SALT = 0x7A4B2E19C3D5F681L;
    private static final long PHASE_SALT = 0x517CC1B727220A95L;

    private final long seedOctave0;
    private final long seedOctave1;

    public GullyErosionFilter(long worldSeed) {
        this.seedOctave0 = SeededHash.deriveSeed(worldSeed, 6001L);
        this.seedOctave1 = SeededHash.deriveSeed(worldSeed, 6002L);
    }

    /**
     * Reusable caller-owned accumulator eliminating heap allocations in hot loops.
     */
    public static final class Scratch {
        double value;
        double dx;
        double dz;
    }

    /**
     * Computes smooth vertical gully displacement (in blocks) aligned straight downhill.
     * Decays cleanly to 0 on flat valleys and exact summit crests to prevent singularities.
     */
    public double evaluateDisplacement(
            double worldX,
            double worldZ,
            double slopeDx,
            double slopeDz,
            double strengthBlocks,
            Scratch scratch
    ) {
        if (strengthBlocks <= 0.0) {
            return 0.0;
        }
        double gx = slopeDx;
        double gz = slopeDz;
        double slopeLen = Math.sqrt(gx * gx + gz * gz);
        double baseGate = SeededHash.smoothstep(0.06, 0.34, slopeLen);
        if (baseGate <= 1e-4) {
            return 0.0;
        }

        // Primary sculpted mountain couloirs (~340m cell spacing, ~210m wavelength).
        double amp0 = strengthBlocks * 0.65 * baseGate;
        double invLen0 = 1.0 / Math.max(1e-6, slopeLen);
        samplePhasorLayer(worldX, worldZ, 1.0 / 340.0, 1.0 / 210.0, -gz * invLen0, gx * invLen0, seedOctave0, scratch);
        double total = scratch.value * amp0;

        // Gentle slope deflection bends secondary ribs into primary couloirs without chaotic fuzz.
        gx += scratch.dx * amp0 * 0.22;
        gz += scratch.dz * amp0 * 0.22;

        // Secondary alpine ribs (~175m cell spacing, ~110m wavelength).
        double amp1 = strengthBlocks * 0.35 * baseGate;
        double len1 = Math.sqrt(gx * gx + gz * gz);
        double gate1 = SeededHash.smoothstep(0.06, 0.30, len1);
        if (gate1 > 1e-4) {
            double invLen1 = 1.0 / Math.max(1e-6, len1);
            samplePhasorLayer(worldX, worldZ, 1.0 / 175.0, 1.0 / 110.0, -gz * invLen1, gx * invLen1, seedOctave1, scratch);
            total += scratch.value * amp1 * gate1;
        }

        return total;
    }

    private void samplePhasorLayer(
            double worldX,
            double worldZ,
            double cellFreq,
            double waveFreq,
            double dirX,
            double dirZ,
            long seed,
            Scratch out
    ) {
        double px = worldX * cellFreq;
        double pz = worldZ * cellFreq;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);
        double invCellFreq = 1.0 / cellFreq;
        double waveNumber = TWO_PI * waveFreq;
        long seedZ = SeededHash.deriveSeed(seed, OFFSET_Z_SALT);
        long seedPhi = SeededHash.deriveSeed(seed, PHASE_SALT);

        double re = 0.0;
        double im = 0.0;
        double reDx = 0.0;
        double reDz = 0.0;
        double imDx = 0.0;
        double imDz = 0.0;
        double wSum = 0.0;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                long hx = SeededHash.hash2D(cx, cz, seed);
                long hz = SeededHash.hash2D(cx, cz, seedZ);
                double ox = cx + 0.15 + 0.70 * SeededHash.toUnitDouble(hx);
                double oz = cz + 0.15 + 0.70 * SeededHash.toUnitDouble(hz);

                double dcx = px - ox;
                double dcz = pz - oz;
                double env = Math.exp(-ENVELOPE_FALLOFF * (dcx * dcx + dcz * dcz));
                if (env < 1e-4) {
                    continue;
                }

                double phi = SeededHash.toUnitDouble(SeededHash.hash2D(cx, cz, seedPhi)) * TWO_PI;
                double rx = worldX - ox * invCellFreq;
                double rz = worldZ - oz * invCellFreq;
                double phase = waveNumber * (rx * dirX + rz * dirZ) + phi;
                double cp = Math.cos(phase);
                double sp = Math.sin(phase);

                re += env * cp;
                im += env * sp;
                reDx += -env * sp * waveNumber * dirX;
                reDz += -env * sp * waveNumber * dirZ;
                imDx += env * cp * waveNumber * dirX;
                imDz += env * cp * waveNumber * dirZ;
                wSum += env;
            }
        }

        double magSq = re * re + im * im;
        if (magSq < 1e-8) {
            out.value = 0.0;
            out.dx = 0.0;
            out.dz = 0.0;
            return;
        }

        double mag = Math.sqrt(magSq);
        double invMag = 1.0 / mag;
        double coherence = SeededHash.smoothstep(0.0, 1.0, Math.min(1.0, mag / Math.max(0.10, wSum * 0.50)));

        double cosVal = re * invMag;
        double sinVal = im * invMag;
        double dThetaDx = (re * imDx - im * reDx) / magSq;
        double dThetaDz = (re * imDz - im * reDz) / magSq;

        // Smooth concave troughs and crisp mountain ribs (u^1.35).
        double u = 0.5 * (cosVal + 1.0);
        double profile = (Math.pow(u, 1.35) * 2.0 - 1.0) * coherence;
        double dProfDu = 2.7 * Math.pow(Math.max(1e-4, u), 0.35) * coherence;

        out.value = profile;
        out.dx = dProfDu * (-0.5 * sinVal * dThetaDx);
        out.dz = dProfDu * (-0.5 * sinVal * dThetaDz);
    }
}