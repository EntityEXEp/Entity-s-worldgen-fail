package com.entityexep.entitys_worldgen.core.hydrology;

import com.entityexep.entitys_worldgen.core.macro.RockProvince;

import java.util.Arrays;

/**
 * Applies rock-hardness-aware thermal talus relaxation (preserving crisp alpine summits)
 * and discrete Stream Power Law channel incision with cold-climate glacial valley widening.
 */
public final class ThermalAndStreamPowerEroder {

    private static final int[] DX = {-1, 1, 0, 0, -1, 1, -1, 1};
    private static final int[] DZ = {0, 0, -1, 1, -1, -1, 1, 1};
    private static final float[] DIST_MULT = {1.0f, 1.0f, 1.0f, 1.0f, 1.4142135f, 1.4142135f, 1.4142135f, 1.4142135f};

    // High rock-face thresholds keep granite/basalt/karst crags towering (~415-498)
    // while softer sedimentary basins relax smoothly into broad talus aprons.
    private static final float[] TALUS_TAN_BY_PROVINCE = {
            1.35f, // GRANITE_SHIELD: steep alpine crags
            1.15f, // LIMESTONE_KARST: dramatic karst cliffs
            0.78f, // SEDIMENTARY_BASIN: wider gentle talus aprons
            1.25f  // BASALT_VOLCANIC: firm volcanic ridges
    };

    private static final float[] HARDNESS_BY_PROVINCE = {
            1.50f, // GRANITE_SHIELD
            0.90f, // LIMESTONE_KARST
            0.68f, // SEDIMENTARY_BASIN
            1.22f  // BASALT_VOLCANIC
    };

    private ThermalAndStreamPowerEroder() {
    }

    /**
     * Order-independent double-buffered thermal talus erosion above sea level.
     */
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

        for (int p = 0; p < passes; p++) {
            Arrays.fill(deltaScratch, 0.0f);
            for (int z = 1; z < size - 1; z++) {
                int row = z * size;
                for (int x = 1; x < size - 1; x++) {
                    int idx = row + x;
                    float h = height[idx];
                    if (h <= seaLevel + 0.5f) {
                        continue;
                    }
                    int prov = provinceOrdinal[idx] & 3;
                    float talusDrop = TALUS_TAN_BY_PROVINCE[prov] * stepBlocks;

                    float maxExcess = 0.0f;
                    float totalExcess = 0.0f;
                    for (int d = 0; d < 8; d++) {
                        int nIdx = (z + DZ[d]) * size + (x + DX[d]);
                        float limit = talusDrop * DIST_MULT[d];
                        float excess = (h - height[nIdx]) - limit;
                        if (excess > 0.0f) {
                            totalExcess += excess;
                            if (excess > maxExcess) {
                                maxExcess = excess;
                            }
                        }
                    }

                    if (totalExcess <= 0.0f) {
                        continue;
                    }
                    float move = maxExcess * rate;
                    deltaScratch[idx] -= move;

                    float invTotal = move / totalExcess;
                    for (int d = 0; d < 8; d++) {
                        int nIdx = (z + DZ[d]) * size + (x + DX[d]);
                        float limit = talusDrop * DIST_MULT[d];
                        float excess = (h - height[nIdx]) - limit;
                        if (excess > 0.0f) {
                            deltaScratch[nIdx] += excess * invTotal;
                        }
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
    }

    /**
     * Discrete Stream Power Law incision processed strictly downstream-to-upstream
     * along {@code floodOrder} so every receiver already holds its final elevation.
     */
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
            float riverThreshold
    ) {
        if (erosionStrength <= 0.0f) {
            return;
        }
        float incisionCoeff = 0.85f * erosionStrength;
        int total = floodOrder.length;

        for (int p = 0; p < total; p++) {
            int u = floodOrder[p];
            if (isLake[u] != 0 || height[u] <= seaLevel + 0.25f) {
                continue;
            }
            int v = receiver[u];
            if (v < 0) {
                continue;
            }
            float q = flux[u];
            if (q < riverThreshold * 0.65f) {
                continue;
            }

            int ux = u % size;
            int uz = u / size;
            int vx = v % size;
            int vz = v / size;
            float dist = (ux != vx && uz != vz) ? stepBlocks * 1.4142135f : stepBlocks;
            float downstreamFloor = Math.max(seaLevel + 0.01f,
                    isLake[v] != 0 ? waterSurface[v] + 0.01f : height[v] + 0.01f);

            float slope = Math.max(0.0f, (height[u] - downstreamFloor) / dist);
            if (slope <= 0.0f) {
                continue;
            }

            float hardness = HARDNESS_BY_PROVINCE[provinceOrdinal[u] & 3];
            double power = incisionCoeff * Math.pow(q, 0.45) * Math.min(1.8f, slope) / hardness;
            float maxCut = Math.min(24.0f, (height[u] - downstreamFloor) * 0.68f);
            float cut = (float) Math.min(maxCut, power);
            if (cut > 0.0f) {
                height[u] -= cut;
                if (temperature[u] < 0.30f && height[u] > seaLevel + 95.0f && q >= riverThreshold) {
                    widenGlacialShoulders(height, isLake, ux, uz, size, height[u], cut * 0.28f, seaLevel);
                }
            }
        }
    }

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