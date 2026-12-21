package com.entityexep.entitys_worldgen.core.api;

import java.util.Objects;

/**
 * Immutable terrain generation parameters for a world preset.
 * Kept strictly free of runtime settings (such as cache RAM limits) and Minecraft types.
 */
public record WorldPresetConfig(
        String id,
        HeightRange heightRange,
        ModuleToggles modules,
        double continentScaleBlocks,
        double mountainScaleBlocks,
        double landFraction,
        double oceanDepthScale,
        double mountainHeightScale,
        double ridgeSharpness,
        double domainWarpBlocks,
        double temperatureScaleBlocks,
        double moistureScaleBlocks,
        double erosionStrength,
        double riverFrequency,
        double fantasyRarity
) {
    public WorldPresetConfig {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(heightRange, "heightRange must not be null");
        Objects.requireNonNull(modules, "modules must not be null");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        requirePositive(continentScaleBlocks, "continentScaleBlocks");
        requirePositive(mountainScaleBlocks, "mountainScaleBlocks");
        requireRange(landFraction, 0.05, 0.90, "landFraction");
        requireRange(oceanDepthScale, 0.25, 2.50, "oceanDepthScale");
        requireRange(mountainHeightScale, 0.25, 2.50, "mountainHeightScale");
        requireRange(ridgeSharpness, 0.50, 3.00, "ridgeSharpness");
        requireRange(domainWarpBlocks, 0.0, 2048.0, "domainWarpBlocks");
        requirePositive(temperatureScaleBlocks, "temperatureScaleBlocks");
        requirePositive(moistureScaleBlocks, "moistureScaleBlocks");
        requireRange(erosionStrength, 0.0, 2.0, "erosionStrength");
        requireRange(riverFrequency, 0.0, 2.0, "riverFrequency");
        requireRange(fantasyRarity, 0.0, 1.0, "fantasyRarity");
    }

    private static void requirePositive(double value, String name) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(name + " must be finite and > 0, got " + value);
        }
    }

    private static void requireRange(double value, double min, double max, String name) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(name + " must be in [" + min + ", " + max + "], got " + value);
        }
    }

    /**
     * Default v1.0.0 preset: balanced continents, dramatic ranges, deep oceans, and rare fantasy.
     */
    public static WorldPresetConfig balancedContinents() {
        return new WorldPresetConfig(
                "balanced_continents",
                HeightRange.extendedDefault(),
                ModuleToggles.allEnabled(),
                2600.0,
                950.0,
                0.50,
                1.00,
                1.00,
                1.45,
                260.0,
                2800.0,
                2400.0,
                1.00,
                1.00,
                0.08
        );
    }

    /**
     * Naturalistic world with all fantasy anomalies disabled.
     */
    public static WorldPresetConfig pureRealism() {
        return new WorldPresetConfig(
                "pure_realism",
                HeightRange.extendedDefault(),
                ModuleToggles.pureRealism(),
                2800.0,
                1000.0,
                0.50,
                1.05,
                0.95,
                1.40,
                250.0,
                2900.0,
                2500.0,
                1.05,
                1.00,
                0.0
        );
    }

    /**
     * Smaller fragmented landmasses, broad reef shelves, and deep oceanic trenches.
     */
    public static WorldPresetConfig archipelago() {
        return new WorldPresetConfig(
                "archipelago",
                HeightRange.extendedDefault(),
                ModuleToggles.allEnabled(),
                1350.0,
                620.0,
                0.28,
                1.30,
                0.85,
                1.55,
                190.0,
                2400.0,
                2100.0,
                0.90,
                0.75,
                0.10
        );
    }

    /**
     * High-relief mountain chains, steep ridges, deep valleys, and dramatic waterfalls.
     */
    public static WorldPresetConfig alpineExtremes() {
        return new WorldPresetConfig(
                "alpine_extremes",
                HeightRange.extendedDefault(),
                ModuleToggles.allEnabled(),
                2400.0,
                780.0,
                0.58,
                1.00,
                1.38,
                1.75,
                300.0,
                2500.0,
                2300.0,
                1.20,
                1.15,
                0.08
        );
    }

    /**
     * Lower-height preset (-64..319) for weaker servers and maximum vanilla-height mod compatibility.
     */
    public static WorldPresetConfig vanillaHeightLite() {
        return new WorldPresetConfig(
                "vanilla_height_lite",
                HeightRange.vanillaLite(),
                ModuleToggles.allEnabled(),
                2100.0,
                780.0,
                0.50,
                0.75,
                0.62,
                1.35,
                210.0,
                2400.0,
                2100.0,
                0.90,
                0.95,
                0.07
        );
    }

    public static WorldPresetConfig byId(String id) {
        return switch (id) {
            case "balanced_continents" -> balancedContinents();
            case "pure_realism" -> pureRealism();
            case "archipelago" -> archipelago();
            case "alpine_extremes" -> alpineExtremes();
            case "vanilla_height_lite" -> vanillaHeightLite();
            default -> throw new IllegalArgumentException("Unknown built-in preset id: " + id);
        };
    }
}