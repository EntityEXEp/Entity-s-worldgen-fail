package com.entityexep.entitys_worldgen;

import com.entityexep.entitys_worldgen.worldgen.EwgRegistries;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

@Mod(EntitysWorldgen.MODID)
public class EntitysWorldgen {

    public static final String MODID = "entitys_worldgen";
    public static final Logger LOGGER = LogUtils.getLogger();

    public EntitysWorldgen(IEventBus modEventBus, ModContainer modContainer) {
        EwgRegistries.register(modEventBus);
        LOGGER.info("Entity's Worldgen initialized.");
    }
}