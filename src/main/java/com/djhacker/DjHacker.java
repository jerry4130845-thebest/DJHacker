package com.djhacker;

import com.djhacker.client.ClientRuntime;
import com.djhacker.config.ClientConfig;
import com.djhacker.ui.DjHackerScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/** Client-only composition root. No game/config values are read by its constructor. */
@Mod(value = DjHacker.MOD_ID, dist = Dist.CLIENT)
public final class DjHacker {
    public static final String MOD_ID = "djhacker";
    public static final String NAME = "DJHacker";
    public static final String SOUND_PATH = "big_brother";
    private final ClientRuntime runtime;

    public DjHacker(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, ClientConfig.SPEC);
        runtime = new ClientRuntime();
        modBus.addListener(runtime::onSoundEngineLoad);
        NeoForge.EVENT_BUS.register(runtime);
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (ignored, parent) -> new DjHackerScreen(parent, runtime));
        modBus.addListener(runtime::onConfigLoading);
        modBus.addListener(runtime::onConfigReloading);
        modBus.addListener(runtime::onConfigUnloading);
    }
}
