package com.entityexep.entitys_worldgen.worldgen;

import com.entityexep.entitys_worldgen.EntitysWorldgen;
import com.entityexep.entitys_worldgen.worldgen.biome.EwgBiomeSource;
import com.entityexep.entitys_worldgen.worldgen.generator.EwgChunkGenerator;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers custom worldgen codecs using Minecraft 1.21.1 built-in codec registries.
 */
public final class EwgRegistries {

    public static final DeferredRegister<MapCodec<? extends ChunkGenerator>> CHUNK_GENERATORS =
            DeferredRegister.create(BuiltInRegistries.CHUNK_GENERATOR, EntitysWorldgen.MODID);

    public static final DeferredRegister<MapCodec<? extends BiomeSource>> BIOME_SOURCES =
            DeferredRegister.create(BuiltInRegistries.BIOME_SOURCE, EntitysWorldgen.MODID);

    public static final DeferredHolder<MapCodec<? extends ChunkGenerator>, MapCodec<EwgChunkGenerator>> EWG_CHUNK_GENERATOR =
            CHUNK_GENERATORS.register("overworld", () -> EwgChunkGenerator.CODEC);

    public static final DeferredHolder<MapCodec<? extends BiomeSource>, MapCodec<EwgBiomeSource>> EWG_BIOME_SOURCE =
            BIOME_SOURCES.register("overworld", () -> EwgBiomeSource.CODEC);

    private EwgRegistries() {
    }

    public static void register(IEventBus modEventBus) {
        CHUNK_GENERATORS.register(modEventBus);
        BIOME_SOURCES.register(modEventBus);
    }
}