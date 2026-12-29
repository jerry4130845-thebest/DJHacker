package com.djhacker.client;

import com.djhacker.core.ReportService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** GameProfile identity snapshots; display names are completion-only, never identity keys. No skin or external UUID lookup. */
public interface ClientProfiles {
    /** Completion-only output, separate from the existing identity Snapshot. */
    record Candidate(UUID uuid, String username, String displayName, double distanceSquared, boolean loadedEligible) {}
    /** One current local observation: loaded rows carry entity state; other rows are TAB entries. */
    record CompletionEntry(UUID uuid, String username, String displayName, double distanceSquared,
                           boolean loaded, boolean alive, boolean removed, boolean sameLevel, boolean online) {}
    static List<Candidate> completionCandidates() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        var connection = mc.getConnection();
        if (connection == null || mc.player == null || mc.level == null || mc.player.level() != mc.level) return List.of();
        var self = mc.player.getGameProfile();
        var rows = new java.util.ArrayList<CompletionEntry>();
        // Read only already received TAB data. Never request a profile, skin or hidden nickname.
        for (var info : connection.getListedOnlinePlayers()) {
            var profile = info.getProfile();
            if (profile == null) continue;
            var display = info.getTabListDisplayName();
            rows.add(new CompletionEntry(profile.getId(), profile.getName(), display == null ? null : display.getString(),
                    0, false, false, false, false, true));
        }
        for (var player : mc.level.players()) {
            var profile = player.getGameProfile();
            if (profile == null) continue;
            rows.add(new CompletionEntry(profile.getId(), profile.getName(), player.getDisplayName().getString(),
                    mc.player.distanceToSqr(player), true, player.isAlive(), player.isRemoved(), player.level() == mc.level, false));
        }
        return completionCandidates(self.getId(), self.getName(), rows);
    }
    /** Pure snapshot reduction. Conflicts and ineligible loaded entities cannot be revived by TAB. */
    static List<Candidate> completionCandidates(UUID selfId, String selfName, List<CompletionEntry> rows) {
        if (selfId == null || !com.djhacker.core.AliasRules.standard().validUsername(selfName) || rows == null) return List.of();
        var byId = new java.util.HashMap<UUID, java.util.List<CompletionEntry>>();
        var byName = new java.util.HashMap<String, java.util.Set<UUID>>();
        for (var row : rows) {
            if (row == null || row.uuid() == null) continue;
            byId.computeIfAbsent(row.uuid(), ignored -> new java.util.ArrayList<>()).add(row);
            if (com.djhacker.core.AliasRules.standard().validUsername(row.username()))
                byName.computeIfAbsent(row.username().toLowerCase(java.util.Locale.ROOT), ignored -> new java.util.HashSet<>()).add(row.uuid());
        }
        var out = new java.util.ArrayList<Candidate>();
        for (var group : byId.values()) {
            var first = group.getFirst();
            String name = first.username();
            if (first.uuid().equals(selfId) || !com.djhacker.core.AliasRules.standard().validUsername(name)
                    || name.equalsIgnoreCase(selfName) || group.stream().anyMatch(row -> !name.equals(row.username()))
                    || byName.get(name.toLowerCase(java.util.Locale.ROOT)).size() != 1) continue;
            var loaded = group.stream().filter(CompletionEntry::loaded).toList();
            boolean isLoaded = !loaded.isEmpty();
            if (isLoaded && loaded.stream().anyMatch(row -> !row.alive() || row.removed() || !row.sameLevel()
                    || !Double.isFinite(row.distanceSquared()) || row.distanceSquared() < 0)) continue;
            if (!isLoaded && group.stream().noneMatch(CompletionEntry::online)) continue;
            // TAB nickname > loaded display name > canonical username; never retain Component events.
            String display = group.stream().filter(row -> !row.loaded() && row.online()).map(CompletionEntry::displayName)
                    .filter(java.util.Objects::nonNull).sorted().findFirst().orElse(null);
            if (display == null) display = loaded.stream().map(CompletionEntry::displayName).filter(java.util.Objects::nonNull).sorted().findFirst().orElse(name);
            double distance = isLoaded ? loaded.stream().mapToDouble(CompletionEntry::distanceSquared).min().orElseThrow() : 0;
            out.add(new Candidate(first.uuid(), name, display, distance, isLoaded));
        }
        out.sort(java.util.Comparator.<Candidate, Boolean>comparing(candidate -> !candidate.loadedEligible())
                .thenComparingDouble(candidate -> candidate.loadedEligible() ? candidate.distanceSquared() : 0)
                .thenComparing(Candidate::username, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Candidate::username).thenComparing(candidate -> candidate.uuid().toString()));
        return List.copyOf(out);
    }
    record Snapshot(Optional<ReportService.Profile> self, List<ReportService.Profile> candidates) {
        public Snapshot { candidates = List.copyOf(candidates); }
    }
    Snapshot snapshot();
    static ClientProfiles live() {
        return () -> {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.getConnection() == null || mc.player == null) return new Snapshot(Optional.empty(), List.of());
            java.util.LinkedHashSet<ReportService.Profile> candidates = new java.util.LinkedHashSet<>();
            for (var info : mc.getConnection().getOnlinePlayers()) add(candidates, info.getProfile());
            if (mc.level != null) for (var player : mc.level.players()) add(candidates, player.getGameProfile());
            var local = mc.player.getGameProfile();
            return new Snapshot(Optional.of(new ReportService.Profile(local.getId(), local.getName())), List.copyOf(candidates));
        };
    }
    private static void add(java.util.Set<ReportService.Profile> out, com.mojang.authlib.GameProfile profile) {
        if (profile != null && profile.getId() != null && com.djhacker.core.AliasRules.standard().validUsername(profile.getName()))
            out.add(new ReportService.Profile(profile.getId(), profile.getName()));
        // Keep conflicting names for one UUID: Service must see the conflict rather than pick an arbitrary last entry.
    }
}
