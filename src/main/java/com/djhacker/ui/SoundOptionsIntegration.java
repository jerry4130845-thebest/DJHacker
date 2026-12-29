package com.djhacker.ui;

import net.neoforged.neoforge.client.event.ScreenEvent;

/** C registers Init.Post/Closing on main bus exactly once. */
public interface SoundOptionsIntegration {
    void initialized(ScreenEvent.Init.Post event);
    void closing(ScreenEvent.Closing event);
    static SoundOptionsIntegration create(com.djhacker.config.ClientConfig.Access access) {
        return new SoundOptionsIntegration() {
            private final java.util.List<java.lang.ref.WeakReference<net.minecraft.client.gui.components.OptionsList>> inserted = new java.util.ArrayList<>();
            @Override public void initialized(ScreenEvent.Init.Post event) {
                if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.options.SoundOptionsScreen)) return;
                inserted.removeIf(ref -> ref.get() == null);
                for (var listener : event.getListenersList()) if (listener instanceof net.minecraft.client.gui.components.OptionsList list) {
                    if (inserted.stream().anyMatch(ref -> ref.get() == list)) return;
                    list.addBig(VolumeOption.shared().create(access));
                    inserted.add(new java.lang.ref.WeakReference<>(list)); return;
                }
            }
            @Override public void closing(ScreenEvent.Closing event) {
                if (event.getScreen() instanceof net.minecraft.client.gui.screens.options.SoundOptionsScreen) access.flush();
            }
        };
    }
}
