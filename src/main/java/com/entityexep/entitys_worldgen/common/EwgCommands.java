package com.entityexep.entitys_worldgen.common;

import com.entityexep.entitys_worldgen.EntitysWorldgen;
import com.entityexep.entitys_worldgen.core.sampler.SurfaceColumn;
import com.entityexep.entitys_worldgen.core.sampler.WorldTerrainSampler;
import com.entityexep.entitys_worldgen.core.tile.BoundedTileCache;
import com.entityexep.entitys_worldgen.worldgen.generator.EwgChunkGenerator;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.Locale;

/**
 * Registers the /ewg diagnostic command with split hot-chunk vs cold-tile telemetry.
 */
@EventBusSubscriber(modid = EntitysWorldgen.MODID)
public final class EwgCommands {

    private EwgCommands() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("ewg")
                        .then(Commands.literal("info").executes(EwgCommands::executeInfo))
        );
    }

    private static int executeInfo(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        if (!(level.getChunkSource().getGenerator() instanceof EwgChunkGenerator generator)) {
            source.sendFailure(Component.translatable("command.entitys_worldgen.not_ewg_world"));
            return 0;
        }
        WorldTerrainSampler sampler = generator.activeSampler();
        if (sampler == null) {
            source.sendFailure(Component.translatable("command.entitys_worldgen.not_initialized"));
            return 0;
        }

        BlockPos pos = BlockPos.containing(source.getPosition());
        SurfaceColumn col = new SurfaceColumn();
        sampler.sampleColumn(pos.getX(), pos.getZ(), new WorldTerrainSampler.Scratch(), col);
        BoundedTileCache<?> cache = sampler.tileProvider().cache();
        double usedMb = cache.currentBytes() / (1024.0 * 1024.0);
        double maxMb = cache.maxBytes() / (1024.0 * 1024.0);

        String message = String.format(Locale.ROOT,
                "EWG [%s] @ (%d, %d) | biome=%s | rock=%s (k=%.2f g=%.2f s=%.2f b=%.2f) | "
                        + "baseY=%.1f surfY=%.1f waterY=%.1f | cont=%.2f belt=%.2f geo=%.2f | Q=%.0f | "
                        + "chunks=%d | hot=%d (last=%.2fms avg=%.2fms) | coldTile=%d (avg=%.1fms) | "
                        + "cache=%.2f/%.0fMB (tiles=%d hits=%d misses=%d evict=%d)",
                generator.presetId(), pos.getX(), pos.getZ(), col.biome, col.rockProvince,
                col.karstWeight, col.graniteWeight, col.sedimentaryWeight, col.basaltWeight,
                col.baseHeight, col.surfaceHeight, col.waterSurface,
                col.continentalness, col.mountainBelt, col.geothermalHeat, col.flowFlux,
                generator.generatedChunkCount(),
                generator.hotChunkCount(), generator.lastHotChunkMs(), generator.averageHotChunkMs(),
                generator.coldTileChunkCount(), generator.averageColdTileChunkMs(),
                usedMb, maxMb, cache.entryCount(), cache.hits(), cache.misses(), cache.evictions()
        );
        source.sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }
}