package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.macro.RockProvince;

import java.util.Arrays;

/**
 * Applies rock-hardness-aware thermal talus relaxation, unconditionally stable
 * implicit FastScape Stream Power Law incision (Braun & Willett 2013, n=1),
 * cold-climate glacial U-valley shoulder widening, and allocation-free hillslope diffusion.
 */
public final class ThermalAndStreamPowerEroder {

    private static final int[] DX = {-1, 1, 0, 0, -1, 1, -1, 1};
    private static final int[] DZ = {0, 0, -1, 1, -1, -1, 1, 1};
    private static final float SQRT2 = (float) Math.sqrt(2.0);
    private static final float[] DIST_MULT = {1.0f, 1.0f, 1.0f, 1.0f, SQRT2, SQRT2, SQRT2, SQRT2};

    private static final float[] TALUS_TAN_BY_PROVINCE = {
            1.35f, // GRANITE_SHIELD: steep alpine crags
            1.15f, // LIMESTONE_KARST: dramatic karst cliffs
            0.78f, // SEDIMENTARY_BASIN: wider gentle talus aprons
            1.25f  // BASALT_VOLCANIC: firm volcanic ridges
    };

    private static final float[] HARDNESS_BY_PROVINCE = {
            1.45f, // GRANITE_SHIELD
            0.92f, // LIMESTONE_KARST
            0.70f, // SEDIMENTARY_BASIN
            1.20f  // BASALT_VOLCANIC
    };

    private ThermalAndStreamPowerEroder() {
    }

    /**
     * Order-independent double-buffered thermal talus erosion above sea level.
     */
    @SuppressWarnings("java:S107")
    public static void applyThermalRelaxation(
            float[] height,
            byte[] provinceOrdinal,
            float[] deltaScratch,
            int size,
            int stepBlocks,
            float seaLevel,
            float erosionStrength,
            int passes
    ) {
        if (erosionStrength <= 0.0f || passes <= 0) {
            return;
        }
        float rate = Math.min(0.32f, 0.18f * erosionStrength);
        int total = size * size;

        for (int p = 0; p < passes; p++) {
            Arrays.fill(deltaScratch, 0.0f);
            for (int z = 1; z < size - 1; z++) {
                relaxRow(height, provinceOrdinal, deltaScratch, z, size, stepBlocks, seaLevel, rate);
            }
            for (int i = 0; i < total; i++) {
                if (height[i] > seaLevel) {
                    height[i] = Math.max(seaLevel + 0.1f, height[i] + deltaScratch[i]);
                }
            }
        }
    }

    @SuppressWarnings("java:S107")
    private static void relaxRow(
            float[] height,
            byte[] provinceOrdinal,
            float[] deltaScratch,
            int z,
            int size,
            int stepBlocks,
            float seaLevel,
            float rate
    ) {
        int row = z * size;
        for (int x = 1; x < size - 1; x++) {
            int idx = row + x;
            float h = height[idx];
            if (h <= seaLevel + 0.5f) {
                continue;
            }
            float talusDrop = TALUS_TAN_BY_PROVINCE[provinceOrdinal[idx] & 3] * stepBlocks;
            distributeTalus(height, deltaScratch, x, z, idx, h, size, talusDrop, rate);
        }
    }

    @SuppressWarnings("java:S107")
    private static void distributeTalus(
            float[] height,
            float[] deltaScratch,
            int x,
            int z,
            int idx,
            float h,
            int size,
            float talusDrop,
            float rate
    ) {
        float maxExcess = 0.0f;
        float totalExcess = 0.0f;
        for (int d = 0; d < 8; d++) {
            int nIdx = (z + DZ[d]) * size + (x + DX[d]);
            float excess = (h - height[nIdx]) - (talusDrop * DIST_MULT[d]);
            if (excess > 0.0f) {
                totalExcess += excess;
                if (excess > maxExcess) {
                    maxExcess = excess;
                }
            }
        }
        if (totalExcess <= 0.0f) {
            return;
        }
        float move = maxExcess * rate;
        deltaScratch[idx] -= move;
        float invTotal = move / totalExcess;
        for (int d = 0; d < 8; d++) {
            int nIdx = (z + DZ[d]) * size + (x + DX[d]);
            float excess = (h - height[nIdx]) - (talusDrop * DIST_MULT[d]);
            if (excess > 0.0f) {
                deltaScratch[nIdx] += excess * invTotal;
            }
        }
    }

    /**
     * Implicit O(N) Braun & Willett (2013) Stream Power incision processed strictly
     * downstream-to-upstream along {@code floodOrder}. Never overshoots below its receiver,
     * naturally converging toward concave Flint Law river profiles.
     */
    @SuppressWarnings("java:S107")
    public static void applyStreamPowerIncision(
            float[] height,
            float[] waterSurface,
            float[] flux,
            float[] temperature,
            byte[] provinceOrdinal,
            byte[] isLake,
            int[] floodOrder,
            int[] receiver,
            int size,
            int stepBlocks,
            float seaLevel,
            float erosionStrength,
            float riverThreshold,
            float dtK
    ) {
        if (erosionStrength <= 0.0f || dtK <= 0.0f) {
            return;
        }
        float effectiveDtK = dtK * erosionStrength;
        float minFlux = Math.max(8.0f, riverThreshold * 0.22f);

        for (int u : floodOrder) {
            inciseCell(height, waterSurface, flux, temperature, provinceOrdinal, isLake, receiver,
                    u, size, stepBlocks, seaLevel, effectiveDtK, riverThreshold, minFlux);
        }
    }

    @SuppressWarnings("java:S107")
    private static void inciseCell(
            float[] height,
            float[] waterSurface,
            float[] flux,
            float[] temperature,
            byte[] provinceOrdinal,
            byte[] isLake,
            int[] receiver,
            int u,
            int size,
            int stepBlocks,
            float seaLevel,
            float effectiveDtK,
            float riverThreshold,
            float minFlux
    ) {
        if (isLake[u] != 0 || height[u] <= seaLevel + 0.25f) {
            return;
        }
        int v = receiver[u];
        float q = flux[u];
        if (v < 0 || q < minFlux) {
            return;
        }

        int ux = u % size;
        int uz = u / size;
        int vx = v % size;
        int vz = v / size;
        float dist = (ux == vx || uz == vz) ? (float) stepBlocks : (stepBlocks * SQRT2);
        float recvFloor = isLake[v] != 0 ? (waterSurface[v] + 0.01f) : (height[v] + 0.01f);
        float downstreamZ = Math.max(seaLevel + 0.05f, recvFloor);
        float zOld = height[u];
        if (zOld <= downstreamZ) {
            return;
        }

        float hardness = HARDNESS_BY_PROVINCE[provinceOrdinal[u] & 3];
        float c = (float) ((effectiveDtK * Math.pow(q, 0.45)) / (hardness * dist));
        float zNew = (zOld + c * downstreamZ) / (1.0f + c);
        float cut = Math.min(28.0f, zOld - zNew);
        if (cut <= 0.0f) {
            return;
        }

        height[u] = zOld - cut;
        if (temperature[u] < 0.30f && height[u] > seaLevel + 95.0f && q >= riverThreshold) {
            widenGlacialShoulders(height, isLake, ux, uz, size, height[u], cut * 0.28f, seaLevel);
        }
    }

    /**
     * Gentle double-buffered hillslope diffusion (dz/dt = D * laplacian(z)) above sea level.
     * Unrolled scalar neighbor reads avoid allocating arrays inside hot loops.
     */
    public static void applyHillslopeDiffusion(
            float[] height,
            float[] deltaScratch,
            int size,
            float seaLevel,
            float coeff
    ) {
        if (coeff <= 0.0f) {
            return;
        }
        float safeCoeff = Math.min(0.14f, coeff);
        Arrays.fill(deltaScratch, 0.0f);

        for (int z = 1; z < size - 1; z++) {
            int row = z * size;
            for (int x = 1; x < size - 1; x++) {
                int idx = row + x;
                float h = height[idx];
                if (h <= seaLevel + 0.5f) {
                    continue;
                }
                float sum = 0.0f;
                int count = 0;
                float hl = height[idx - 1];
                if (hl > seaLevel) {
                    sum += hl;
                    count++;
                }
                float hr = height[idx + 1];
                if (hr > seaLevel) {
                    sum += hr;
                    count++;
                }
                float hu = height[idx - size];
                if (hu > seaLevel) {
                    sum += hu;
                    count++;
                }
                float hd = height[idx + size];
                if (hd > seaLevel) {
                    sum += hd;
                    count++;
                }
                if (count > 0) {
                    deltaScratch[idx] = (sum - h * count) * safeCoeff;
                }
            }
        }

        int total = size * size;
        for (int i = 0; i < total; i++) {
            if (height[i] > seaLevel) {
                height[i] = Math.max(seaLevel + 0.1f, height[i] + deltaScratch[i]);
            }
        }
    }

    @SuppressWarnings("java:S107")
    private static void widenGlacialShoulders(
            float[] height,
            byte[] isLake,
            int cx,
            int cz,
            int size,
            float bedY,
            float maxLower,
            float seaLevel
    ) {
        for (int d = 0; d < 4; d++) {
            int nx = cx + DX[d];
            int nz = cz + DZ[d];
            if (nx <= 0 || nz <= 0 || nx >= size - 1 || nz >= size - 1) {
                continue;
            }
            int nIdx = nz * size + nx;
            if (isLake[nIdx] != 0 || height[nIdx] <= bedY + 1.0f || height[nIdx] <= seaLevel + 1.0f) {
                continue;
            }
            float diff = height[nIdx] - bedY;
            height[nIdx] -= Math.min(maxLower, diff * 0.22f);
        }
    }

    public static byte provinceOrdinal(RockProvince province) {
        return (byte) province.ordinal();
    }
}