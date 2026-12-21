package com.entityexep.entitys_worldgen;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;

@Mod(EntitysWorldgen.MODID)
public class EntitysWorldgen {
    public static final String MODID = "entitys_worldgen";
    public static final Logger LOGGER = LogUtils.getLogger();

    public EntitysWorldgen(IEventBus modEventBus, ModContainer modContainer) {
    }
}
