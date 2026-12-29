package com.djhacker.core;

import com.djhacker.storage.ReportStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Headless use cases: no Minecraft singleton and no outbound command/chat interface. */
public interface ReportService {
    record Profile(UUID uuid, String name) {}
    record Context(Optional<ScopeKey> scope, Optional<Profile> self, List<Profile> profiles, Instant now) {
        public Context {
            Objects.requireNonNull(scope); Objects.requireNonNull(self); Objects.requireNonNull(now);
            profiles = List.copyOf(profiles);
        }
    }
    record Feedback(String translationKey, List<Object> arguments) {
        public Feedback { arguments = List.copyOf(arguments); }
    }
    record Outcome(int commandResult, ReportBook.Result change, List<Feedback> feedback) {
        public Outcome { feedback = List.copyOf(feedback); }
    }
    Outcome report(Context context, String untrustedTail);
    void reconcile(Context context);

    static Local create(ReportBook book, ReportStore store, Supplier<Context> current) {
        return new Local(book, store, current);
    }

    /**
     * Client-thread use only. The supplier returns the currently PUBLISHED immutable Context,
     * not a newly constructed object per get(). Object identity is the stale-observation token:
     * publish a new Context at connection/scope changes, even when reconnecting to the same scope.
     */
    final class Local implements ReportService {
        private final ReportBook book;
        private final ReportStore store;
        private final Supplier<Context> current;
        private Feedback persistenceWarning;
        public Local(ReportBook book, ReportStore store, Supplier<Context> current) {
            this.book = Objects.requireNonNull(book);
            this.store = Objects.requireNonNull(store);
            this.current = Objects.requireNonNull(current);
        }
        public Outcome report(String untrustedTail) { return report(current.get(), untrustedTail); }
        public Optional<Feedback> persistenceWarning() { return Optional.ofNullable(persistenceWarning); }

        @Override public Outcome report(Context context, String untrustedTail) {
            if (!isCurrent(context)) return reject("djhacker.command.stale_context");
            if (!validScope(context)) return reject("djhacker.command.unknown_scope");
            if (context.self().isEmpty() || !valid(context.self().get())) return reject("djhacker.command.no_player");
            // Extract just the first word. Never retain, echo, log or transmit the remainder.
            String tail = untrustedTail == null ? "" : untrustedTail.strip();
            if (tail.isEmpty()) return reject("djhacker.command.usage");
            int end = 0;
            while (end < tail.length() && !Character.isWhitespace(tail.charAt(end))) end++;
            String name = tail.substring(0, end);
            if (!AliasRules.standard().validUsername(name)) return reject("djhacker.command.invalid_username");
            if (isSelf(context, name, null)) return reject("djhacker.command.self");
            ScopeKey scope = context.scope().orElseThrow();
            ReportBook.Snapshot before = book.snapshot();
            ReportBook.ScopeReports entries = before.scopes().get(scope);
            Map<UUID, Profile> matches = matching(context, name);
            ReportBook.Result result;
            if (matches.size() == 1) {
                Profile profile = matches.values().iterator().next();
                if (isSelf(context, profile.name(), profile.uuid())) return reject("djhacker.command.self");
                boolean pending = entries != null && entries.pending().stream()
                        .anyMatch(entry -> entry.pendingName().equals(fold(name)));
                result = pending ? book.bind(scope, name, profile.uuid(), profile.name())
                        : book.markBound(scope, profile.uuid(), profile.name(), context.now());
            } else {
                // A missing/ambiguous lookup cannot create a migratable copy of a bound name.
                boolean alreadyBound = entries != null && entries.reports().stream()
                        .anyMatch(bound -> fold(bound.name()).equals(fold(name)));
                result = alreadyBound ? new ReportBook.Result(ReportBook.Change.EXISTING,
                        before.revision(), "djhacker.report.existing") : book.markPending(scope, name, context.now());
            }
            List<Feedback> feedback = new ArrayList<>();
            feedback.add(new Feedback(result.messageKey(), List.of(name)));
            if (book.snapshot().revision() > before.revision()) {
                ReportBook.Snapshot immutable = book.snapshot();
                boolean queued = enqueue(immutable);
                feedback.add(queued ? persistenceFeedback(immutable.revision())
                        : new Feedback("djhacker.store.failed", List.of()));
            }
            // This indicates a local model outcome, NOT a disk acknowledgement.
            return new Outcome(result.change() == ReportBook.Change.REJECTED ? 0 : 1, result, feedback);
        }

        @Override public void reconcile(Context context) {
            if (!isCurrent(context) || !validScope(context)
                    || context.self().isEmpty() || !valid(context.self().get())) return;
            ScopeKey scope = context.scope().orElseThrow();
            ReportBook.Snapshot before = book.snapshot();
            ReportBook.ScopeReports entries = before.scopes().get(scope);
            if (entries == null) return;
            for (ReportBook.Bound bound : entries.reports()) {
                Optional<Profile> profile = observedUuid(context, bound.uuid());
                if (profile.isPresent() && !isSelf(context, profile.get().name(), bound.uuid())) {
                    book.rename(scope, bound.uuid(), profile.get().name());
                }
            }
            for (ReportBook.Pending pending : entries.pending()) {
                Map<UUID, Profile> matches = matching(context, pending.pendingName());
                if (matches.size() == 1) {
                    Profile profile = matches.values().iterator().next();
                    if (!isSelf(context, profile.name(), profile.uuid())) {
                        book.bind(scope, pending.pendingName(), profile.uuid(), profile.name());
                    }
                }
            }
            ReportBook.Snapshot after = book.snapshot();
            if (after.revision() > before.revision()) enqueue(after);
        }
        private boolean isCurrent(Context context) { return context != null && context == current.get(); }
        private static boolean validScope(Context context) {
            return context.scope().isPresent() && ScopeKey.parse(context.scope().get().value()).isPresent();
        }
        private static Map<UUID, Profile> matching(Context context, String name) {
            Map<UUID, Profile> matches = new LinkedHashMap<>();
            for (Profile profile : context.profiles()) {
                if (valid(profile) && fold(profile.name()).equals(fold(name))) matches.put(profile.uuid(), profile);
            }
            return matches;
        }
        private static Optional<Profile> observedUuid(Context context, UUID uuid) {
            Profile candidate = null;
            for (Profile profile : context.profiles()) if (valid(profile) && profile.uuid().equals(uuid)) {
                if (candidate != null && !fold(candidate.name()).equals(fold(profile.name()))) return Optional.empty();
                candidate = profile;
            }
            return Optional.ofNullable(candidate);
        }
        private static boolean valid(Profile profile) {
            return profile != null && profile.uuid() != null && AliasRules.standard().validUsername(profile.name());
        }
        private static boolean isSelf(Context context, String name, UUID uuid) {
            if (context.self().isEmpty()) return false;
            Profile self = context.self().get();
            return (uuid != null && uuid.equals(self.uuid()))
                    || (name != null && self.name() != null && fold(name).equals(fold(self.name())));
        }
        private boolean enqueue(ReportBook.Snapshot immutable) {
            try {
                store.enqueue(immutable);
                persistenceWarning = null;
                return true;
            } catch (RuntimeException failure) {
                // Keep the successfully changed book. Never echo input or claim it was saved.
                persistenceWarning = new Feedback("djhacker.store.failed", List.of());
                return false;
            }
        }
        private Feedback persistenceFeedback(long revision) {
            try {
                ReportStore.Status status = store.status();
                String key = switch (status.state()) {
                    case PROTECTED -> "djhacker.store.protected";
                    case FAILED -> "djhacker.store.failed";
                    case CLEAN -> status.savedRevision() >= revision ? "djhacker.store.clean" : "djhacker.store.pending";
                    case PENDING -> "djhacker.store.pending";
                };
                return new Feedback(key, List.of());
            } catch (RuntimeException failure) { return new Feedback("djhacker.store.failed", List.of()); }
        }
        private Outcome reject(String key) {
            return new Outcome(0, new ReportBook.Result(ReportBook.Change.REJECTED,
                    book.snapshot().revision(), key), List.of(new Feedback(key, List.of())));
        }
        private static String fold(String name) { return name.toLowerCase(Locale.ROOT); }
    }
}
