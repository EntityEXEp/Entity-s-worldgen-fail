package com.entityexep.entitys_worldgen.core.api;

/**
 * Modular feature switches shared by world presets, JSON configs, and the customization GUI.
 */
public record ModuleToggles(
        boolean erosionEnabled,
        boolean hydrologyEnabled,
        boolean cavesEnabled,
        boolean undergroundRiversEnabled,
        boolean proceduralForestsEnabled,
        boolean fantasyEnabled,
        boolean floatingIslesEnabled,
        boolean crystalBiomesEnabled
) {
    public static ModuleToggles allEnabled() {
        return new ModuleToggles(true, true, true, true, true, true, true, true);
    }

    public static ModuleToggles pureRealism() {
        return new ModuleToggles(true, true, true, true, true, false, false, false);
    }

    public boolean anyFloatingIsles() {
        return fantasyEnabled && floatingIslesEnabled;
    }

    public boolean anyCrystalBiomes() {
        return fantasyEnabled && crystalBiomesEnabled;
    }
}