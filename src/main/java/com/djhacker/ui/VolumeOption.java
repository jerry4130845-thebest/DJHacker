package com.djhacker.ui;

import com.djhacker.config.ClientConfig;
import net.minecraft.client.OptionInstance;

/** Multiple views, one ClientConfig.VOLUME DoubleValue. No second persistent volume. */
public interface VolumeOption {
    OptionInstance<Double> create(ClientConfig.Access sharedSettings);
    static VolumeOption shared() {
        return access -> new OptionInstance<>("djhacker.option.volume", OptionInstance.noTooltip(),
                (caption, value) -> net.minecraft.network.chat.Component.translatable("djhacker.option.volume_percent", Math.round(value * 100)),
                OptionInstance.UnitDouble.INSTANCE, access.snapshot().volume(), value -> {
                    if (!access.loaded()) return;
                    var s = access.snapshot();
                    access.update(new ClientConfig.Settings(s.enabled(), value, s.aliases(), s.fullDistance(),
                            s.silentDistance(), s.fadeInSeconds(), s.fadeOutSeconds()));
                });
    }
}
