package com.entityexep.entitys_worldgen.worldgen.biome;

import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.macro.MacroSample;
import com.entityexep.entitys_worldgen.core.macro.MacroTerrainSampler;
import com.entityexep.entitys_worldgen.core.sampler.WorldTerrainSampler;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

import java.util.stream.Stream;

/**
 * Custom quart-resolution BiomeSource driven by {@link WorldTerrainSampler}.
 * Phase 3 binds BiomeId values to configurable vanilla Biome holders via JSON codec
 * for immediate structure, mob, grass-color, and LOD compatibility.
 */
public final class EwgBiomeSource extends BiomeSource {

    public static final MapCodec<EwgBiomeSource> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Biome.CODEC.fieldOf("ocean_trench").forGetter(s -> s.oceanTrench),
            Biome.CODEC.fieldOf("deep_ocean").forGetter(s -> s.deepOcean),
            Biome.CODEC.fieldOf("ocean_shelf").forGetter(s -> s.oceanShelf),
            Biome.CODEC.fieldOf("coral_reef_shallows").forGetter(s -> s.coralReefShallows),
            Biome.CODEC.fieldOf("temperate_meadow_valley").forGetter(s -> s.temperateMeadowValley),
            Biome.CODEC.fieldOf("ancient_pine_forest").forGetter(s -> s.ancientPineForest),
            Biome.CODEC.fieldOf("karst_highlands").forGetter(s -> s.karstHighlands),
            Biome.CODEC.fieldOf("volcanic_caldera").forGetter(s -> s.volcanicCaldera),
            Biome.CODEC.fieldOf("alpine_peaks").forGetter(s -> s.alpinePeaks),
            Biome.CODEC.fieldOf("glacial_peaks").forGetter(s -> s.glacialPeaks),
            Biome.CODEC.fieldOf("prismatic_crystal_hollow").forGetter(s -> s.prismaticCrystalHollow)
    ).apply(instance, EwgBiomeSource::new));

    // Tiny (~600 byte) per-thread scratch workspace eliminates thousands of GC allocations per chunk.
    private static final ThreadLocal<MacroTerrainSampler.Scratch> MACRO_SCRATCH =
            ThreadLocal.withInitial(MacroTerrainSampler.Scratch::new);

    private final Holder<Biome> oceanTrench;
    private final Holder<Biome> deepOcean;
    private final Holder<Biome> oceanShelf;
    private final Holder<Biome> coralReefShallows;
    private final Holder<Biome> temperateMeadowValley;
    private final Holder<Biome> ancientPineForest;
    private final Holder<Biome> karstHighlands;
    private final Holder<Biome> volcanicCaldera;
    private final Holder<Biome> alpinePeaks;
    private final Holder<Biome> glacialPeaks;
    private final Holder<Biome> prismaticCrystalHollow;

    private volatile WorldTerrainSampler sampler;

    @SuppressWarnings("java:S107")
    public EwgBiomeSource(
            Holder<Biome> oceanTrench,
            Holder<Biome> deepOcean,
            Holder<Biome> oceanShelf,
            Holder<Biome> coralReefShallows,
            Holder<Biome> temperateMeadowValley,
            Holder<Biome> ancientPineForest,
            Holder<Biome> karstHighlands,
            Holder<Biome> volcanicCaldera,
            Holder<Biome> alpinePeaks,
            Holder<Biome> glacialPeaks,
            Holder<Biome> prismaticCrystalHollow
    ) {
        this.oceanTrench = oceanTrench;
        this.deepOcean = deepOcean;
        this.oceanShelf = oceanShelf;
        this.coralReefShallows = coralReefShallows;
        this.temperateMeadowValley = temperateMeadowValley;
        this.ancientPineForest = ancientPineForest;
        this.karstHighlands = karstHighlands;
        this.volcanicCaldera = volcanicCaldera;
        this.alpinePeaks = alpinePeaks;
        this.glacialPeaks = glacialPeaks;
        this.prismaticCrystalHollow = prismaticCrystalHollow;
    }

    /**
     * Attached from EwgChunkGenerator#createState once the real world seed is known.
     */
    public void attachSampler(WorldTerrainSampler sampler) {
        this.sampler = sampler;
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Stream.of(
                oceanTrench,
                deepOcean,
                oceanShelf,
                coralReefShallows,
                temperateMeadowValley,
                ancientPineForest,
                karstHighlands,
                volcanicCaldera,
                alpinePeaks,
                glacialPeaks,
                prismaticCrystalHollow
        );
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ, Climate.Sampler climateSampler) {
        WorldTerrainSampler active = this.sampler;
        if (active == null) {
            return temperateMeadowValley;
        }
        int blockX = QuartPos.toBlock(quartX);
        int blockZ = QuartPos.toBlock(quartZ);
        MacroSample sample = active.sampleMacro(blockX, blockZ, MACRO_SCRATCH.get());
        return resolveHolder(sample.biome());
    }

    public Holder<Biome> resolveHolder(BiomeId biomeId) {
        return switch (biomeId) {
            case OCEAN_TRENCH -> oceanTrench;
            case DEEP_OCEAN -> deepOcean;
            case OCEAN_SHELF -> oceanShelf;
            case CORAL_REEF_SHALLOWS -> coralReefShallows;
            case TEMPERATE_MEADOW_VALLEY -> temperateMeadowValley;
            case ANCIENT_PINE_FOREST -> ancientPineForest;
            case KARST_HIGHLANDS -> karstHighlands;
            case VOLCANIC_CALDERA -> volcanicCaldera;
            case ALPINE_PEAKS -> alpinePeaks;
            case GLACIAL_PEAKS -> glacialPeaks;
            case PRISMATIC_CRYSTAL_HOLLOW -> prismaticCrystalHollow;
        };
    }
}