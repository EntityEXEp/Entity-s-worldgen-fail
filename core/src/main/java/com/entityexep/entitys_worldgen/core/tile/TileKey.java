package com.entityexep.entitys_worldgen.core.tile;

/**
 * Lossless 64-bit packing for signed 2D tile coordinates (tx, tz).
 * Avoids allocating wrapper objects as ConcurrentHashMap keys.
 */
public final class TileKey {

    private TileKey() {
    }

    public static long pack(int tileX, int tileZ) {
        return ((long) tileX << 32) | (tileZ & 0xFFFFFFFFL);
    }

    public static int unpackX(long key) {
        return (int) (key >>> 32);
    }

    public static int unpackZ(long key) {
        return (int) key;
    }

    public static int worldToTile(int blockCoord, int tileSizeBlocks) {
        return Math.floorDiv(blockCoord, tileSizeBlocks);
    }
}