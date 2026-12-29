package com.djhacker.core;

import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** UUID-authoritative model; only deeply immutable snapshots cross the writer boundary. */
public interface ReportBook {
    record Bound(UUID uuid, String name, Instant reportedAt) {
        public Bound {
            Objects.requireNonNull(uuid); Objects.requireNonNull(reportedAt);
            if (!AliasRules.standard().validUsername(name)) throw new IllegalArgumentException("Invalid bound name");
        }
    }
    record Pending(String pendingName, Instant reportedAt) {
        public Pending {
            Objects.requireNonNull(reportedAt);
            if (!AliasRules.standard().validUsername(pendingName)) throw new IllegalArgumentException("Invalid pending name");
            pendingName = pendingName.toLowerCase(Locale.ROOT);
        }
    }
    record ScopeReports(List<Bound> reports, List<Pending> pending) {
        public ScopeReports {
            reports = List.copyOf(reports); pending = List.copyOf(pending);
            HashSet<UUID> ids = new HashSet<>();
            HashSet<String> names = new HashSet<>();
            for (Bound bound : reports) if (!ids.add(bound.uuid())) throw new IllegalArgumentException("Duplicate UUID");
            for (Pending entry : pending) if (!names.add(entry.pendingName())) throw new IllegalArgumentException("Duplicate pending name");
        }
    }
    record Snapshot(long revision, Map<ScopeKey, ScopeReports> scopes) {
        public Snapshot {
            if (revision < 0) throw new IllegalArgumentException("Negative revision");
            LinkedHashMap<ScopeKey, ScopeReports> copy = new LinkedHashMap<>();
            scopes.forEach((scope, entries) -> {
                Objects.requireNonNull(scope); Objects.requireNonNull(entries);
                copy.put(scope, new ScopeReports(entries.reports(), entries.pending()));
            });
            scopes = Collections.unmodifiableMap(copy);
        }
    }
    enum Change { ADDED, PENDING, UPDATED, EXISTING, REMOVED, CLEARED, REJECTED }
    record Result(Change change, long revision, String messageKey) {}
    Snapshot snapshot();
    Result markBound(ScopeKey scope, UUID uuid, String name, Instant at);
    Result markPending(ScopeKey scope, String name, Instant at);
    Result bind(ScopeKey scope, String pendingName, UUID uuid, String name);
    Result rename(ScopeKey scope, UUID uuid, String name);
    Result removeBound(ScopeKey scope, UUID uuid);
    Result removePending(ScopeKey scope, String normalizedName);
    Result clear(ScopeKey fixedConfirmationScope);

    static Snapshot emptySnapshot() { return new Snapshot(0, Map.of()); }
    static ReportBook create() { return from(emptySnapshot()); }
    static ReportBook from(Snapshot initial) { return new Memory(initial); }

    /** No Minecraft state, clock, disk or name-to-UUID inference is owned by this model. */
    final class Memory implements ReportBook {
        private static final class Entries {
            final Map<UUID, Bound> bound = new LinkedHashMap<>();
            final Map<String, Pending> pending = new LinkedHashMap<>();
        }
        private final Map<ScopeKey, Entries> scopes = new LinkedHashMap<>();
        private long revision;
        public Memory(Snapshot initial) {
            Objects.requireNonNull(initial);
            revision = initial.revision();
            initial.scopes().forEach((scope, source) -> {
                if (!valid(scope)) throw new IllegalArgumentException("Invalid initial scope");
                Entries entries = new Entries();
                source.reports().forEach(bound -> entries.bound.put(bound.uuid(), bound));
                source.pending().forEach(pending -> entries.pending.put(pending.pendingName(), pending));
                scopes.put(scope, entries);
            });
        }
        @Override public synchronized Snapshot snapshot() {
            Map<ScopeKey, ScopeReports> copy = new LinkedHashMap<>();
            scopes.forEach((scope, entries) -> copy.put(scope,
                    new ScopeReports(List.copyOf(entries.bound.values()), List.copyOf(entries.pending.values()))));
            return new Snapshot(revision, copy);
        }
        @Override public synchronized Result markBound(ScopeKey scope, UUID uuid, String name, Instant at) {
            if (!valid(scope) || uuid == null || at == null || !validName(name)) return rejected();
            Entries entries = scopes.computeIfAbsent(scope, ignored -> new Entries());
            Bound old = entries.bound.get(uuid);
            Instant time = old == null ? at : old.reportedAt();
            if (old != null && old.name().equals(name) && old.reportedAt().equals(time)) return existing();
            entries.bound.put(uuid, new Bound(uuid, name, time));
            return changed(old == null ? Change.ADDED : Change.UPDATED);
        }
        @Override public synchronized Result markPending(ScopeKey scope, String name, Instant at) {
            if (!valid(scope) || at == null || !validName(name)) return rejected();
            Entries entries = scopes.computeIfAbsent(scope, ignored -> new Entries());
            String key = fold(name);
            // Never create a rebindable name-copy of an already authoritative UUID.
            if (entries.bound.values().stream().anyMatch(bound -> fold(bound.name()).equals(key))) return existing();
            Pending old = entries.pending.get(key);
            Instant time = old == null ? at : old.reportedAt();
            if (old != null && old.reportedAt().equals(time)) return existing();
            entries.pending.put(key, new Pending(key, time));
            return changed(old == null ? Change.PENDING : Change.UPDATED);
        }
        @Override public synchronized Result bind(ScopeKey scope, String pendingName, UUID uuid, String name) {
            if (!valid(scope) || uuid == null || !validName(pendingName) || !validName(name)) return rejected();
            Entries entries = scopes.get(scope);
            if (entries == null) return rejected();
            Pending pending = entries.pending.get(fold(pendingName));
            if (pending == null) return rejected();
            Bound old = entries.bound.get(uuid);
            Instant time = old == null ? pending.reportedAt() : earliest(old.reportedAt(), pending.reportedAt());
            entries.bound.put(uuid, new Bound(uuid, name, time));
            entries.pending.remove(fold(pendingName));
            return changed(old == null ? Change.ADDED : Change.UPDATED);
        }
        @Override public synchronized Result rename(ScopeKey scope, UUID uuid, String name) {
            if (!valid(scope) || uuid == null || !validName(name)) return rejected();
            Entries entries = scopes.get(scope);
            Bound old = entries == null ? null : entries.bound.get(uuid);
            if (old == null) return rejected();
            if (old.name().equals(name)) return existing();
            entries.bound.put(uuid, new Bound(uuid, name, old.reportedAt()));
            return changed(Change.UPDATED);
        }
        @Override public synchronized Result removeBound(ScopeKey scope, UUID uuid) {
            if (!valid(scope) || uuid == null) return rejected();
            Entries entries = scopes.get(scope);
            if (entries == null || entries.bound.remove(uuid) == null) return rejected();
            prune(scope, entries);
            return changed(Change.REMOVED);
        }
        @Override public synchronized Result removePending(ScopeKey scope, String normalizedName) {
            if (!valid(scope) || !validName(normalizedName)) return rejected();
            Entries entries = scopes.get(scope);
            if (entries == null || entries.pending.remove(fold(normalizedName)) == null) return rejected();
            prune(scope, entries);
            return changed(Change.REMOVED);
        }
        @Override public synchronized Result clear(ScopeKey fixedConfirmationScope) {
            if (!valid(fixedConfirmationScope)) return rejected();
            Entries old = scopes.remove(fixedConfirmationScope);
            if (old == null) return existing();
            return changed(Change.CLEARED);
        }
        private void prune(ScopeKey scope, Entries entries) {
            if (entries.bound.isEmpty() && entries.pending.isEmpty()) scopes.remove(scope);
        }
        private Result changed(Change change) {
            revision = Math.incrementExact(revision);
            return result(change, "djhacker.report." + change.name().toLowerCase(Locale.ROOT));
        }
        private Result existing() { return result(Change.EXISTING, "djhacker.report.existing"); }
        private Result rejected() { return result(Change.REJECTED, "djhacker.report.rejected"); }
        private Result result(Change change, String key) { return new Result(change, revision, key); }
        private static boolean valid(ScopeKey scope) { return scope != null && ScopeKey.parse(scope.value()).isPresent(); }
        private static boolean validName(String name) { return AliasRules.standard().validUsername(name); }
        private static String fold(String name) { return name.toLowerCase(Locale.ROOT); }
        private static Instant earliest(Instant a, Instant b) { return a.isBefore(b) ? a : b; }
    }
}
