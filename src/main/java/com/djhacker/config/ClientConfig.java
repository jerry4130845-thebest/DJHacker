package com.djhacker.config;

import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;

/** B contract: spec/defaults only. C owns validation, lifecycle and persistence. */
public final class ClientConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();
    public static final ModConfigSpec.BooleanValue ENABLED = BUILDER.define("enabled", true);
    // Sole persistent volume value; UI views must share this field.
    public static final ModConfigSpec.DoubleValue VOLUME = BUILDER.defineInRange("volume", 0.8, 0.0, 1.0);
    public static final ModConfigSpec.ConfigValue<List<? extends String>> ALIASES = BUILDER
            .defineListAllowEmpty("aliases", List.of("report", "jvbao", "jb"), () -> "report", v -> v instanceof String);
    public static final ModConfigSpec.DoubleValue FULL_DISTANCE = BUILDER.defineInRange("fullDistance", 8.0, 0.0, Double.MAX_VALUE);
    public static final ModConfigSpec.DoubleValue SILENT_DISTANCE = BUILDER.defineInRange("silentDistance", 32.0, 0.0, Double.MAX_VALUE);
    public static final ModConfigSpec.DoubleValue FADE_IN_SECONDS = BUILDER.defineInRange("fadeInSeconds", 0.4, 0.0, Double.MAX_VALUE);
    public static final ModConfigSpec.DoubleValue FADE_OUT_SECONDS = BUILDER.defineInRange("fadeOutSeconds", 1.0, 0.0, Double.MAX_VALUE);
    public static final ModConfigSpec SPEC = BUILDER.build();
    public static final Settings DEFAULTS = new Settings(true, 0.8, List.of("report", "jvbao", "jb"), 8.0, 32.0, 0.4, 1.0);

    public record Settings(boolean enabled, double volume, List<String> aliases, double fullDistance,
                           double silentDistance, double fadeInSeconds, double fadeOutSeconds) {
        public Settings { aliases = List.copyOf(aliases); }
    }
    public enum SaveState { CLEAN, PENDING, FAILED }
    public interface Access {
        Settings snapshot();
        boolean loaded();
        SaveState saveState();
        void update(Settings candidate);
        void flush();
    }
    public static boolean valid(Settings s) {
        return s != null && Double.isFinite(s.volume()) && s.volume() >= 0 && s.volume() <= 1
                && Double.isFinite(s.fullDistance()) && s.fullDistance() >= 0
                && Double.isFinite(s.silentDistance()) && s.silentDistance() > s.fullDistance()
                && Double.isFinite(s.fadeInSeconds()) && s.fadeInSeconds() >= 0
                && Double.isFinite(s.fadeOutSeconds()) && s.fadeOutSeconds() >= 0
                && com.djhacker.core.AliasRules.standard().normalize(s.aliases()).valid();
    }
    /** Constructor does not touch ConfigValue.get. Event callbacks only publish immutable data. */
    public static final class Live implements Access {
        private volatile Settings current = DEFAULTS;
        private volatile boolean loaded, invalidExternal;
        private volatile SaveState state = SaveState.CLEAN;
        private long deadline;
        public synchronized void publishLoaded() {
            if (!SPEC.isLoaded()) { unload(); return; }
            try {
                Settings next = new Settings(ENABLED.get(), VOLUME.get(), List.copyOf(ALIASES.get()),
                        FULL_DISTANCE.get(), SILENT_DISTANCE.get(), FADE_IN_SECONDS.get(), FADE_OUT_SECONDS.get());
                invalidExternal = !valid(next);
                current = invalidExternal ? DEFAULTS : normalized(next);
                loaded = true;
            } catch (RuntimeException ex) { current = DEFAULTS; invalidExternal = true; loaded = SPEC.isLoaded(); }
            // Never save here: LoadedConfig.save synchronously posts Reloading on this thread.
        }
        public synchronized void unload() { loaded = false; current = DEFAULTS; }
        @Override public Settings snapshot() { return current; }
        @Override public boolean loaded() { return loaded; }
        @Override public SaveState saveState() { return state; }
        public boolean invalidExternal() { return invalidExternal; }
        public static Settings normalized(Settings s) {
            return new Settings(s.enabled(), s.volume(), com.djhacker.core.AliasRules.standard().normalize(s.aliases()).aliases(),
                    s.fullDistance(), s.silentDistance(), s.fadeInSeconds(), s.fadeOutSeconds());
        }
        @Override public synchronized void update(Settings candidate) {
            if (!loaded || !SPEC.isLoaded()) throw new IllegalStateException("Configuration not loaded");
            if (!valid(candidate)) throw new IllegalArgumentException("Invalid configuration");
            Settings s = normalized(candidate);
            ENABLED.set(s.enabled()); VOLUME.set(s.volume()); ALIASES.set(s.aliases());
            FULL_DISTANCE.set(s.fullDistance()); SILENT_DISTANCE.set(s.silentDistance());
            FADE_IN_SECONDS.set(s.fadeInSeconds()); FADE_OUT_SECONDS.set(s.fadeOutSeconds());
            current = s; invalidExternal = false; state = SaveState.PENDING;
            deadline = System.nanoTime() + 300_000_000L;
        }
        public void tick() { if (state == SaveState.PENDING && System.nanoTime() - deadline >= 0) flush(); }
        @Override public synchronized void flush() {
            if (state == SaveState.CLEAN) return;
            if (!loaded || !SPEC.isLoaded()) { state = SaveState.FAILED; return; }
            try { SPEC.save(); state = SaveState.CLEAN; }
            catch (RuntimeException ex) { state = SaveState.FAILED; }
        }
    }
    private ClientConfig() {}
}
