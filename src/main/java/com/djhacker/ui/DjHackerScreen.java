package com.djhacker.ui;

import com.djhacker.client.ClientRuntime;
import com.djhacker.config.ClientConfig;
import java.util.Arrays;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.network.chat.Component;

/** Independent, paged settings view; draft strings survive re-init and resize. */
public final class DjHackerScreen extends Screen {
    public static final String SIGNATURE_TEXT = "Made by ChatGPT 6.1 sol ❤";
    public static final String SIGNATURE_URL = "https://openai.com/index/introducing-gpt-6-1-sol";
    /** Shared existing bottom row: reserve Done space; native buttons scroll narrow labels. */
    public record BottomRow(int doneWidth, int signatureOffset, int signatureWidth) {}
    public static BottomRow bottomRow(int span, int textWidth) {
        int reserve = Math.min(40, Math.max(1, (span - 4) / 3));
        int signatureWidth = Math.max(1, Math.min(textWidth + 12, span - 4 - reserve));
        int doneWidth = Math.max(1, span - 4 - signatureWidth);
        return new BottomRow(doneWidth, doneWidth + 4, signatureWidth);
    }
    public enum Page { SETTINGS, REPORTS }
    private final Screen parent;
    private final ClientRuntime runtime;
    private final Draft draft;
    private int section;
    private String message = "djhacker.config.apply_hint";
    private int left, span;
    public static final class Draft {
        public String aliases, inner, outer, fadeIn, fadeOut;
        public Draft(ClientConfig.Settings s) {
            aliases = String.join(",", s.aliases()); inner = Double.toString(s.fullDistance());
            outer = Double.toString(s.silentDistance()); fadeIn = Double.toString(s.fadeInSeconds()); fadeOut = Double.toString(s.fadeOutSeconds());
        }
        public ClientConfig.Settings candidate(ClientConfig.Settings live) {
            return new ClientConfig.Settings(live.enabled(), live.volume(), Arrays.asList(aliases.split(",", -1)),
                    Double.parseDouble(inner.strip()), Double.parseDouble(outer.strip()),
                    Double.parseDouble(fadeIn.strip()), Double.parseDouble(fadeOut.strip()));
        }
    }
    public DjHackerScreen(Screen parent, ClientRuntime runtime) {
        super(t("djhacker.screen.settings")); this.parent = parent; this.runtime = runtime; draft = new Draft(runtime.config().snapshot());
    }
    private static Component t(String key, Object... args) { return Component.translatable(key, args); }
    private Button button(String key, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(t(key), ignored -> action.run()).bounds(x, y, w, 20).build());
    }
    @Override protected void init() {
        span = Math.min(360, width - 20); left = (width - span) / 2;
        int tab = (span - 8) / 3;
        for (int i = 0; i < 3; i++) { int selected = i;
            button(new String[]{"djhacker.tab.basic", "djhacker.tab.range", "djhacker.tab.status"}[i], left + i * (tab + 4), 34, tab,
                    () -> { section = selected; rebuildWidgets(); });
        }
        if (section == 0) {
            var s = runtime.config().snapshot();
            Button enabled = addRenderableWidget(Button.builder(t("djhacker.option.enabled", t(s.enabled() ? "djhacker.on" : "djhacker.off")), b -> {
                var old = runtime.config().snapshot();
                try { runtime.config().update(new ClientConfig.Settings(!old.enabled(), old.volume(), old.aliases(), old.fullDistance(), old.silentDistance(), old.fadeInSeconds(), old.fadeOutSeconds())); rebuildWidgets(); }
                catch (IllegalStateException ex) { message = "djhacker.config.not_loaded"; }
            }).bounds(left, 64, span, 20).build());
            enabled.active = runtime.config().loaded();
            var volume = addRenderableWidget(VolumeOption.shared().create(runtime.config()).createButton(minecraft.options, left, 88, span));
            volume.active = runtime.config().loaded();
            field("djhacker.option.aliases", draft.aliases, left, 122, span, 2048, value -> draft.aliases = value);
        } else if (section == 1) {
            int x = left + span / 2;
            field("djhacker.option.inner", draft.inner, x, 64, span / 2, 64, value -> draft.inner = value);
            field("djhacker.option.outer", draft.outer, x, 88, span / 2, 64, value -> draft.outer = value);
            field("djhacker.option.fade_in", draft.fadeIn, x, 112, span / 2, 64, value -> draft.fadeIn = value);
            field("djhacker.option.fade_out", draft.fadeOut, x, 136, span / 2, 64, value -> draft.fadeOut = value);
        } else {
            button("djhacker.audio.retry", left, 138, (span - 4) / 2, runtime::retryAudio);
            button("djhacker.store.retry", left + (span + 4) / 2, 138, (span - 4) / 2, runtime::retryStore);
        }
        button("djhacker.apply", left, height - 50, (span - 4) / 2, this::apply);
        button("djhacker.screen.reports", left + (span + 4) / 2, height - 50, (span - 4) / 2,
                () -> { runtime.config().flush(); minecraft.setScreen(new ReportsScreen.Roster(this, runtime)); });
        BottomRow bottom = bottomRow(span, font.width(SIGNATURE_TEXT));
        button("gui.done", left, height - 26, bottom.doneWidth(), this::onClose);
        addRenderableWidget(Button.builder(Component.literal(SIGNATURE_TEXT), ConfirmLinkScreen.confirmLink(this, SIGNATURE_URL, false))
                .bounds(left + bottom.signatureOffset(), height - 26, bottom.signatureWidth(), 20).build());
    }
    private void field(String key, String value, int x, int y, int w, int max, Consumer<String> responder) {
        EditBox field = new EditBox(font, x, y, w, 20, t(key));
        field.setMaxLength(max); field.setValue(value); field.setResponder(responder); addRenderableWidget(field);
    }
    private void apply() {
        try {
            var candidate = draft.candidate(runtime.config().snapshot());
            if (!ClientConfig.valid(candidate)) { message = "djhacker.config.invalid"; return; }
            runtime.config().update(candidate); runtime.configureAliases(); message = "djhacker.config.applied";
        } catch (IllegalArgumentException ex) { message = "djhacker.config.invalid"; }
        catch (IllegalStateException ex) { message = "djhacker.config.not_loaded"; }
    }
    @Override public void render(GuiGraphics g, int mx, int my, float dt) {
        super.render(g, mx, my, dt);
        g.drawCenteredString(font, title, width / 2, 14, 0xffffff);
        if (section == 0) {
            g.drawString(font, t("djhacker.option.aliases"), left, 110, 0xffffff);
            g.drawWordWrap(font, t("djhacker.alias.reconnect"), left, 146, span, 0xaaaaaa);
        } else if (section == 1) {
            String[] labels = {"djhacker.option.inner", "djhacker.option.outer", "djhacker.option.fade_in", "djhacker.option.fade_out"};
            for (int i = 0; i < labels.length; i++) g.drawString(font, t(labels[i]), left, 70 + 24 * i, 0xffffff);
        } else {
            g.drawString(font, t(runtime.config().loaded() ? "djhacker.config.loaded" : "djhacker.config.not_loaded"), left, 64, 0xffffff);
            g.drawString(font, t("djhacker.config.state", t("djhacker.config." + runtime.config().saveState().name().toLowerCase(java.util.Locale.ROOT))), left, 78, 0xffffff);
            g.drawString(font, t("djhacker.audio.state", t("djhacker.audio." + runtime.audioState().name().toLowerCase(java.util.Locale.ROOT))), left, 92, 0xffffff);
            g.drawWordWrap(font, t(runtime.storeStatus().messageKey()), left, 106, span, 0xffcc66);
        }
        Component footer = section == 2 && runtime.config().invalidExternal() ? t("djhacker.config.invalid_external")
                : section == 2 && runtime.persistenceWarning().isPresent() ? t(runtime.persistenceWarning().get().translationKey()) : t(message);
        g.drawWordWrap(font, footer, left, height - 76, span, 0xffff88);
    }
    @Override public void removed() { runtime.config().flush(); }
    @Override public void onClose() { runtime.config().flush(); minecraft.setScreen(parent); }
}
