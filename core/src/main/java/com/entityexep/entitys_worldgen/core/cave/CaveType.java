package com.entityexep.entitys_worldgen.core.cave;

/**
 * Geological 3D cave system archetypes generated inside the pure Java :core engine.
 */
public enum CaveType {
    NONE(0x2B2D30),
    KARST_RIVER(0x3DB2E0),
    MOUNTAIN_CATHEDRAL(0xC9A25D),
    TECTONIC_GALLERY(0x8C96A6),
    FLOODED_GROTTO(0x1E6FA8),
    VOLCANIC_MAGMA(0xE85D2A);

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