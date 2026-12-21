package com.entityexep.entitys_worldgen.core.macro;

import com.entityexep.entitys_worldgen.core.biome.BiomeId;

/**
 * Immutable macro-scale terrain and geological sample at world (x, z) before erosion and hydrology.
 */
public record MacroSample(
        float height,
        float continentalness,
        float mountainBelt,
        float ridge,
        float oceanDepth,
        float temperature,
        float moisture,
        float plateCrust,
        float plateConvergence,
        float plateDivergence,
        float plateTransform,
        float geothermalHeat,
        float volcanicMask,
        float crystalMask,
        RockProvince rockProvince,
        BiomeId biome
) {
    public boolean isOcean(int seaLevel) {
        return height < seaLevel;
    }
}