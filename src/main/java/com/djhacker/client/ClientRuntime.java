package com.djhacker.client;

import com.djhacker.audio.*;
import com.djhacker.command.ClientCommands;
import com.djhacker.config.ClientConfig;
import com.djhacker.core.*;
import com.djhacker.storage.ReportStore;
import com.djhacker.ui.SoundOptionsIntegration;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.event.sound.SoundEngineLoadEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

/** One composition instance owns settings, context, book, writer and one audio controller. */
public final class ClientRuntime {
    public record Session(Object connectionIdentity, Optional<ScopeKey> scope, List<String> activeAliases) {
        public Session { activeAliases = List.copyOf(activeAliases); }
    }
    public interface View {
        ClientConfig.Settings settings(); Optional<ScopeKey> currentScope();
        List<String> activeSessionAliases(); void flushConfiguration();
    }
    private final ClientConfig.Live config = new ClientConfig.Live();
    private final AliasRules.SessionAliases aliases = new AliasRules.SessionAliases();
    private final ReportStore.Atomic store = ReportStore.open(FMLPaths.CONFIGDIR.get().resolve("djhacker-reports.json"));
    private final ReportBook book = ReportBook.from(store.load().snapshot());
    private final AtomicReference<ReportService.Context> context = new AtomicReference<>(emptyContext());
    private final ReportService.Local service = ReportService.create(book, store, context::get);
    private final ClientProfiles profiles = ClientProfiles.live();
    private final ClientCommands.LocalSuggestions localSuggestions = ClientCommands.localSuggestions(ClientProfiles::completionCandidates);
    private final ClientScopeResolver scopes = ClientScopeResolver.live();
    private final ClientCommands commands = ClientCommands.create(this, aliases);
    private final AtomicLong engineGeneration = new AtomicLong();
    private final ClientAudioController.Owned<DjSoundInstance> audio;
    private final SoundOptionsIntegration soundOptions = SoundOptionsIntegration.create(config);
    private Object connectionIdentity, levelIdentity;
    private boolean closed, warnedConfig;
    private String lastStoreNotice = "";
    private ClientConfig.Settings lastSettings;
    public ClientRuntime() {
        audio = ClientAudioController.create(new ClientAudioController.Engine<DjSoundInstance>() {
            public DjSoundInstance create(long id) { return new DjSoundInstance(id, audioGeneration(), ClientRuntime.this::mediaFailure); }
            public void play(DjSoundInstance sound) { Minecraft.getInstance().getSoundManager().play(sound); }
            public void stop(DjSoundInstance sound) { sound.stopOwnedInstance(); Minecraft.getInstance().getSoundManager().stop(sound); }
            public void volume(DjSoundInstance sound, float value) { sound.setControlledVolume(value); }
            public boolean active(DjSoundInstance sound) { return Minecraft.getInstance().getSoundManager().isActive(sound); }
        });
    }
    private long audioGeneration() { return audio.engineGeneration(); }
    private void mediaFailure(ClientAudioController.Failure failure) { audio.publishFailure(failure); }
    private static ReportService.Context emptyContext() { return new ReportService.Context(Optional.empty(), Optional.empty(), List.of(), Instant.now()); }
    public ClientConfig.Live config() { return config; }
    public ReportBook.Snapshot reports() { return book.snapshot(); }
    public ReportStore.Status storeStatus() { return store.status(); }
    public Optional<ScopeKey> currentScope() { return context.get().scope(); }
    public List<String> activeSessionAliases() { return aliases.active(); }
    public ProximityModel.State audioState() { return audio.state(); }
    public Optional<ReportService.Feedback> persistenceWarning() { return service.persistenceWarning(); }
    public void retryAudio() { audio.retry(); }
    public void retryStore() { store.retry(); }
    public void configureAliases() {
        ClientConfig.Settings next = config.snapshot();
        if (lastSettings != next) { aliases.configure(next.aliases()); lastSettings = next; }
    }
    public void onConfigLoading(ModConfigEvent.Loading event) { if (event.getConfig().getSpec() == ClientConfig.SPEC) config.publishLoaded(); }
    public void onConfigReloading(ModConfigEvent.Reloading event) { if (event.getConfig().getSpec() == ClientConfig.SPEC) config.publishLoaded(); }
    public void onConfigUnloading(ModConfigEvent.Unloading event) { if (event.getConfig().getSpec() == ClientConfig.SPEC) config.unload(); }
    public void onSoundEngineLoad(SoundEngineLoadEvent event) { engineGeneration.incrementAndGet(); }
    @SubscribeEvent public void onRegister(RegisterClientCommandsEvent event) { commands.register(event); }
    private void installPrivacy() {
        configureAliases();
        ClientCommands.installIfNotWrapped(aliases.forRegistration(), localSuggestions);
    }
    private void chatPre(ScreenEvent event) { if (event.getScreen() instanceof ChatScreen) installPrivacy(); }
    @SubscribeEvent public void onInitPre(ScreenEvent.Init.Pre event) { chatPre(event); }
    @SubscribeEvent public void onKeyPre(ScreenEvent.KeyPressed.Pre event) { chatPre(event); }
    @SubscribeEvent public void onCharacterPre(ScreenEvent.CharacterTyped.Pre event) { chatPre(event); }
    @SubscribeEvent public void onMousePre(ScreenEvent.MouseButtonPressed.Pre event) { chatPre(event); }
    @SubscribeEvent public void onScrollPre(ScreenEvent.MouseScrolled.Pre event) { chatPre(event); }
    @SubscribeEvent public void onInitPost(ScreenEvent.Init.Post event) { soundOptions.initialized(event); }
    @SubscribeEvent public void onClosing(ScreenEvent.Closing event) { soundOptions.closing(event); }
    private void refreshContext() {
        var mc = Minecraft.getInstance();
        Object identity = mc.getConnection() == null ? null : mc.getConnection().getConnection();
        if (identity != connectionIdentity) {
            audio.clearContext(); if (connectionIdentity != null) aliases.end(); context.set(emptyContext()); connectionIdentity = identity;
            configureAliases(); if (identity != null) aliases.begin(identity);
        }
        if (mc.level != levelIdentity) { audio.clearContext(); levelIdentity = mc.level; }
        if (identity == null) { context.set(emptyContext()); return; }
        var snapshot = profiles.snapshot();
        context.set(new ReportService.Context(scopes.currentScope(), snapshot.self(), snapshot.candidates(), Instant.now()));
    }
    @SubscribeEvent public void onTick(ClientTickEvent.Post event) {
        if (closed) return;
        config.tick(); configureAliases(); refreshContext();
        if (connectionIdentity != null) installPrivacy();
        service.reconcile(context.get());
        store.drainCompletions(); // UI and notices always use LIVE status, not an older completion acknowledgement.
        var mc = Minecraft.getInstance();
        if (mc.player != null) {
            String key = store.status().messageKey();
            if (!key.equals(lastStoreNotice) && store.status().state() != ReportStore.SaveState.CLEAN) local(key);
            lastStoreNotice = key;
            if (config.invalidExternal() && !warnedConfig) local("djhacker.config.invalid_external");
            warnedConfig = config.invalidExternal();
        }
        var s = config.snapshot();
        List<ProximityModel.Target> targets = new ArrayList<>();
        boolean validSelf = mc.player != null && mc.level != null && mc.player.isAlive()
                && !mc.player.isRemoved() && mc.player.level() == mc.level;
        if (validSelf && currentScope().isPresent()) {
            var entries = book.snapshot().scopes().get(currentScope().get());
            if (entries != null) {
                Set<UUID> marked = new HashSet<>(); entries.reports().forEach(r -> marked.add(r.uuid()));
                List<ProximityModel.Candidate> candidates = new ArrayList<>();
                for (var player : mc.level.players()) candidates.add(new ProximityModel.Candidate(player.getUUID(), mc.player.distanceTo(player), true,
                        player == mc.player || player.getUUID().equals(mc.player.getGameProfile().getId()), player.isAlive(), player.isRemoved(),
                        player.level() == mc.level, marked.contains(player.getUUID())));
                targets.addAll(ProximityModel.eligible(candidates));
            }
        }
        audio.tick(new ProximityModel.Input(targets, .05, mc.isPaused(), config.loaded() && s.enabled()
                && validSelf, s.volume(), mc.options.getSoundSourceVolume(SoundSource.MASTER),
                s.fullDistance(), s.silentDistance(), s.fadeInSeconds(), s.fadeOutSeconds(), engineGeneration.get()));
    }
    public int report(String tail) {
        try {
            refreshContext();
            ReportService.Outcome outcome = service.report(context.get(), tail);
            outcome.feedback().forEach(f -> local(f.translationKey(), f.arguments().toArray()));
            if (outcome.commandResult() > 0) local("djhacker.command.native_continue");
            return outcome.commandResult();
        } catch (RuntimeException ex) {
            local("djhacker.command.failed"); return 0; // Never log the untrusted tail or exception data.
        }
    }
    public int unreport(String tail) {
        String name = tail.strip();
        if (!AliasRules.standard().validUsername(name)) {
            local("djhacker.unreport.usage"); return 0;
        }
        try {
            refreshContext();
            var current = context.get();
            if (current.self().isEmpty()) { local("djhacker.command.no_player"); return 0; }
            if (current.scope().isEmpty()) { local("djhacker.command.unknown_scope"); return 0; }
            ScopeKey scope = current.scope().get();
            var entries = book.snapshot().scopes().get(scope);
            if (entries != null) {
                var matches = entries.reports().stream().filter(r -> r.name().equalsIgnoreCase(name)).toList();
                boolean pending = entries.pending().stream().anyMatch(r -> r.pendingName().equalsIgnoreCase(name));
                if (matches.size() + (pending ? 1 : 0) > 1) {
                    local("djhacker.unreport.ambiguous", name); return 0;
                }
                if (pending || !matches.isEmpty()) {
                    remove(scope, matches.stream().findFirst().map(ReportBook.Bound::uuid), name);
                    local("djhacker.unreport.removed", name); return 1;
                }
            }
            local("djhacker.unreport.missing", name); return 0;
        } catch (RuntimeException ex) {
            local("djhacker.unreport.failed"); return 0;
        }
    }
    public void remove(ScopeKey fixedScope, Optional<UUID> uuid, String fixedName) {
        long before = book.snapshot().revision();
        if (uuid.isPresent()) book.removeBound(fixedScope, uuid.get()); else book.removePending(fixedScope, fixedName);
        enqueueChanged(before);
    }
    public void clear(ScopeKey fixedScope) { long before = book.snapshot().revision(); book.clear(fixedScope); enqueueChanged(before); }
    private void enqueueChanged(long before) {
        if (book.snapshot().revision() == before) return;
        try { store.enqueue(book.snapshot()); } catch (IllegalStateException ex) { local("djhacker.store.failed"); }
    }
    @SubscribeEvent public void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        audio.clearContext(); configureAliases(); connectionIdentity = event.getConnection(); aliases.begin(connectionIdentity);
        context.set(emptyContext()); refreshContext(); installPrivacy();
    }
    @SubscribeEvent public void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        audio.clearContext(); aliases.end(); connectionIdentity = null; levelIdentity = null; context.set(emptyContext());
        config.flush(); enqueueFinal();
        if (!store.flush(Duration.ofSeconds(5))) warnUnsaved();
    }
    private void enqueueFinal() { try { store.enqueue(book.snapshot()); } catch (IllegalStateException ex) { warnUnsaved(); } }
    private void warnUnsaved() { com.mojang.logging.LogUtils.getLogger().warn("DJHacker reports not saved: {}", store.status().messageKey()); }
    @SubscribeEvent public void onShutdown(GameShuttingDownEvent event) {
        if (closed) return;
        audio.clearContext(); context.set(emptyContext()); aliases.end(); config.flush(); enqueueFinal();
        closed = true; if (!store.close(Duration.ofSeconds(5))) warnUnsaved();
    }
    public void local(String key, Object... arguments) {
        var mc = Minecraft.getInstance(); if (mc.player != null) mc.gui.getChat().addMessage(Component.translatable(key, arguments));
    }
}
