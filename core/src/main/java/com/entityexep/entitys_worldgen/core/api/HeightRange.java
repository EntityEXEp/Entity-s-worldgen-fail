package com.entityexep.entitys_worldgen.core.api;

/**
 * Vertical bounds of a generated dimension matching Minecraft 1.21.1 DimensionType constraints.
 * Both {@code minY} and {@code height} must be multiples of 16.
 */
public record HeightRange(int minY, int height, int seaLevel) {

    public static final int MC_MIN_Y_LIMIT = -2032;
    public static final int MC_MAX_Y_LIMIT = 2031;
    public static final int MC_MIN_HEIGHT = 16;
    public static final int MC_MAX_HEIGHT = 4064;

    public HeightRange {
        if (minY < MC_MIN_Y_LIMIT || (minY & 15) != 0) {
            throw new IllegalArgumentException("minY must be a multiple of 16 and >= " + MC_MIN_Y_LIMIT + ", got " + minY);
        }
        if (height < MC_MIN_HEIGHT || height > MC_MAX_HEIGHT || (height & 15) != 0) {
            throw new IllegalArgumentException("height must be a multiple of 16 in [" + MC_MIN_HEIGHT + ", " + MC_MAX_HEIGHT + "], got " + height);
        }
        int maxBlockY = minY + height - 1;
        if (maxBlockY > MC_MAX_Y_LIMIT) {
            throw new IllegalArgumentException("maxBlockY (" + maxBlockY + ") exceeds MC 1.21.1 limit " + MC_MAX_Y_LIMIT);
        }
        if (seaLevel <= minY || seaLevel >= maxBlockY) {
            throw new IllegalArgumentException("seaLevel (" + seaLevel + ") must lie strictly inside (" + minY + ", " + maxBlockY + ")");
        }
    }

    public int maxBlockY() {
        return minY + height - 1;
    }

    public int sectionsCount() {
        return height >> 4;
    }

    /**
     * Abyssal extended Overworld: -256..511 (768 blocks, 48 sections, sea level 63).
     */
    public static HeightRange extendedDefault() {
        return new HeightRange(-256, 768, 63);
    }

    /**
     * Vanilla-height compatibility range: -64..319 (384 blocks, 24 sections, sea level 63).
     */
    public static HeightRange vanillaLite() {
        return new HeightRange(-64, 384, 63);
    }
}