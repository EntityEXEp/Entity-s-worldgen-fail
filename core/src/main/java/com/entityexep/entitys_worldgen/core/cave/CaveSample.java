package com.entityexep.entitys_worldgen.core.cave;

/**
 * Mutable reusable 3D cave query output avoiding allocations in chunk generation loops.
 * Positive {@code density} values represent carved void space; slightly negative values
 * inside the SDF wall band retain {@code type} when {@code nearVoid} is true so floors,
 * ceilings, pillars, and vertical walls all receive seamless 360-degree strata shells.
 */
public final class CaveSample {

    public static final byte FILL_SOLID = 0;
    public static final byte FILL_AIR = 1;
    public static final byte FILL_WATER = 2;
    public static final byte FILL_LAVA = 3;

    public float density;
    public CaveType type = CaveType.NONE;
    public byte fillKind = FILL_SOLID;
    public boolean nearVoid;

    public boolean isCarved() {
        return fillKind != FILL_SOLID;
    }

    public void setSolid() {
        this.density = -0.55f;
        this.type = CaveType.NONE;
        this.fillKind = FILL_SOLID;
        this.nearVoid = false;
    }

    public void setShell(float density, CaveType type) {
        this.density = density;
        this.type = type;
        this.fillKind = FILL_SOLID;
        this.nearVoid = type != CaveType.NONE;
    }

    public void set(float density, CaveType type, byte fillKind) {
        this.density = density;
        this.type = type;
        this.fillKind = fillKind;
        this.nearVoid = true;
    }
}