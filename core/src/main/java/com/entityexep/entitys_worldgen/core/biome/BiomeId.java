package com.entityexep.entitys_worldgen.core.biome;

/**
 * Core biome identifiers including ocean bathymetry zones and lowland climate diversity.
 * Expanded to the full 22-26+ custom JSON biome roster in Phase 5.
 */
public enum BiomeId {
    OCEAN_TRENCH(0x0B1E3D),
    DEEP_OCEAN(0x133566),
    OCEAN_SHELF(0x216199),
    CORAL_REEF_SHALLOWS(0x2E9EB3),

    TEMPERATE_MEADOW_VALLEY(0x6FAF4E),
    SUNLIT_BIRCH_VALLEY(0x7FC25B),
    ANCIENT_PINE_FOREST(0x2D6136),
    SAVANNA_STEPPE(0xB39C49),
    ARID_DESERT_DUNES(0xDEC378),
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