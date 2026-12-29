package com.djhacker.command;

import com.djhacker.core.AliasRules;
import com.djhacker.core.ReportCommandTree;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.suggestion.Suggestions;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/** Local execution and a separate exact-root completion privacy boundary. */
public interface ClientCommands {
    List<String> UNREPORT = List.of("unreport");
    void register(RegisterClientCommandsEvent event);
    static ClientCommands create(com.djhacker.client.ClientRuntime runtime, AliasRules.SessionAliases aliases) {
        return event -> {
            runtime.configureAliases();
            List<String> frozen = aliases.forRegistration().stream().filter(alias -> !UNREPORT.contains(alias)).toList();
            if (!frozen.isEmpty()) {
                ReportCommandTree.registerForwarding(event.getDispatcher(), frozen, (source, tail) -> runtime.report(tail));
            }
            ReportCommandTree.register(event.getDispatcher(), UNREPORT, (source, tail) -> runtime.unreport(tail));
        };
    }
    /** Local-only completion contract; input is the full command and cursor is explicit. */
    @FunctionalInterface
    interface LocalSuggestions {
        Suggestions suggest(String input, int cursor);
    }
    /** Resolve only the first token, before fetching any current local player data. */
    static LocalSuggestions localSuggestions(java.util.function.Supplier<List<com.djhacker.client.ClientProfiles.Candidate>> candidates) {
        java.util.Objects.requireNonNull(candidates);
        return (input, cursor) -> {
            if (input == null || cursor < 0 || cursor > input.length()) return Suggestions.empty().join();
            int rootStart = input.startsWith("/") ? 1 : 0;
            int separator = input.indexOf(' ', rootStart);
            if (separator <= rootStart) return Suggestions.empty().join();
            int start = separator;
            while (start < input.length() && input.charAt(start) == ' ') start++;
            int end = start;
            while (end < input.length() && !Character.isWhitespace(input.charAt(end))) end++;
            if (cursor < start || cursor > end || (start < input.length() && end == start)) return Suggestions.empty().join();
            String prefix = input.substring(start, cursor).toLowerCase(java.util.Locale.ROOT);
            var range = com.mojang.brigadier.context.StringRange.between(start, end);
            var result = new java.util.ArrayList<com.mojang.brigadier.suggestion.Suggestion>();
            // Snapshot is deliberately fresh on every valid request, including cached parses/cursor moves.
            for (var candidate : candidates.get()) {
                if (candidate.username().toLowerCase(java.util.Locale.ROOT).startsWith(prefix)
                        || candidate.displayName().toLowerCase(java.util.Locale.ROOT).startsWith(prefix))
                    result.add(new com.mojang.brigadier.suggestion.Suggestion(range, candidate.username(),
                            net.minecraft.network.chat.Component.literal(candidate.displayName())));
            }
            // Do not use builder/create/merge: they would discard distance order. Vanilla still applies its native stable buckets.
            return new Suggestions(range, List.copyOf(result));
        };
    }
    /** Shares the original executable tree and preserves other wrappers for nonlocal completions. */
    final class PrivacyDispatcher<S> extends CommandDispatcher<S> {
        private final CommandDispatcher<S> original;
        private final List<String> frozenAliases;
        private final LocalSuggestions localSuggestions;
        public PrivacyDispatcher(CommandDispatcher<S> original, List<String> frozenAliases) {
            this(original, frozenAliases, (input, cursor) -> Suggestions.empty().join());
        }
        public PrivacyDispatcher(CommandDispatcher<S> original, List<String> frozenAliases, LocalSuggestions localSuggestions) {
            super(original.getRoot()); this.original = original; this.frozenAliases = List.copyOf(frozenAliases);
            this.localSuggestions = java.util.Objects.requireNonNull(localSuggestions);
        }
        public boolean guards(List<String> aliases) { return frozenAliases.equals(aliases); }
        private boolean isLocal(String input) {
            return AliasRules.isAliasRoot(input, frozenAliases) || AliasRules.isAliasRoot(input, UNREPORT);
        }
        @Override public CompletableFuture<Suggestions> getCompletionSuggestions(ParseResults<S> parse) {
            String input = parse.getReader().getString();
            if (isLocal(input)) return CompletableFuture.completedFuture(localSuggestions.suggest(input, input.length()));
            return original.getCompletionSuggestions(parse);
        }
        @Override public CompletableFuture<Suggestions> getCompletionSuggestions(ParseResults<S> parse, int cursor) {
            String input = parse.getReader().getString();
            if (isLocal(input)) return CompletableFuture.completedFuture(localSuggestions.suggest(input, cursor));
            return original.getCompletionSuggestions(parse, cursor);
        }
    }
    static void installIfNotWrapped(List<String> frozenAliases, LocalSuggestions localSuggestions) {
        var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
        if (connection == null || frozenAliases.isEmpty()) return;
        var current = connection.commands;
        if (current instanceof PrivacyDispatcher<?> wrapped && wrapped.guards(frozenAliases) && wrapped.localSuggestions == localSuggestions) return;
        connection.commands = new PrivacyDispatcher<>(current, frozenAliases, localSuggestions);
    }
}
