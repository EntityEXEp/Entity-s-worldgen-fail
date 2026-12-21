package com.entityexep.entitys_worldgen.core.cave;

/**
 * Distinct interconnected 3D cave biome and morphology archetypes in :core.
 * Each archetype pairs a distinct real-world speleogenetic geometry with cohesive
 * floor, wall, and ceiling strata palettes.
 */
public enum CaveType {
    NONE(0x2B2D30),
    KARST_RIVER(0x3DB2E0),
    HYPOGENE_MAZE(0xA663E6),
    SANDSTONE_CANYON(0xD98245),
    LUSH_CENOTE(0x5BB85D),
    GRAND_CATHEDRAL(0xD1B878),
    GLACIAL_CONDUIT(0x74C9F5),
    TECTONIC_FISSURE(0x9BA3B0),
    VOLCANIC_PYRODUCT(0xE8632A),
    FLOODED_GROTTO(0x1E6FA8);

    private static final CaveType[] VALUES = values();

    private final int previewRgb;

    CaveType(int previewRgb) {
        this.previewRgb = previewRgb;
    }

    public int previewRgb() {
        return previewRgb;
    }

    public static CaveType byOrdinal(int ordinal) {
        if (ordinal <= 0 || ordinal >= VALUES.length) {
            return NONE;
        }
        return VALUES[ordinal];
    }
}