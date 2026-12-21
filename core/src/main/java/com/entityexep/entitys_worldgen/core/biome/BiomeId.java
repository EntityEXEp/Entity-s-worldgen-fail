package com.entityexep.entitys_worldgen.core.biome;

/**
 * Core biome identifiers (Vertical Slice set plus ocean bathymetry zones).
 * Expanded to the full v1.0.0 roster in Phase 5 after terrain shaping is locked.
 */
public enum BiomeId {
    OCEAN_TRENCH(0x0B1E3D),
    DEEP_OCEAN(0x133566),
    OCEAN_SHELF(0x216199),
    CORAL_REEF_SHALLOWS(0x2E9EB3),

    TEMPERATE_MEADOW_VALLEY(0x6FAF4E),
    ANCIENT_PINE_FOREST(0x2D6136),
    KARST_HIGHLANDS(0x9EA39A),
    VOLCANIC_CALDERA(0x4A3A38),
    ALPINE_PEAKS(0xC9D2D9),
    GLACIAL_PEAKS(0xEDF4FA),

    PRISMATIC_CRYSTAL_HOLLOW(0x9B5DE5);

    private final int previewRgb;

    BiomeId(int previewRgb) {
        this.previewRgb = previewRgb;
    }

    public int previewRgb() {
        return previewRgb;
    }

    public boolean isOcean() {
        return this == OCEAN_TRENCH
                || this == DEEP_OCEAN
                || this == OCEAN_SHELF
                || this == CORAL_REEF_SHALLOWS;
    }
}