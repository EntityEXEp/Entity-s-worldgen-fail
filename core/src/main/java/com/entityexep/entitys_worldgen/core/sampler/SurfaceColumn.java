package com.entityexep.entitys_worldgen.core.sampler;

import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;

/**
 * Mutable reusable Single-Source-of-Truth column descriptor shared across
 * getBaseHeight, BiomeSource, fillFromNoise, buildSurface, caves, and /ewg diagnostics.
 */
public final class SurfaceColumn {

    public float baseHeight;
    public float surfaceHeight;
    public float waterSurface;
    public float riverDepth;
    public float flowFlux;
    public float flowDirX;
    public float flowDirZ;
    public float slope;
    public float temperature;
    public float moisture;
    public float continentalness;
    public float mountainBelt;
    public float plateConvergence;
    public float plateTransform;
    public float geothermalHeat;
    public float volcanicMask;
    public float crystalMask;
    public float karstWeight;
    public float graniteWeight;
    public float sedimentaryWeight;
    public float basaltWeight;
    public byte waterKind = HydroTileData.WATER_DRY;
    public RockProvince rockProvince = RockProvince.GRANITE_SHIELD;
    public BiomeId biome = BiomeId.TEMPERATE_MEADOW_VALLEY;

    public boolean hasWaterAboveSurface(int seaLevel) {
        return waterSurface > surfaceHeight + 0.05f && waterSurface >= seaLevel - 150;
    }

    public int surfaceBlockY() {
        return Math.round(surfaceHeight);
    }

    public int waterBlockY() {
        return Math.round(waterSurface);
    }
}