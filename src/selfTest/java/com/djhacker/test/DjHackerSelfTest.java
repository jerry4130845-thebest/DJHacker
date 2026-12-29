package com.djhacker.test;

import com.djhacker.core.*;
import com.djhacker.storage.*;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static com.djhacker.core.ReportBook.Change.*;

/** Headless production-core tests. C2 must add audio/resource groups before enabling suite success. */
public final class DjHackerSelfTest {
    @FunctionalInterface public interface Check { void run() throws Exception; }
    public interface Runner {
        void check(String group, String name, Check check);
        int executed();
        int failed();
        void finish();
    }
    public static final class CountingRunner implements Runner {
        private int executed, failed;
        @Override public void check(String group, String name, Check check) {
            executed++;
            try { check.run(); System.out.println("PASS " + group + "/" + name); }
            catch (Exception | AssertionError failure) {
                failed++; System.err.println("FAIL " + group + "/" + name); failure.printStackTrace(System.err);
            }
        }
        @Override public int executed() { return executed; }
        @Override public int failed() { return failed; }
        @Override public void finish() {
            System.out.println("SELFTEST executed=" + executed + " failed=" + failed);
            if (executed == 0 || failed != 0) throw new AssertionError("Self-test incomplete or failed: " + failed);
        }
    }
    private static final UUID A = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID B = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final UUID SELF = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant T = Instant.parse("2025-01-01T00:00:00Z");
    private static final ScopeKey S = scope("example.org"), S2 = scope("example.org:25566");
    private static final List<String> ALIASES = List.of("report", "jvbao", "jb");
    private static final Path WORK = Path.of("build/djhacker-review/selftest-work").toAbsolutePath().normalize();
    private DjHackerSelfTest() {}
    public static void main(String[] args) {
        CountingRunner runner = new CountingRunner();
        runCore(runner); AudioModelTests.run(runner); PrivacySuggestionTests.run(runner); ResourceContractTests.run(runner);
        ForwardingCommandTests.run(runner);
        LocalCompletionTests.run(runner);
        runner.finish();
    }
    /** Production local provider + pure snapshot tests; native popup/confirm behavior below is source evidence, NOT game observation. */
    public static final class LocalCompletionTests {
        private static final Path VANILLA = Path.of("build/neoForm/neoFormJoined1.21.1-20240808.144430/steps/transformSource/transformed/net/minecraft");
        private LocalCompletionTests() {}
        private static com.djhacker.client.ClientProfiles.CompletionEntry row(UUID id, String name, String display, double distance,
                boolean loaded, boolean alive, boolean removed, boolean sameLevel, boolean online) {
            return new com.djhacker.client.ClientProfiles.CompletionEntry(id, name, display, distance, loaded, alive, removed, sameLevel, online);
        }
        private static com.djhacker.client.ClientProfiles.CompletionEntry loaded(UUID id, String name, String display, double distance) {
            return row(id, name, display, distance, true, true, false, true, false);
        }
        private static com.djhacker.client.ClientProfiles.CompletionEntry tab(UUID id, String name, String display) {
            return row(id, name, display, 0, false, false, false, false, true);
        }
        private static UUID id(int n) { return new UUID(0, 100 + n); }
        private static List<com.djhacker.client.ClientProfiles.Candidate> snapshot(List<com.djhacker.client.ClientProfiles.CompletionEntry> rows) {
            return com.djhacker.client.ClientProfiles.completionCandidates(SELF, "LocalSelf", rows);
        }
        private static List<String> names(List<com.djhacker.client.ClientProfiles.Candidate> rows) { return rows.stream().map(com.djhacker.client.ClientProfiles.Candidate::username).toList(); }
        private static List<String> texts(com.mojang.brigadier.suggestion.Suggestions suggestions) { return suggestions.getList().stream().map(com.mojang.brigadier.suggestion.Suggestion::getText).toList(); }
        private static com.djhacker.command.ClientCommands.LocalSuggestions provider(List<com.djhacker.client.ClientProfiles.CompletionEntry> rows) {
            return com.djhacker.command.ClientCommands.localSuggestions(() -> snapshot(rows));
        }
        /** Exact stable bucket MODEL from the locally read 1.21.1 source; this does not instantiate a popup. */
        private static List<String> nativeBuckets(String input, int cursor, com.mojang.brigadier.suggestion.Suggestions suggestions) {
            String left = input.substring(0, cursor); int start = 0;
            var matcher = java.util.regex.Pattern.compile("\\s+").matcher(left); while (matcher.find()) start = matcher.end();
            String prefix = left.substring(start).toLowerCase(Locale.ROOT);
            var first = new ArrayList<String>(); var rest = new ArrayList<String>();
            for (var suggestion : suggestions.getList()) {
                String text = suggestion.getText();
                (text.startsWith(prefix) || text.startsWith("minecraft:" + prefix) ? first : rest).add(text);
            }
            first.addAll(rest); return first;
        }
        public static void run(Runner runner) {
            runner.check("local-snapshot", "loaded-distance-before-unloaded-and-immutable", () -> {
                var rows = List.of(tab(id(3), "Aaron", "TAB only"), loaded(A, "Zed", "Alice", 1), loaded(B, "Alice", "Far", 100));
                var result = snapshot(rows); eq(List.of("Zed", "Alice", "Aaron"), names(result));
                ok(result.get(0).loadedEligible()); ok(!result.get(2).loadedEligible()); eq(1.0, result.get(0).distanceSquared());
                expect(UnsupportedOperationException.class, () -> result.clear());
                var suggestions = provider(rows).suggest("report ", 7); eq(names(result), texts(suggestions));
                expect(UnsupportedOperationException.class, () -> suggestions.getList().clear());
            });
            runner.check("local-snapshot", "ties-and-tab-order-deterministic-under-shuffle", () -> {
                var rows = new ArrayList<>(List.of(loaded(A, "Zed", "near", 4), loaded(B, "Alice", "near", 4), loaded(id(2), "bob", "near", 4),
                        tab(id(3), "zeta", null), tab(id(4), "Aaron", null), tab(id(5), "delta", null)));
                for (int n = 0; n < 20; n++) { Collections.shuffle(rows, new Random(n)); eq(List.of("Alice", "bob", "Zed", "Aaron", "delta", "zeta"), names(snapshot(rows))); }
            });
            for (String invalid : List.of("dead", "removed", "wrong-level", "nan", "infinity", "negative")) runner.check("local-snapshot", invalid + "-not-revived-by-tab", () -> {
                double distance = invalid.equals("nan") ? Double.NaN : invalid.equals("infinity") ? Double.POSITIVE_INFINITY : invalid.equals("negative") ? -1 : 1;
                var bad = row(A, "Alice", "Loaded", distance, true, !invalid.equals("dead"), invalid.equals("removed"), !invalid.equals("wrong-level"), false);
                eq(List.of(), names(snapshot(List.of(bad, tab(A, "Alice", "TAB")))));
                eq(List.of(), names(snapshot(List.of(tab(A, "Alice", "TAB"), bad, loaded(A, "Alice", "another duplicate", 2)))));
            });
            runner.check("local-snapshot", "self-by-uuid-or-casefold-name-and-offline-excluded", () -> {
                eq(List.of("Alice"), names(snapshot(List.of(loaded(SELF, "Different", "self", 0), tab(id(1), "localSELF", "self"),
                        row(B, "Offline", "history", 0, false, false, false, false, false), loaded(A, "Alice", "ok", 2)))));
            });
            runner.check("local-snapshot", "uuid-conflicts-and-casefold-username-conflicts-conservative", () -> {
                for (var rows : List.of(List.of(tab(A, "Alice", "nick"), loaded(A, "Bob", "nick", 1)),
                        List.of(tab(A, "Alice", "nick"), tab(B, "aLICE", "nick")), List.of(tab(A, "Alice", "nick"), tab(A, "ALICE", "nick"))))
                    eq(List.of(), names(snapshot(rows)));
                eq(List.of(), names(snapshot(List.of(tab(A, "Alice", null), tab(A, "bad-name", null)))));
            });
            runner.check("local-snapshot", "uuid-dedup-display-priority-and-duplicate-nicknames", () -> {
                var rows = List.of(loaded(A, "Alice", "Loaded", 9), tab(A, "Alice", "共同 昵称"), tab(A, "Alice", "共同 昵称"),
                        loaded(B, "Bob", "共同 昵称", 16), tab(B, "Bob", null));
                var result = snapshot(rows); eq(List.of("Alice", "Bob"), names(result)); eq(List.of("共同 昵称", "共同 昵称"), result.stream().map(com.djhacker.client.ClientProfiles.Candidate::displayName).toList());
                var suggestions = provider(rows).suggest("report 共", 8); eq(List.of("Alice", "Bob"), texts(suggestions));
                for (var suggestion : suggestions.getList()) {
                    eq("共同 昵称", suggestion.getTooltip().getString());
                    var tooltip = (net.minecraft.network.chat.Component) suggestion.getTooltip();
                    eq(null, tooltip.getStyle().getClickEvent()); eq(null, tooltip.getStyle().getHoverEvent()); eq(null, tooltip.getStyle().getInsertion());
                    ok(tooltip.getSiblings().isEmpty()); eq("report " + suggestion.getText(), suggestion.apply("report 共"));
                }
            });
            runner.check("local-snapshot", "loaded-display-and-username-fallback", () -> {
                var result = snapshot(List.of(loaded(A, "Alice", "[Team] 中文 名", 1), tab(A, "Alice", null), tab(B, "Bob", null)));
                eq("[Team] 中文 名", result.getFirst().displayName()); eq("Bob", result.getLast().displayName());
            });
            for (String bad : List.of("", "bad-name", "@a", "\"Alice\"", "a".repeat(17))) runner.check("local-snapshot", "invalid-name-" + bad, () -> {
                eq(List.of(), snapshot(List.of(tab(A, bad, "nickname"))));
            });
            runner.check("local-snapshot", "missing-self-null-rows-no-snapshot", () -> {
                var rows = List.of(tab(A, "Alice", "nick"));
                eq(List.of(), com.djhacker.client.ClientProfiles.completionCandidates(null, "LocalSelf", rows));
                eq(List.of(), com.djhacker.client.ClientProfiles.completionCandidates(SELF, null, rows));
                eq(List.of(), com.djhacker.client.ClientProfiles.completionCandidates(SELF, "LocalSelf", null));
                eq(List.of(), snapshot(Arrays.asList(null, tab(null, "Alice", "nick"), tab(A, null, "nick"))));
                ok(com.djhacker.command.ClientCommands.localSuggestions(List::of).suggest("report ", 7).isEmpty());
            });
            runner.check("local-prefix", "casefold-only-match-canonical-insertion-and-full-display-prefix", () -> {
                var local = provider(List.of(loaded(A, "Alice", "[VIP] 中文 名", 1), loaded(B, "Zed", "爱 丽丝", 2)));
                for (String prefix : List.of("a", "AL", "aliCE", "[vIp]", "[VIP]", "")) {
                    var result = local.suggest("report " + prefix, 7 + prefix.length());
                    eq(prefix.isEmpty() ? List.of("Alice", "Zed") : List.of("Alice"), texts(result));
                    eq("Alice", result.getList().getFirst().getText()); eq("report Alice", result.getList().getFirst().apply("report " + prefix));
                }
                eq(List.of("Zed"), texts(local.suggest("report 爱", 8)));
                for (String nonprefix : List.of("lice", "中文", "丽丝", "VIP")) ok(local.suggest("report " + nonprefix, 7 + nonprefix.length()).isEmpty());
            });
            for (String alias : List.of("report", "jvbao", "jb", "custom")) for (String slash : List.of("", "/")) {
                runner.check("local-range", alias + slash + "-whole-token-mid-cursor-preserves-all-suffix-bytes", () -> {
                    var local = provider(List.of(loaded(A, "Alex", "nick", 1)));
                    for (String spaces : List.of(" ", "   ")) for (String suffix : List.of("", "  reason  \"quotes\" @a Mixed_CASE ", "\tRIGHT_SUFFIX")) {
                        String input = slash + alias + spaces + "Alice" + suffix; int start = slash.length() + alias.length() + spaces.length();
                        for (int cursor : new int[]{start, start + 1, start + 2}) {
                            var result = local.suggest(input, cursor); eq(List.of("Alex"), texts(result));
                            var suggestion = result.getList().getFirst(); eq(start, suggestion.getRange().getStart()); eq(start + 5, suggestion.getRange().getEnd());
                            eq(slash + alias + spaces + "Alex" + suffix, suggestion.apply(input)); eq(start + 4, suggestion.getRange().getStart() + suggestion.getText().length());
                        }
                    }
                    String input = slash + alias + " Alex  REASON"; int end = input.indexOf("  REASON");
                    eq(List.of("Alex"), texts(local.suggest(input, end))); eq(input, local.suggest(input, end).getList().getFirst().apply(input));
                    for (String spaces : List.of(" ", "   ")) { input = slash + alias + spaces; eq(List.of("Alex"), texts(local.suggest(input, input.length()))); }
                });
            }
            runner.check("local-range", "vanilla-ghost-suffix-model-may-be-null-with-replacement-or-reason", () -> {
                var local = provider(List.of(loaded(A, "Alex", "nick", 1)));
                for (String input : List.of("report Alice", "report Alice  KEEP_REASON")) {
                    String applied = local.suggest(input, 9).getList().getFirst().apply(input);
                    eq(null, applied.startsWith(input) ? applied.substring(input.length()) : null);
                    eq(input.replace("Alice", "Alex"), applied);
                }
                String input = "report Al", applied = local.suggest(input, input.length()).getList().getFirst().apply(input);
                eq("ex", applied.startsWith(input) ? applied.substring(input.length()) : null);
            });
            runner.check("local-range", "invalid-root-reason-and-space-cursors-never-fetch-snapshot", () -> {
                AtomicInteger fetch = new AtomicInteger(); var local = com.djhacker.command.ClientCommands.localSuggestions(() -> { fetch.incrementAndGet(); return snapshot(List.of(tab(A, "Alice", null))); });
                String input = "/report Alice  PRIVATE_REASON "; int tokenStart = input.indexOf("Alice"), tokenEnd = tokenStart + 5;
                for (int cursor : new int[]{-1, 0, 1, 3, 7, tokenEnd + 1, tokenEnd + 2, input.length(), input.length() + 1}) ok(local.suggest(input, cursor).isEmpty());
                ok(local.suggest("report", 6).isEmpty()); ok(local.suggest("report   Alice", 7).isEmpty()); ok(local.suggest("report \tAlice", 7).isEmpty()); eq(0, fetch.get());
                eq(List.of("Alice"), texts(local.suggest(input, tokenStart + 2))); eq(1, fetch.get());
            });
            for (List<String> configured : List.of(ALIASES, List.of("custom"))) for (String alias : configured) runner.check("local-privacy", alias + "-three-arg-both-overloads-cached-full-input-server-spy-zero", () -> {
                var original = new CommandDispatcher<Object>(); AtomicInteger asks = new AtomicInteger(), fetch = new AtomicInteger();
                original.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("serverTarget", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .suggests((context, builder) -> { asks.incrementAndGet(); return builder.suggest("ASK_SERVER_SPY").buildFuture(); })));
                ReportCommandTree.registerForwarding(original, configured, (source, tail) -> 1);
                original.getCompletionSuggestions(original.parse(alias + " A", new Object())).join(); ok(asks.get() > 0); asks.set(0);
                var local = com.djhacker.command.ClientCommands.localSuggestions(() -> { fetch.incrementAndGet(); return snapshot(List.of(loaded(A, "Alex", "Nick", 1))); });
                var inputs = new ArrayList<String>(); var cursors = new ArrayList<Integer>();
                var wrapper = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, configured, (input, cursor) -> { inputs.add(input); cursors.add(cursor); return local.suggest(input, cursor); });
                String full = "/" + alias + " Alice  PRIVATE_REASON"; var reader = new com.mojang.brigadier.StringReader(full); reader.skip();
                var cached = original.parse(reader, new Object()); int cursor = full.indexOf("Alice") + 2;
                ok(wrapper.getCompletionSuggestions(cached).join().isEmpty()); ok(wrapper.getCompletionSuggestions(cached, 0).join().isEmpty()); eq(0, fetch.get());
                var result = wrapper.getCompletionSuggestions(cached, cursor).join(); eq(List.of("Alex"), texts(result)); eq("/" + alias + " Alex  PRIVATE_REASON", result.getList().getFirst().apply(full));
                eq(List.of(full, full, full), inputs); eq(List.of(full.length(), 0, cursor), cursors); eq(1, fetch.get());
                ok(wrapper.getCompletionSuggestions(cached, full.length()).join().isEmpty());
                ok(wrapper.getCompletionSuggestions(cached, full.indexOf("PRIVATE_REASON") + 2).join().isEmpty()); eq(1, fetch.get());
                var rootOnly = original.parse(alias, new Object()); ok(wrapper.getCompletionSuggestions(rootOnly).join().isEmpty());
                ok(wrapper.getCompletionSuggestions(rootOnly, 1).join().isEmpty()); eq(1, fetch.get());
                var shortParse = original.parse(alias + " A", new Object()); eq(List.of("Alex"), texts(wrapper.getCompletionSuggestions(shortParse).join()));
                eq(List.of("Alex"), texts(wrapper.getCompletionSuggestions(shortParse, alias.length() + 2).join())); eq(3, fetch.get()); eq(0, asks.get());
                var emptyDefault = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, configured); ok(emptyDefault.getCompletionSuggestions(shortParse).join().isEmpty()); eq(0, asks.get());
            });
            runner.check("local-privacy", "nonlocal-exact-original-overload-parse-identity-once-no-local-fetch", () -> {
                var original = new PrivacySuggestionTests.DelegatingProbe(); AtomicInteger calls = new AtomicInteger();
                var wrapper = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, ALIASES, (input, cursor) -> { calls.incrementAndGet(); throw new AssertionError("Nonlocal must delegate"); });
                for (String input : List.of("rep", "/rep", "reporter Alice", "jbfoo Alice", "custom Alice", "OTHER reason", "REPORT Alice", "report\tAlice", " report Alice")) {
                    var parse = original.parse(input, new Object()); int whole = original.whole, cursor = original.cursor;
                    wrapper.getCompletionSuggestions(parse).join(); eq(whole + 1, original.whole); eq(cursor, original.cursor); ok(original.lastParse == parse);
                    wrapper.getCompletionSuggestions(parse, 0).join(); eq(whole + 1, original.whole); eq(cursor + 1, original.cursor); eq(0, original.lastCursor); ok(original.lastParse == parse);
                }
                eq(0, calls.get());
            });
            runner.check("local-privacy", "snapshot-replaced-on-each-call-and-tree-refresh-not-stale", () -> {
                var current = new AtomicReference<>(snapshot(List.of(loaded(A, "Alice", "one", 1)))); AtomicInteger fetch = new AtomicInteger();
                var local = com.djhacker.command.ClientCommands.localSuggestions(() -> { fetch.incrementAndGet(); return current.get(); });
                var old = new PrivacySuggestionTests.DelegatingProbe(); var fresh = new PrivacySuggestionTests.DelegatingProbe();
                var cached = old.parse("report ", new Object()); var wrapper = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(old, ALIASES, local);
                eq(List.of("Alice"), texts(wrapper.getCompletionSuggestions(cached).join()));
                current.set(snapshot(List.of(tab(B, "Bob", "new connection")))); eq(List.of("Bob"), texts(wrapper.getCompletionSuggestions(cached, 7).join()));
                var afterRefresh = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(fresh, ALIASES, local);
                eq(List.of("Bob"), texts(afterRefresh.getCompletionSuggestions(cached).join())); ok(afterRefresh.getRoot() == fresh.getRoot());
                current.set(List.of()); ok(afterRefresh.getCompletionSuggestions(cached).join().isEmpty()); eq(4, fetch.get()); eq(0, old.whole); eq(0, fresh.whole);
            });
            runner.check("local-privacy", "alias-change-stays-frozen-until-new-session", () -> {
                var session = new AliasRules.SessionAliases(); var frozen = session.begin(new Object()); session.configure(List.of("custom")); eq(ALIASES, session.forRegistration());
                var original = new PrivacySuggestionTests.DelegatingProbe(); var local = provider(List.of(tab(A, "Alice", null)));
                var wrapper = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, frozen, local);
                eq(List.of("Alice"), texts(wrapper.getCompletionSuggestions(original.parse("report ", new Object())).join()));
                wrapper.getCompletionSuggestions(original.parse("custom ", new Object())).join(); eq(1, original.whole);
                session.end(); var next = session.begin(new Object()); eq(List.of("custom"), next);
                var reconnected = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, next, local);
                eq(List.of("Alice"), texts(reconnected.getCompletionSuggestions(original.parse("custom ", new Object())).join()));
            });
            runner.check("local-order", "direct-list-versus-builder-and-approved-native-bucket-exception-model", () -> {
                var local = provider(List.of(loaded(A, "Zed", "Alice", 1), loaded(B, "alex", "far", 100), tab(id(3), "amber", "tab")));
                String input = "/report a"; var result = local.suggest(input, input.length()); eq(List.of("Zed", "alex", "amber"), texts(result));
                eq(List.of("alex", "amber", "Zed"), nativeBuckets(input, input.length(), result));
                var builder = new com.mojang.brigadier.suggestion.SuggestionsBuilder(input, 8); for (var suggestion : result.getList()) builder.suggest(suggestion.getText());
                eq(List.of("alex", "amber", "Zed"), texts(builder.build()));
                var empty = local.suggest("/report ", 8); eq(List.of("Zed", "alex", "amber"), nativeBuckets("/report ", 8, empty));
                eq("/report alex", result.getList().get(1).apply(input)); // First native Tab in this MODEL is NOT nearest Zed.
            });
            runner.check("local-order", "mixed-canonical-case-preserved-vanilla-sensitive-buckets-model", () -> {
                var local = provider(List.of(loaded(A, "Alex", "Alice", 1), loaded(B, "alexFar", "nickname", 100)));
                for (String input : List.of("report a", "report A")) { var result = local.suggest(input, input.length()); eq(List.of("Alex", "alexFar"), texts(result)); eq(List.of("alexFar", "Alex"), nativeBuckets(input, input.length(), result)); }
            });
            runner.check("local-order", "exact-vanilla-source-evidence-native-sort-apply-cursor-and-autosuggestions", () -> {
                String code = Files.readString(VANILLA.resolve("client/gui/components/CommandSuggestions.java"));
                ok(code.contains("this.sortSuggestions(suggestions)")); ok(code.contains("s.substring(i).toLowerCase(Locale.ROOT)"));
                ok(code.contains("!suggestion.getText().startsWith(s1)")); ok(code.contains("!suggestion.getText().startsWith(\"minecraft:\" + s1)")); ok(code.contains("list.addAll(list1)"));
                String sort = code.substring(code.indexOf("private List<Suggestion> sortSuggestions"), code.indexOf("public void updateCommandInfo()")); ok(!sort.contains(".sort("));
                ok(code.contains("this.select(0)")); ok(code.contains("setValue(suggestion.apply(this.originalContents))")); ok(code.contains("suggestion.getRange().getStart() + suggestion.getText().length()"));
                ok(code.contains("this.minecraft.options.autoSuggestions().get()")); ok(code.contains("getCompletionSuggestions(this.currentParse, i)"));
                ok(code.contains("return suggestionText.startsWith(inputText) ? suggestionText.substring(inputText.length()) : null"));
                ok(code.contains("this.showSuggestions(true)")); ok(code.contains("keyCode != 258"));
                String adapter = Files.readString(Path.of("src/main/java/com/djhacker/command/ClientCommands.java"));
                ok(adapter.contains("new Suggestions(range, List.copyOf(result))")); ok(!adapter.contains("new SuggestionsBuilder")); ok(!adapter.contains("Suggestions.create(")); ok(!adapter.contains("SharedSuggestionProvider.suggest"));
                ok(!adapter.contains("extends Suggestion")); ok(!adapter.contains("getText().toLowerCase"));
            });
            runner.check("local-production", "fresh-local-only-adapter-stable-installer-and-existing-timing-source-contract", () -> {
                String profiles = Files.readString(Path.of("src/main/java/com/djhacker/client/ClientProfiles.java"));
                ok(profiles.contains("connection == null || mc.player == null || mc.level == null")); ok(profiles.contains("mc.player.level() != mc.level"));
                ok(profiles.contains("connection.getListedOnlinePlayers()")); ok(profiles.contains("info.getTabListDisplayName()")); ok(profiles.contains("player.getDisplayName().getString()"));
                ok(profiles.contains("player.isAlive(), player.isRemoved(), player.level() == mc.level")); ok(profiles.contains("mc.player.distanceToSqr(player)"));
                for (String forbidden : List.of("getSkin(", "getSkinManager(", "getOrLoad(", "getProfileRepository(", "getSessionService(")) ok(!profiles.contains(forbidden));
                String runtime = Files.readString(Path.of("src/main/java/com/djhacker/client/ClientRuntime.java"));
                ok(runtime.contains("private final ClientCommands.LocalSuggestions localSuggestions = ClientCommands.localSuggestions(ClientProfiles::completionCandidates)"));
                ok(runtime.contains("installIfNotWrapped(aliases.forRegistration(), localSuggestions)"));
                String install = runtime.substring(runtime.indexOf("private void installPrivacy()"), runtime.indexOf("private void refreshContext()"));
                ok(!install.contains("localSuggestions(")); for (String hook : List.of("Init.Pre", "KeyPressed.Pre", "CharacterTyped.Pre", "MouseButtonPressed.Pre", "MouseScrolled.Pre")) ok(install.contains("ScreenEvent." + hook));
                ok(runtime.contains("if (connectionIdentity != null) installPrivacy()"));
                String adapter = Files.readString(Path.of("src/main/java/com/djhacker/command/ClientCommands.java"));
                ok(adapter.contains("wrapped.localSuggestions == localSuggestions")); ok(adapter.contains("super(original.getRoot())")); ok(adapter.contains("original.getCompletionSuggestions(parse)")); ok(adapter.contains("original.getCompletionSuggestions(parse, cursor)"));
            });
            runSignature(runner);
        }
        private static void runSignature(Runner runner) {
            runner.check("signature", "exact-literals-untrusted-native-confirm-callback-source-contract", () -> {
                eq("Made by ChatGPT 6.1 sol ❤", com.djhacker.ui.DjHackerScreen.SIGNATURE_TEXT);
                eq("https://openai.com/index/introducing-gpt-6-1-sol", com.djhacker.ui.DjHackerScreen.SIGNATURE_URL);
                String ui = Files.readString(Path.of("src/main/java/com/djhacker/ui/DjHackerScreen.java"));
                ok(ui.contains("Button.builder(Component.literal(SIGNATURE_TEXT), ConfirmLinkScreen.confirmLink(this, SIGNATURE_URL, false))"));
                ok(!ui.contains("openUri(")); ok(!ui.contains("OPEN_URL")); ok(!ui.contains("handleComponentClicked("));
                String confirm = Files.readString(VANILLA.resolve("client/gui/screens/ConfirmLinkScreen.java")).replace("\r\n", "\n");
                ok(confirm.contains("public static Button.OnPress confirmLink(Screen lastScreen, String url, boolean trusted)"));
                ok(confirm.contains("return p_349796_ -> confirmLinkNow(lastScreen, url, trusted)"));
                ok(confirm.contains("if (p_274671_) {\n                Util.getPlatform().openUri(url);")); ok(confirm.contains("minecraft.setScreen(lastScreen)"));
                ok(confirm.contains("this.copyToClipboard();\n            this.callback.accept(false)")); ok(confirm.contains("this.noButton, p_169245_ -> this.callback.accept(false)"));
                String confirmBase = Files.readString(VANILLA.resolve("client/gui/screens/ConfirmScreen.java")).replace("\r\n", "\n");
                ok(confirmBase.contains("if (keyCode == 256) {\n            this.callback.accept(false)"));
                // No link access, confirmation click or platform/browser invocation occurs in this test.
            });
            for (int width : new int[]{240, 320, 427, 640, 854}) for (int textWidth : new int[]{150, 210, 400}) runner.check("signature-bounds", width + "/text-" + textWidth, () -> {
                int span = Math.min(360, width - 20), left = (width - span) / 2;
                var row = com.djhacker.ui.DjHackerScreen.bottomRow(span, textWidth);
                ok(row.doneWidth() >= 40); ok(row.signatureWidth() > 0); eq(row.doneWidth() + 4, row.signatureOffset()); eq(span, row.signatureOffset() + row.signatureWidth());
                ok(row.signatureWidth() <= textWidth + 12); ok(left >= 0); ok(left + row.signatureOffset() + row.signatureWidth() <= width);
                for (int height : new int[]{240, 300, 480}) {
                    int y = height - 26; ok(y >= 0); eq(height - 6, y + 20); ok(height - 50 + 20 <= y);
                    // Pure shared-row bounds only: not section content, font rendering, wrap, GUI-scale or screen interaction validation.
                }
            });
            runner.check("signature", "same-screen-return-draft-section-survive-without-auto-apply-source-contract", () -> {
                var defaults = com.djhacker.config.ClientConfig.DEFAULTS; var draft = new com.djhacker.ui.DjHackerScreen.Draft(defaults);
                draft.aliases = "custom"; draft.inner = "3"; draft.outer = "40"; draft.fadeIn = ".2"; draft.fadeOut = "2";
                var candidate = draft.candidate(defaults); eq(List.of("custom"), candidate.aliases()); eq(3.0, candidate.fullDistance()); eq(40.0, candidate.silentDistance());
                eq(defaults, com.djhacker.config.ClientConfig.DEFAULTS); eq("custom", draft.aliases);
                String ui = Files.readString(Path.of("src/main/java/com/djhacker/ui/DjHackerScreen.java"));
                String init = ui.substring(ui.indexOf("@Override protected void init()"), ui.indexOf("private void field("));
                ok(!init.contains("new Draft(")); ok(!init.contains("section = 0")); ok(init.contains("section = selected; rebuildWidgets()"));
                ok(init.contains("height - 26, bottom.doneWidth()")); ok(init.contains("height - 26, bottom.signatureWidth(), 20"));
                ok(init.contains("font.width(SIGNATURE_TEXT)")); ok(init.contains("height - 50"));
                eq(1, ui.split("new Draft\\(", -1).length - 1); eq(1, ui.split("ConfirmLinkScreen.confirmLink\\(", -1).length - 1);
                ok(ui.contains("@Override public void removed() { runtime.config().flush(); }")); ok(ui.contains("@Override public void onClose() { runtime.config().flush(); minecraft.setScreen(parent); }"));
            });
        }
    }
    /** Native continuation is a SOURCE-FAITHFUL MODEL, not a packet capture or authenticated signature test. */
    public static final class ForwardingCommandTests {
        private ForwardingCommandTests() {}
        private static final class ModelStore implements ReportStore {
            final List<ReportBook.Snapshot> accepted = new ArrayList<>();
            final SaveState state; final boolean fail; int flushCalls;
            ModelStore(SaveState state, boolean fail) { this.state = state; this.fail = fail; }
            public Loaded load() { return new Loaded(ReportBook.emptySnapshot(), status()); }
            public void enqueue(ReportBook.Snapshot snapshot) { if (fail) throw new IllegalStateException("Injected enqueue failure"); accepted.add(snapshot); }
            public List<Completion> drainCompletions() { return List.of(); }
            public Status status() { return new Status(state, accepted.isEmpty() ? 0 : accepted.getLast().revision(), -1, "djhacker.store." + state.name().toLowerCase(Locale.ROOT)); }
            public boolean flush(Duration timeout) { flushCalls++; throw new AssertionError("Forwarding must not wait for disk"); }
            public void close() {}
        }
        private static final class Fixture {
            final ReportBook book = ReportBook.create(); final ReportStore store;
            final AtomicReference<ReportService.Context> current = new AtomicReference<>();
            final ReportService.Local service;
            final List<String> trace = new ArrayList<>(); final List<ReportService.Outcome> outcomes = new ArrayList<>();
            ReportService.Context invocation; int calls;
            Fixture(ReportStore store) {
                this.store = store; invocation = new ReportService.Context(Optional.of(S), Optional.of(profile(SELF, "LocalSelf")), List.of(profile(A, "Alice")), T);
                current.set(invocation); service = ReportService.create(book, store, current::get);
            }
            int execute(Object source, String tail) {
                calls++; trace.add("local-enter"); ReportService.Outcome result = service.report(invocation, tail);
                outcomes.add(result); trace.add("local-complete"); return result.commandResult();
            }
            void publish(ReportService.Context next) { current.set(next); invocation = next; }
        }
        private static CommandDispatcher<Object> tree(List<String> aliases, int copies, Fixture f) {
            var dispatcher = new CommandDispatcher<Object>(); ReportCommandTree.registerForwarding(dispatcher, aliases, f::execute);
            for (int n = 0; n < copies; n++) { var copy = new CommandDispatcher<Object>(); CommandTreeTests.copy(dispatcher.getRoot(), copy.getRoot()); dispatcher = copy; }
            return dispatcher;
        }
        /** Matches the checked-type branch in NeoForge21.1.235 ClientCommandHandler.runCommand, not its global singleton. */
        private static boolean runClientModel(CommandDispatcher<Object> dispatcher, String command, Object source, List<CommandSyntaxException> signals) throws Exception {
            try { dispatcher.execute(command, source); }
            catch (CommandSyntaxException syntax) {
                if (syntax.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand()
                        || syntax.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownArgument()) {
                    signals.add(syntax); return false;
                }
                return true;
            }
            return true;
        }
        /** The caller retains this exact original String, just as ClientPacketListener.sendCommand does. No reconstruction or recursive call. */
        private static void typedCallModel(CommandDispatcher<Object> local, String original, Fixture f, List<String> nativeCommands, List<CommandSyntaxException> signals) throws Exception {
            if (!runClientModel(local, original, new Object(), signals)) {
                if (f.calls > 0) { eq("local-complete", f.trace.getLast()); ok(f.outcomes.getLast().commandResult() > 0); }
                f.trace.add("native-continue"); nativeCommands.add(original);
            }
        }
        public static void run(Runner runner) {
            for (int copies : new int[]{0, 1, 2}) for (List<String> configured : List.of(ALIASES, List.of("custom"))) for (String alias : configured) {
                for (String mode : List.of("new", "duplicate", "pending", "protected", "enqueue-failed")) {
                    runner.check("forwarding", copies + "/" + alias + "/" + mode, () -> {
                        var store = new ModelStore(mode.equals("protected") ? ReportStore.SaveState.PROTECTED : mode.equals("enqueue-failed") ? ReportStore.SaveState.FAILED : ReportStore.SaveState.PENDING, mode.equals("enqueue-failed"));
                        var f = new Fixture(store); if (mode.equals("duplicate")) f.service.report("Alice");
                        String name = mode.equals("pending") ? "Unknown" : "Alice";
                        String original = alias + "  " + name + "  KEEP  \"quotes\" @a Mixed_CASE ";
                        var dispatcher = tree(configured, copies, f); var continued = new ArrayList<String>(); var signals = new ArrayList<CommandSyntaxException>();
                        long before = f.book.snapshot().revision(); typedCallModel(dispatcher, original, f, continued, signals);
                        eq(1, f.calls); eq(List.of(original), continued); ok(continued.getFirst() == original);
                        eq(List.of("local-enter", "local-complete", "native-continue"), f.trace); eq(1, signals.size());
                        ok(signals.getFirst().getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand());
                        eq(null, signals.getFirst().getInput()); eq(-1, signals.getFirst().getCursor());
                        eq(mode.equals("pending") ? PENDING : mode.equals("duplicate") ? EXISTING : ADDED, f.outcomes.getFirst().change().change());
                        ok(f.outcomes.getFirst().commandResult() > 0); eq(mode.equals("duplicate") ? before : before + 1, f.book.snapshot().revision());
                        if (mode.equals("protected") || mode.equals("enqueue-failed")) ok(f.outcomes.getFirst().feedback().stream().anyMatch(feedback -> feedback.translationKey().equals("djhacker.store." + (mode.equals("protected") ? "protected" : "failed"))));
                        String json = ReportJson.gson().encode(f.book.snapshot()); ok(!json.contains("KEEP")); ok(!json.contains("quotes"));
                        ok(f.outcomes.stream().flatMap(out -> out.feedback().stream()).flatMap(feedback -> feedback.arguments().stream()).noneMatch(value -> value.toString().contains("KEEP")));
                        eq(0, store.flushCalls); eq(configured.size(), dispatcher.getRoot().getChildren().size());
                        if (alias.equals("custom")) { ok(dispatcher.getRoot().getChild("report") == null); ok(continued.getFirst().startsWith("custom ")); }
                        // One more explicit user invocation permits ONE more continuation; nothing is queued for automatic network retry.
                        typedCallModel(dispatcher, original, f, continued, signals); eq(2, continued.size()); eq(2, f.calls); eq(2, signals.size()); eq(0, store.flushCalls);
                    });
                }
                for (String suffix : List.of("", " ", "   ", " \t", " @a reason", " \"Alice\" reason", " abcdefghijklmnopq reason", " bad-name reason", " LocalSelf reason")) {
                    runner.check("forwarding-reject", copies + "/" + alias + "/" + suffix, () -> {
                        var f = new Fixture(new ModelStore(ReportStore.SaveState.PENDING, false)); var continued = new ArrayList<String>(); var signals = new ArrayList<CommandSyntaxException>();
                        typedCallModel(tree(configured, copies, f), alias + suffix, f, continued, signals);
                        eq(1, f.calls); eq(List.of(), continued); eq(List.of(), signals); eq(0, f.outcomes.getFirst().commandResult()); eq(0L, f.book.snapshot().revision());
                    });
                }
                for (String mode : List.of("no-scope", "no-self", "stale")) {
                    runner.check("forwarding-reject", copies + "/" + alias + "/" + mode, () -> {
                        var f = new Fixture(new ModelStore(ReportStore.SaveState.PENDING, false));
                        if (mode.equals("no-scope")) f.publish(new ReportService.Context(Optional.empty(), Optional.of(profile(SELF, "LocalSelf")), List.of(profile(A, "Alice")), T));
                        if (mode.equals("no-self")) f.publish(new ReportService.Context(Optional.of(S), Optional.empty(), List.of(profile(A, "Alice")), T));
                        if (mode.equals("stale")) f.current.set(new ReportService.Context(Optional.of(S), Optional.of(profile(SELF, "LocalSelf")), List.of(profile(A, "Alice")), T));
                        var continued = new ArrayList<String>(); var signals = new ArrayList<CommandSyntaxException>(); typedCallModel(tree(configured, copies, f), alias + " Alice reason", f, continued, signals);
                        eq(1, f.calls); eq(List.of(), continued); eq(List.of(), signals); eq(0L, f.book.snapshot().revision());
                        eq("djhacker.command." + (mode.equals("no-scope") ? "unknown_scope" : mode.equals("no-self") ? "no_player" : "stale_context"), f.outcomes.getFirst().feedback().getFirst().translationKey());
                    });
                }
            }
            for (int copies : new int[]{0, 1, 2}) for (String input : List.of("reporter Alice", "jbfoo Alice", "other Alice", "report Alice")) {
                runner.check("forwarding-nonlocal", copies + "/custom-only/" + input, () -> {
                    var f = new Fixture(new ModelStore(ReportStore.SaveState.PENDING, false)); var continued = new ArrayList<String>(); var signals = new ArrayList<CommandSyntaxException>();
                    typedCallModel(tree(List.of("custom"), copies, f), input, f, continued, signals); eq(0, f.calls); eq(List.of(input), continued); eq(0L, f.book.snapshot().revision());
                });
            }
            runner.check("forwarding", "positive-any-value-versus-nonpositive-and-root-once", () -> {
                for (int result : new int[]{-1, 0, 1, 7}) for (String input : List.of("custom", "custom   ", "custom Alice KEEP")) {
                    AtomicInteger calls = new AtomicInteger(); var tree = new CommandDispatcher<Object>();
                    ReportCommandTree.registerForwarding(tree, List.of("custom"), (source, tail) -> { calls.incrementAndGet(); return result; });
                    var signals = new ArrayList<CommandSyntaxException>(); boolean consumed = runClientModel(tree, input, new Object(), signals);
                    eq(result <= 0, consumed); eq(1, calls.get()); eq(result > 0 ? 1 : 0, signals.size());
                }
            });
            runner.check("forwarding", "real-protected-store-memory-first-original-bytes-unchanged", () -> {
                Path target = directory().resolve("forwarding-protected.json"); byte[] originalBytes = "{not a valid document".getBytes(StandardCharsets.UTF_8); Files.write(target, originalBytes);
                var store = ReportStore.open(target);
                try {
                    eq(ReportStore.SaveState.PROTECTED, store.status().state()); var f = new Fixture(store);
                    var continued = new ArrayList<String>(); var signals = new ArrayList<CommandSyntaxException>(); String original = "custom Alice KEEP_REASON";
                    typedCallModel(tree(List.of("custom"), 2, f), original, f, continued, signals);
                    eq(1, continued.size()); eq(1L, f.book.snapshot().revision()); eq(ReportStore.SaveState.PROTECTED, store.status().state());
                    bytes(originalBytes, Files.readAllBytes(target)); ok(!ReportJson.gson().encode(f.book.snapshot()).contains("KEEP_REASON"));
                } finally { ok(!store.close(Duration.ZERO)); }
            });
            runSigningAndPrivacy(runner);
        }
        private record SignedPiece(String name, String value, int start, int end) {}
        private static List<SignedPiece> signedPieces(com.mojang.brigadier.ParseResults<Object> parse) {
            List<SignedPiece> pieces = new ArrayList<>();
            for (var argument : net.minecraft.network.chat.SignableCommand.of(parse).arguments()) {
                com.mojang.brigadier.context.ParsedArgument<Object, ?> found = null;
                var context = parse.getContext();
                while (context != null) {
                    if (context.getNodes().stream().anyMatch(node -> node.getNode() == argument.node())) found = context.getArguments().get(argument.name());
                    context = context.getChild();
                }
                ok(found != null); pieces.add(new SignedPiece(argument.name(), argument.value(), found.getRange().getStart(), found.getRange().getEnd()));
            }
            return pieces;
        }
        /** Every call builds an INDEPENDENT server tree. MessageArgument is the REAL MC SignedArgument, not StringArgumentType. */
        private static CommandDispatcher<Object> serverTree(String kind, String alias) {
            var server = new CommandDispatcher<Object>();
            if (kind.equals("redirect")) {
                var destination = server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal("native_report")
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("target", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, net.minecraft.commands.arguments.MessageArgument.Message>argument("reason", net.minecraft.commands.arguments.MessageArgument.message()).executes(context -> 1))));
                server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias).redirect(destination));
            } else if (kind.equals("same-tail")) {
                server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, net.minecraft.commands.arguments.MessageArgument.Message>argument("tail", net.minecraft.commands.arguments.MessageArgument.message())
                        .suggests((context, builder) -> builder.suggest("RETAINED_SERVER_TAIL_PROVIDER").buildFuture()).executes(context -> 1)));
            } else if (kind.equals("literal")) {
                server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("target", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal("because")
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, net.minecraft.commands.arguments.MessageArgument.Message>argument("reason", net.minecraft.commands.arguments.MessageArgument.message()).executes(context -> 1)))));
            } else if (kind.equals("plain")) {
                server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("target", com.mojang.brigadier.arguments.StringArgumentType.word()).executes(context -> 1)));
            } else {
                server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("target", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, net.minecraft.commands.arguments.MessageArgument.Message>argument("reason", net.minecraft.commands.arguments.MessageArgument.message()).executes(context -> 1))));
            }
            return server;
        }
        /** Exact public CommandHelper merge used by NeoForge, with server copied FIRST and a separate client execution tree. */
        private static CommandDispatcher<Object> mergedTree(String kind, String alias) {
            var server = serverTree(kind, alias); var merged = new CommandDispatcher<Object>(); CommandTreeTests.copy(server.getRoot(), merged.getRoot());
            var client = new CommandDispatcher<Object>(); ReportCommandTree.registerForwarding(client, List.of(alias), (source, tail) -> 1);
            net.neoforged.neoforge.server.command.CommandHelper.mergeCommandNode(client.getRoot(), merged.getRoot(), new IdentityHashMap<>(), new Object(), context -> 0, suggestions -> suggestions);
            return merged;
        }
        private static void runSigningAndPrivacy(Runner runner) {
            for (String alias : List.of("report", "jvbao", "jb", "custom")) for (String kind : List.of("sibling", "same-tail", "literal", "redirect", "plain")) {
                runner.check("forwarding-signing", alias + "/" + kind + "/independent-server-first-differential", () -> {
                    var originalServer = serverTree(kind, alias); var merged = mergedTree(kind, alias);
                    ok(originalServer.getRoot() != merged.getRoot()); ok(originalServer.getRoot().getChild(alias) != merged.getRoot().getChild(alias));
                    String raw = alias + " Alice" + (kind.equals("plain") ? "" : kind.equals("literal") ? " because SIGNED  \"quoted\" @a" : " SIGNED  \"quoted\" @a");
                    var originalParse = originalServer.parse(raw, new Object()); var mergedParse = merged.parse(raw, new Object());
                    ok(!originalParse.getReader().canRead()); ok(originalParse.getExceptions().isEmpty()); ok(!mergedParse.getReader().canRead()); ok(mergedParse.getExceptions().isEmpty());
                    var before = signedPieces(originalParse); var after = signedPieces(mergedParse); eq(before, after);
                    boolean signed = !kind.equals("plain"); eq(signed, net.minecraft.network.chat.SignableCommand.hasSignableArguments(originalParse));
                    eq(signed, net.minecraft.network.chat.SignableCommand.hasSignableArguments(mergedParse)); eq(signed ? 1 : 0, after.size());
                    if (signed) {
                        String expectedValue = kind.equals("same-tail") ? raw.substring(raw.indexOf("Alice")) : raw.substring(raw.indexOf("SIGNED"));
                        eq(new SignedPiece(kind.equals("same-tail") ? "tail" : "reason", expectedValue, raw.indexOf(expectedValue), raw.length()), after.getFirst());
                        ok(after.getFirst().start() < after.getFirst().end());
                    }
                    if (kind.equals("same-tail")) {
                        var node = merged.getRoot().getChild(alias).getChild("tail");
                        ok(node instanceof com.mojang.brigadier.tree.ArgumentCommandNode<?, ?>);
                        ok(((com.mojang.brigadier.tree.ArgumentCommandNode<?, ?>) node).getType() instanceof net.minecraft.commands.arguments.MessageArgument);
                        ok(((com.mojang.brigadier.tree.ArgumentCommandNode<?, ?>) node).getCustomSuggestions() != null);
                    }
                    if (kind.equals("sibling")) { ok(merged.getRoot().getChild(alias).getChild("target") != null); ok(merged.getRoot().getChild(alias).getChild("tail") != null); }
                    if (kind.equals("literal")) ok(merged.getRoot().getChild(alias).getChild("target").getChild("because") != null);
                    if (kind.equals("redirect")) ok(merged.getRoot().getChild(alias).getRedirect() != null);
                    var wrapped = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(merged, List.of(alias));
                    eq(after, signedPieces(wrapped.parse(raw, new Object()))); // Completion filtering does NOT replace native signing parse.
                    // The LOCAL tree still treats Alice as its first argument, including the literal fixture's later 'because'.
                    var f = new Fixture(new ModelStore(ReportStore.SaveState.PENDING, false)); var continued = new ArrayList<String>(); var signals = new ArrayList<CommandSyntaxException>();
                    typedCallModel(tree(List.of(alias), 2, f), raw, f, continued, signals); eq(1, continued.size()); eq(raw, continued.getFirst()); eq(1L, f.book.snapshot().revision());
                });
            }
            runner.check("forwarding-signing", "unsigned-click-model-retains-native-signed-limit", () -> {
                for (String kind : List.of("sibling", "plain")) {
                    String command = kind.equals("plain") ? "custom Alice" : "custom Alice SIGNED_REASON";
                    var f = new Fixture(new ModelStore(ReportStore.SaveState.PENDING, false)); var signals = new ArrayList<CommandSyntaxException>();
                    boolean clientConsumed = runClientModel(tree(List.of("custom"), 0, f), command, new Object(), signals); ok(!clientConsumed); eq(1L, f.book.snapshot().revision());
                    boolean nativeUnsignedWouldSend = !net.minecraft.network.chat.SignableCommand.hasSignableArguments(mergedTree(kind, "custom").parse(command, new Object()));
                    eq(kind.equals("plain"), nativeUnsignedWouldSend);
                }
            });
            runner.check("forwarding-privacy", "configured-roots-retained-server-provider-still-blocked-typing", () -> {
                for (String alias : List.of("report", "jvbao", "jb", "custom")) {
                    var server = new CommandDispatcher<Object>(); AtomicInteger asks = new AtomicInteger();
                    server.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                            .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("serverTarget", com.mojang.brigadier.arguments.StringArgumentType.word())
                            .suggests((context, builder) -> { asks.incrementAndGet(); return builder.suggest("SIMULATED_SERVER_SUGGESTION").buildFuture(); })));
                    var client = new CommandDispatcher<Object>(); ReportCommandTree.registerForwarding(client, List.of(alias), (source, tail) -> 1);
                    net.neoforged.neoforge.server.command.CommandHelper.mergeCommandNode(client.getRoot(), server.getRoot(), new IdentityHashMap<>(), new Object(), context -> 0, suggestions -> suggestions);
                    var cached = server.parse(alias + " Alice INTENTIONAL_SUBMIT_REASON", new Object()); server.getCompletionSuggestions(server.parse(alias + " A", new Object())).join(); ok(asks.get() > 0); asks.set(0);
                    var wrapper = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(server, List.of(alias));
                    ok(wrapper.getCompletionSuggestions(cached).join().isEmpty()); ok(wrapper.getCompletionSuggestions(cached, 0).join().isEmpty());
                    ok(wrapper.getCompletionSuggestions(cached, 1).join().isEmpty()); eq(0, asks.get());
                }
            });
            runner.check("forwarding-contract", "production-native-path-no-direct-sends-or-tail-logging", () -> {
                String adapter = Files.readString(Path.of("src/main/java/com/djhacker/command/ClientCommands.java")); ok(adapter.contains("ReportCommandTree.registerForwarding(event.getDispatcher(), frozen"));
                String factory = Files.readString(Path.of("src/main/java/com/djhacker/core/ReportCommandTree.java")); ok(factory.contains("dispatcherUnknownCommand().create()"));
                String runtime = Files.readString(Path.of("src/main/java/com/djhacker/client/ClientRuntime.java"));
                String report = runtime.substring(runtime.indexOf("public int report(String tail)"), runtime.indexOf("public void remove("));
                ok(report.contains("catch (RuntimeException ex)")); ok(report.contains("djhacker.command.native_continue"));
                ok(!report.contains("LOGGER")); ok(!report.contains("getLogger")); ok(!report.contains("CommandSyntaxException"));
                for (String code : List.of(adapter, factory, runtime)) for (String forbidden : List.of("sendCommand(", "sendChat(", "new ServerboundChatCommandPacket", "new ServerboundChatCommandSignedPacket")) ok(!code.contains(forbidden));
                // This only proves the mod does not directly send/build packets. The ORIGINAL Minecraft call intentionally continues.
            });
        }
    }
    public static final class AudioModelTests {
        private static com.djhacker.audio.ProximityModel.Input input(List<com.djhacker.audio.ProximityModel.Target> targets,
                double dt, boolean pause, boolean enabled, double volume, double master, long generation) {
            return new com.djhacker.audio.ProximityModel.Input(targets, dt, pause, enabled, volume, master, 8, 32, .4, 1, generation);
        }
        private static List<com.djhacker.audio.ProximityModel.Target> near() { return List.of(new com.djhacker.audio.ProximityModel.Target(A, 8)); }
        private static com.djhacker.audio.ProximityModel.Input in(List<com.djhacker.audio.ProximityModel.Target> targets) { return input(targets, .05, false, true, .8, 1, 1); }
        private static void close(double a, double b) { if (!Double.isFinite(b) || Math.abs(a - b) > 1e-9) throw new AssertionError("Expected " + a + " got " + b); }
        private static final class FakeEngine implements com.djhacker.audio.ClientAudioController.Engine<Integer> {
            int created, plays, stops, maximum; float volume; boolean active, failStop;
            final Set<Integer> owned = new HashSet<>();
            public Integer create(long id) { created++; ok(owned.isEmpty()); owned.add((int) id); maximum = Math.max(maximum, owned.size()); return (int) id; }
            public void play(Integer id) { ok(owned.contains(id)); plays++; }
            public void stop(Integer id) { stops++; if (failStop) throw new IllegalStateException("injected stop failure"); owned.remove(id); }
            public void volume(Integer id, float gain) { ok(owned.contains(id)); volume = gain; }
            public boolean active(Integer id) { return active && owned.contains(id); }
        }
        public static void run(Runner runner) {
            runner.check("audio", "smoothstep-boundaries-monotonic-and-finite", () -> {
                close(1, com.djhacker.audio.ProximityModel.curve(8, 8, 32)); close(0, com.djhacker.audio.ProximityModel.curve(32, 8, 32));
                close(.5, com.djhacker.audio.ProximityModel.curve(20, 8, 32)); close(1, com.djhacker.audio.ProximityModel.curve(0, 8, 32));
                double last = 1; for (double d = 0; d <= 40; d += .1) { double q = com.djhacker.audio.ProximityModel.curve(d, 8, 32); ok(q <= last + 1e-12 && q >= 0 && q <= 1); last = q; }
                for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1}) close(0, com.djhacker.audio.ProximityModel.curve(bad, 8, 32));
                close(0, com.djhacker.audio.ProximityModel.curve(8, 32, 8));
            });
            runner.check("audio", "eight-in-twenty-out-and-exact-zero-hold", () -> {
                var model = com.djhacker.audio.ProximityModel.create();
                for (int i = 1; i <= 8; i++) { var d = model.tick(in(near())); close(i / 8.0, d.gain()); close(.8 * i / 8.0, d.instanceVolume()); }
                for (int i = 1; i <= 20; i++) { var d = model.tick(in(List.of())); close(1 - i / 20.0, d.gain()); ok(d.action() != com.djhacker.audio.ProximityModel.Action.STOP); }
                var hold = model.tick(input(List.of(), .49, false, true, .8, 1, 1)); eq(com.djhacker.audio.ProximityModel.State.ZERO_HOLD, hold.state());
                eq(com.djhacker.audio.ProximityModel.Action.STOP, model.tick(input(List.of(), .01, false, true, .8, 1, 1)).action());
            });
            runner.check("audio", "pause-freezes-fade-hold-and-start", () -> {
                var model = com.djhacker.audio.ProximityModel.create();
                eq(com.djhacker.audio.ProximityModel.Action.NONE, model.tick(input(near(), 100, true, true, .8, 1, 1)).action());
                close(.125, model.tick(in(near())).gain()); close(.125, model.tick(input(List.of(), 100, true, true, .8, 1, 1)).gain());
                for (int i = 0; i < 3; i++) model.tick(in(List.of()));
                eq(com.djhacker.audio.ProximityModel.Action.NONE, model.tick(input(List.of(), 100, true, true, .8, 1, 1)).action());
                eq(com.djhacker.audio.ProximityModel.State.ZERO_HOLD, model.tick(input(List.of(), .49, false, true, .8, 1, 1)).state());
            });
            runner.check("audio", "zero-fades-reversal-volume-not-master-squared", () -> {
                var m = com.djhacker.audio.ProximityModel.create();
                var i = new com.djhacker.audio.ProximityModel.Input(near(), .05, false, true, .8, .5, 8, 32, 0, 0, 1);
                close(.8, m.tick(i).instanceVolume());
                close(0, m.tick(new com.djhacker.audio.ProximityModel.Input(List.of(), .05, false, true, .8, .5, 8, 32, 0, 0, 1)).gain());
                close(.8, m.tick(i).instanceVolume());
                var normal = com.djhacker.audio.ProximityModel.create(); close(.125, normal.tick(in(near())).gain());
                close(.075, normal.tick(in(List.of())).gain()); close(.2, normal.tick(in(near())).gain());
            });
            runner.check("audio", "eligibility-nearest-and-switch-no-replay", () -> {
                var candidates = new ArrayList<com.djhacker.audio.ProximityModel.Candidate>();
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(A, 20, true, false, true, false, true, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(B, 30, true, false, true, false, true, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, 0, true, true, true, false, true, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, 0, false, false, true, false, true, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, 0, true, false, false, false, true, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, 0, true, false, true, true, true, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, 0, true, false, true, false, false, true));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, 0, true, false, true, false, true, false));
                candidates.add(new com.djhacker.audio.ProximityModel.Candidate(SELF, Double.NaN, true, false, true, false, true, true));
                var targets = com.djhacker.audio.ProximityModel.eligible(candidates); eq(2, targets.size());
                var model = com.djhacker.audio.ProximityModel.create();
                for (int n = 0; n < 8; n++) model.tick(in(targets)); close(.5, model.tick(in(targets)).gain());
                var engine = new FakeEngine(); engine.active = true; var audio = com.djhacker.audio.ClientAudioController.create(engine);
                audio.tick(in(targets)); audio.tick(in(List.of(new com.djhacker.audio.ProximityModel.Target(B, 8))));
                eq(1, engine.plays); eq(1, engine.maximum); audio.clearContext(); eq(0, engine.owned.size());
            });
            runner.check("audio", "inflight-grace-no-duplicate-and-reload-master-disable", () -> {
                var e = new FakeEngine(); var a = com.djhacker.audio.ClientAudioController.create(e);
                for (int n = 0; n < 20; n++) a.tick(in(near())); eq(1, e.created); // Engine still reports inactive during startup.
                e.active = true; a.tick(in(near())); a.tick(input(near(), .05, true, false, .8, 1, 1)); eq(0, e.owned.size());
                a.tick(in(near())); eq(2, e.created); a.tick(input(near(), .05, true, true, .8, 0, 1)); eq(0, e.owned.size());
                a.tick(in(near())); eq(3, e.created); a.requestEngineReload(2); a.tick(input(near(), .05, true, true, .8, 1, 2)); eq(0, e.owned.size());
                a.tick(input(near(), .05, false, true, .8, 1, 2)); eq(4, e.created); eq(1, e.maximum); a.clearContext();
            });
            runner.check("audio", "paused-invalid-values-clean-before-pause", () -> {
                for (double bad : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY, 1.01}) {
                    var e = new FakeEngine(); e.active = true; var a = com.djhacker.audio.ClientAudioController.create(e); a.tick(in(near()));
                    a.tick(input(near(), .05, true, true, bad, 1, 1)); eq(0, e.owned.size());
                    a.tick(in(near())); a.tick(input(near(), .05, true, true, .8, bad, 1)); eq(0, e.owned.size());
                }
            });
            runner.check("audio", "async-failures-latched-two-attempts-and-stale-callback", () -> {
                var e = new FakeEngine(); e.active = true; var a = com.djhacker.audio.ClientAudioController.create(e); a.tick(in(near()));
                long first = a.instanceGeneration();
                Thread callback = new Thread(() -> a.publishFailure(new com.djhacker.audio.ClientAudioController.Failure(first, 1, "failure")));
                callback.start(); callback.join(1000); ok(!callback.isAlive()); eq(1, e.owned.size()); eq(0, e.stops);
                a.tick(in(near())); eq(0, e.owned.size());
                a.tick(input(near(), 1, false, true, .8, 1, 1)); a.tick(in(near())); eq(2, e.created);
                a.publishFailure(new com.djhacker.audio.ClientAudioController.Failure(first, 1, "stale")); a.tick(in(near())); eq(1, e.owned.size());
                a.publishFailure(new com.djhacker.audio.ClientAudioController.Failure(a.instanceGeneration(), 1, "failure")); a.tick(in(near()));
                for (int n = 0; n < 100; n++) a.tick(in(near())); eq(2, e.created); eq(com.djhacker.audio.ProximityModel.State.MEDIA_FAILED, a.state());
                a.requestEngineReload(2); a.tick(input(near(), .05, false, true, .8, 1, 2)); eq(3, e.created);
                a.publishFailure(new com.djhacker.audio.ClientAudioController.Failure(a.instanceGeneration(), 1, "old-engine"));
                a.tick(input(near(), .05, false, true, .8, 1, 2)); eq(1, e.owned.size()); a.clearContext();
            });
            runner.check("audio", "zero-hold-return-reuses-instance-then-stops", () -> {
                var e = new FakeEngine(); e.active = true; var a = com.djhacker.audio.ClientAudioController.create(e);
                for (int n = 0; n < 8; n++) a.tick(in(near()));
                for (int n = 0; n < 20; n++) a.tick(in(List.of()));
                a.tick(input(List.of(), .49, false, true, .8, 1, 1)); eq(1, e.owned.size());
                a.tick(in(near())); eq(1, e.created);
                for (int n = 0; n < 3; n++) a.tick(in(List.of()));
                a.tick(input(List.of(), .49, false, true, .8, 1, 1)); eq(1, e.owned.size());
                a.tick(input(List.of(), .01, false, true, .8, 1, 1)); eq(0, e.owned.size());
                a.tick(in(near())); eq(2, e.created); a.clearContext(); eq(0, e.owned.size());
            });
            runner.check("audio", "stop-failure-does-not-treat-pending-inactive-as-retired", () -> {
                var e = new FakeEngine(); var a = com.djhacker.audio.ClientAudioController.create(e); a.tick(in(near())); e.failStop = true;
                a.clearContext(); a.retry();
                for (int n = 0; n < 200; n++) a.tick(in(near())); eq(1, e.created); eq(1, e.owned.size()); eq(2, e.stops);
                a.clearContext(); a.retry(); a.requestEngineReload(2);
                for (int n = 0; n < 200; n++) a.tick(input(near(), .05, false, true, .8, 1, 2));
                eq(1, e.created); eq(1, e.owned.size()); eq(2, e.stops); eq(com.djhacker.audio.ProximityModel.State.MEDIA_FAILED, a.state());
                e.active = true; for (int n = 0; n < 50; n++) a.tick(input(near(), .05, false, true, .8, 1, 2)); eq(1, e.created);
            });
            runner.check("audio", "startup-failure-finite-retries-explicit-unlock", () -> {
                var e = new FakeEngine(); var a = com.djhacker.audio.ClientAudioController.create(e);
                for (int n = 0; n < 200; n++) a.tick(in(near())); eq(2, e.created); eq(com.djhacker.audio.ProximityModel.State.MEDIA_FAILED, a.state());
                a.retry(); a.tick(in(near())); eq(3, e.created); a.clearContext();
            });
            runner.check("audio", "only-successful-second-stop-releases-quarantined-owner", () -> {
                var e = new FakeEngine(); var a = com.djhacker.audio.ClientAudioController.create(e); a.tick(in(near())); e.failStop = true;
                a.clearContext(); eq(1, e.created); eq(1, e.stops); eq(1, e.owned.size());
                e.failStop = false; a.retry(); eq(0, e.owned.size()); eq(2, e.stops);
                a.tick(in(near())); eq(2, e.created); a.clearContext();
            });
            runner.check("audio", "stop-exception-quarantines-owner-across-retry-reload", () -> {
                var e = new FakeEngine(); e.active = true; var a = com.djhacker.audio.ClientAudioController.create(e); a.tick(in(near())); e.failStop = true;
                a.clearContext(); a.retry(); a.requestEngineReload(2);
                for (int n = 0; n < 50; n++) a.tick(input(near(), .05, false, true, .8, 1, 2));
                eq(1, e.created); eq(1, e.owned.size()); ok(e.stops <= 2);
                // Even a later false activity result is not a cancellation acknowledgement.
                e.active = false; for (int n = 0; n < 100; n++) a.tick(input(near(), .05, false, true, .8, 1, 2));
                eq(1, e.created); eq(1, e.owned.size()); eq(2, e.stops);
            });
        }
    }
    public static final class PrivacySuggestionTests {
        private static final class DelegatingProbe extends CommandDispatcher<Object> {
            int whole, cursor; Object lastParse; int lastCursor;
            @Override public java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> getCompletionSuggestions(com.mojang.brigadier.ParseResults<Object> parse) {
                whole++; lastParse = parse; return com.mojang.brigadier.suggestion.Suggestions.empty();
            }
            @Override public java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> getCompletionSuggestions(com.mojang.brigadier.ParseResults<Object> parse, int cursor) {
                this.cursor++; lastParse = parse; lastCursor = cursor; return com.mojang.brigadier.suggestion.Suggestions.empty();
            }
        }
        public static void run(Runner runner) {
            runner.check("privacy", "retained-server-provider-both-overloads-cached-full-input", () -> {
                var original = new CommandDispatcher<Object>(); AtomicInteger asks = new AtomicInteger();
                for (String alias : ALIASES) original.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal(alias)
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, String>argument("serverTarget", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .suggests((context, builder) -> { asks.incrementAndGet(); return builder.suggest("SERVER_REQUEST").buildFuture(); })));
                ReportCommandTree.register(original, ALIASES, (source, tail) -> 1);
                Object source = new Object();
                var cached = original.parse("report Alice PRIVATE_REASON", source);
                original.getCompletionSuggestions(original.parse("report A", source), 8).join(); ok(asks.get() > 0); asks.set(0);
                var wrapped = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, ALIASES); ok(wrapped.getRoot() == original.getRoot());
                for (String alias : ALIASES) for (String suffix : List.of("", " ", " Alice PRIVATE_REASON", " Alice @a \"secret\"")) {
                    var parse = original.parse(alias + suffix, source);
                    ok(wrapped.getCompletionSuggestions(parse).join().isEmpty());
                    for (int cursor : new int[]{0, 1, alias.length(), parse.getReader().getString().length()}) ok(wrapped.getCompletionSuggestions(parse, cursor).join().isEmpty());
                }
                ok(wrapped.getCompletionSuggestions(cached, 1).join().isEmpty());
                var slash = new com.mojang.brigadier.StringReader("/report Alice PRIVATE_REASON"); slash.skip();
                ok(wrapped.getCompletionSuggestions(original.parse(slash, source), 1).join().isEmpty()); eq(0, asks.get());
                eq(1, wrapped.execute("report Alice PRIVATE_REASON", source));
            });
            runner.check("privacy", "nonlocal-delegates-captured-original-exact-overload", () -> {
                var original = new DelegatingProbe(); var wrapper = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(original, ALIASES);
                for (String nonlocal : List.of("reporter Alice", "jbfoo Alice", "other secret", " report Alice", "REPORT Alice", "report\tAlice")) {
                    var parse = original.parse(nonlocal, new Object()); int beforeWhole = original.whole, beforeCursor = original.cursor;
                    wrapper.getCompletionSuggestions(parse).join(); eq(beforeWhole + 1, original.whole); eq(beforeCursor, original.cursor); ok(original.lastParse == parse);
                    wrapper.getCompletionSuggestions(parse, 1).join(); eq(beforeCursor + 1, original.cursor); eq(1, original.lastCursor); ok(original.lastParse == parse);
                }
                ok(wrapper.guards(ALIASES)); ok(!wrapper.guards(List.of("custom")));
            });
            runner.check("privacy", "server-refresh-requires-new-wrapper-while-cached-parse-stays-guarded", () -> {
                var old = new DelegatingProbe(); var fresh = new DelegatingProbe();
                var cached = old.parse("report Alice SECRET", new Object());
                var first = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(old, ALIASES);
                var afterRefresh = new com.djhacker.command.ClientCommands.PrivacyDispatcher<>(fresh, ALIASES);
                ok(first.getRoot() != afterRefresh.getRoot()); ok(afterRefresh.getRoot() == fresh.getRoot());
                afterRefresh.getCompletionSuggestions(cached).join(); afterRefresh.getCompletionSuggestions(cached, 0).join(); eq(0, fresh.whole); eq(0, fresh.cursor);
            });
        }
    }
    public static final class ResourceContractTests {
        private static final Path RES = Path.of("src/main/resources/assets/djhacker");
        private static Map<String, String> language(String locale) throws Exception {
            Map<String, String> values = new LinkedHashMap<>();
            try (var reader = new com.google.gson.stream.JsonReader(Files.newBufferedReader(RES.resolve("lang/" + locale + ".json"), StandardCharsets.UTF_8))) {
                reader.setLenient(false); reader.beginObject();
                while (reader.hasNext()) { String key = reader.nextName(); eq(com.google.gson.stream.JsonToken.STRING, reader.peek()); String value = reader.nextString(); ok(!value.isBlank()); ok(values.putIfAbsent(key, value) == null); }
                reader.endObject(); eq(com.google.gson.stream.JsonToken.END_DOCUMENT, reader.peek());
            }
            return values;
        }
        private static List<String> placeholders(String value) {
            List<String> out = new ArrayList<>();
            var matcher = java.util.regex.Pattern.compile("%(?:[0-9]+\\$)?[sdf]|%%").matcher(value);
            while (matcher.find()) if (!matcher.group().equals("%%")) out.add(matcher.group());
            return out;
        }
        public static void run(Runner runner) {
            runner.check("resources", "bilingual-exact-keys-arity-and-production-literals", () -> {
                var en = language("en_us"); var zh = language("zh_cn"); eq(en.keySet(), zh.keySet()); ok(en.size() >= 70);
                for (String key : en.keySet()) eq(placeholders(en.get(key)), placeholders(zh.get(key)));
                for (String key : List.of("alias.invalid", "alias.empty", "command.stale_context", "command.unknown_scope", "command.no_player", "command.usage", "command.invalid_username", "command.self", "store.clean", "store.pending", "store.failed", "store.protected", "store.flush_timeout", "report.removed", "report.cleared")) {
                    ok(en.containsKey("djhacker." + key)); eq(List.of(), placeholders(en.get("djhacker." + key)));
                }
                for (String key : List.of("report.added", "report.pending", "report.updated", "report.existing", "report.rejected")) eq(List.of("%s"), placeholders(en.get("djhacker." + key)));
                for (String state : List.of("idle", "start_requested", "playing", "zero_hold", "suspended", "media_failed")) ok(en.containsKey("djhacker.audio." + state));
                var keyPattern = java.util.regex.Pattern.compile("\"(djhacker\\.[a-z_]+(?:\\.[a-z_]+)+)\"");
                try (var paths = Files.walk(Path.of("src/main/java/com/djhacker"))) {
                    for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                        var matcher = keyPattern.matcher(Files.readString(path)); while (matcher.find()) ok(en.containsKey(matcher.group(1)));
                    }
                }
                ok(en.get("djhacker.store.protected").contains("Memory only")); ok(zh.get("djhacker.store.protected").contains("原文件受保护"));
            });
            runner.check("resources", "single-streamed-sound-no-extra-volume-factor", () -> {
                var root = com.google.gson.JsonParser.parseString(Files.readString(RES.resolve("sounds.json"))).getAsJsonObject(); eq(Set.of("big_brother"), root.keySet());
                var event = root.getAsJsonObject("big_brother"); eq(Set.of("sounds"), event.keySet());
                var sounds = event.getAsJsonArray("sounds"); eq(1, sounds.size()); var sound = sounds.get(0).getAsJsonObject();
                eq("djhacker:big_brother", sound.get("name").getAsString()); ok(sound.get("stream").getAsBoolean());
                if (sound.has("volume")) eq(1.0, sound.get("volume").getAsDouble()); if (sound.has("pitch")) eq(1.0, sound.get("pitch").getAsDouble());
                eq(Set.of("name", "stream"), sound.keySet());
            });
            runner.check("resources", "preserved-real-vorbis-header-and-sha256", () -> {
                Path ogg = RES.resolve("sounds/big_brother.ogg"); byte[] header;
                try (var in = Files.newInputStream(ogg)) { header = in.readNBytes(64); }
                eq("OggS", new String(header, 0, 4, StandardCharsets.US_ASCII));
                String first = new String(header, StandardCharsets.ISO_8859_1); ok(first.contains("\u0001vorbis"));
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                try (var in = new java.security.DigestInputStream(Files.newInputStream(ogg), digest)) { in.transferTo(java.io.OutputStream.nullOutputStream()); }
                eq("089a5190a9987c191ad80d1a6ec16ce013a744f6da40db5d161b82cca89bc23f", java.util.HexFormat.of().formatHex(digest.digest()));
            });
            runner.check("resources", "client-only-no-network-global-stop-or-injection", () -> {
                String root = Files.readString(Path.of("src/main/java/com/djhacker/DjHacker.java")); ok(root.contains("dist = Dist.CLIENT")); ok(root.contains("new DjHackerScreen(parent, runtime)"));
                try (var paths = Files.walk(Path.of("src/main/java/com/djhacker"))) {
                    for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                        String code = Files.readString(path);
                        for (String forbidden : List.of("sendChat(", "sendCommand(", "sendUnsignedCommand(", "ServerboundCommandSuggestionPacket", "java.net.http", "java.lang.reflect", "org.spongepowered.asm", "stopAll(")) ok(!code.contains(forbidden));
                    }
                }
                String runtime = Files.readString(Path.of("src/main/java/com/djhacker/client/ClientRuntime.java"));
                for (String hook : List.of("ScreenEvent.Init.Pre", "ScreenEvent.KeyPressed.Pre", "ScreenEvent.CharacterTyped.Pre", "ScreenEvent.MouseButtonPressed.Pre")) ok(runtime.contains(hook));
                ok(runtime.contains("player.isAlive()")); ok(runtime.contains("!mc.player.isRemoved()")); ok(runtime.contains("catch (RuntimeException ex)"));
                String sound = Files.readString(Path.of("src/main/java/com/djhacker/audio/DjSoundInstance.java"));
                for (String property : List.of("extends AbstractSoundInstance implements TickableSoundInstance", "SoundSource.MASTER", "relative = true", "Attenuation.NONE", "looping = true", "canStartSilent()")) ok(sound.contains(property));
                ok(!sound.contains("getSoundSourceVolume"));
            });
            runner.check("config", "immutable-snapshots-validation-and-unloaded-silence-boundary", () -> {
                var d = com.djhacker.config.ClientConfig.DEFAULTS; ok(com.djhacker.config.ClientConfig.valid(d));
                var aliases = new ArrayList<>(ALIASES); var s = new com.djhacker.config.ClientConfig.Settings(true, .8, aliases, 8, 32, .4, 1); aliases.clear(); eq(ALIASES, s.aliases());
                expect(UnsupportedOperationException.class, () -> s.aliases().add("other"));
                for (double bad : new double[]{-1, 1.1, Double.NaN, Double.POSITIVE_INFINITY}) ok(!com.djhacker.config.ClientConfig.valid(new com.djhacker.config.ClientConfig.Settings(true, bad, ALIASES, 8, 32, .4, 1)));
                ok(!com.djhacker.config.ClientConfig.valid(new com.djhacker.config.ClientConfig.Settings(true, .8, ALIASES, 32, 8, .4, 1)));
                ok(!com.djhacker.config.ClientConfig.valid(new com.djhacker.config.ClientConfig.Settings(true, .8, List.of("bad alias"), 8, 32, .4, 1)));
                ok(!com.djhacker.config.ClientConfig.valid(new com.djhacker.config.ClientConfig.Settings(true, .8, ALIASES, 8, 32, Double.NaN, 1)));
                var live = new com.djhacker.config.ClientConfig.Live(); ok(!live.loaded()); eq(d, live.snapshot());
                expect(IllegalStateException.class, () -> live.update(d)); live.publishLoaded(); ok(!live.loaded()); live.flush(); eq(com.djhacker.config.ClientConfig.SaveState.CLEAN, live.saveState());
            });
            runner.check("config", "source-lifecycle-single-save-no-recursive-save-in-listener", () -> {
                String config = Files.readString(Path.of("src/main/java/com/djhacker/config/ClientConfig.java"));
                String publish = config.substring(config.indexOf("public synchronized void publishLoaded()"), config.indexOf("public synchronized void unload()"));
                ok(publish.contains("SPEC.isLoaded()")); ok(!publish.contains("SPEC.save()"));
                eq(1, config.split("SPEC\\.save\\(\\)", -1).length - 1); ok(config.contains("300_000_000L"));
                String runtime = Files.readString(Path.of("src/main/java/com/djhacker/client/ClientRuntime.java"));
                ok(runtime.contains("event.getConfig().getSpec() == ClientConfig.SPEC")); ok(runtime.contains("context::get"));
                ok(runtime.indexOf("config.flush(); enqueueFinal();", runtime.indexOf("onShutdown")) < runtime.indexOf("store.close(Duration.ofSeconds(5))"));
                ok(!runtime.contains("store.load().status()"));
            });
            runner.check("ui-model", "scope-search-pagination-and-pending-not-UUID", () -> {
                var book = ReportBook.create(); book.markBound(S, A, "Alice", T); book.markPending(S, "Bob", T); book.markBound(S2, B, "Other", T);
                var q = new com.djhacker.ui.ReportsScreen.Query(Optional.of(S), "", 0, 1);
                var page = com.djhacker.ui.ReportsScreen.select(book.snapshot(), q); eq(2, page.totalPages()); eq(1, page.rows().size()); eq(Optional.of(A), page.rows().getFirst().uuid());
                var pending = com.djhacker.ui.ReportsScreen.select(book.snapshot(), new com.djhacker.ui.ReportsScreen.Query(Optional.of(S), "BOB", 0, 10));
                eq(1, pending.rows().size()); ok(pending.rows().getFirst().pending()); ok(pending.rows().getFirst().uuid().isEmpty());
                var uuid = com.djhacker.ui.ReportsScreen.select(book.snapshot(), new com.djhacker.ui.ReportsScreen.Query(Optional.of(S), A.toString(), 0, 10)); eq(1, uuid.rows().size());
                eq(List.of(S, S2), page.scopes()); eq(T.toString(), pending.rows().getFirst().reportedAt());
                eq(0, com.djhacker.ui.ReportsScreen.select(book.snapshot(), new com.djhacker.ui.ReportsScreen.Query(Optional.of(S2), "Alice", 0, 10)).rows().size());
            });
        }
    }
    public static void runCore(Runner runner) { CommandTreeTests.run(runner); IdentityStoreTests.run(runner); }
    private static void ok(boolean value) { if (!value) throw new AssertionError("Condition was false"); }
    private static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + " but got " + actual);
    }
    private static void bytes(byte[] expected, byte[] actual) { ok(Arrays.equals(expected, actual)); }
    private static void expect(Class<? extends Throwable> type, Check check) throws Exception {
        try { check.run(); } catch (Exception | AssertionError failure) { if (type.isInstance(failure)) return; throw failure; }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
    private static ScopeKey scope(String address) { return ScopeKey.standardFactory().server(address).orElseThrow(); }
    private static ReportService.Profile profile(UUID uuid, String name) { return new ReportService.Profile(uuid, name); }
    private static ReportBook.ScopeReports entries(ReportBook book) {
        return book.snapshot().scopes().getOrDefault(S, new ReportBook.ScopeReports(List.of(), List.of()));
    }
    private static Path directory() throws IOException { Files.createDirectories(WORK); return Files.createTempDirectory(WORK, "core-"); }
    private static final class RecordingStore implements ReportStore {
        final List<ReportBook.Snapshot> snapshots = new ArrayList<>(); boolean fail;
        @Override public Loaded load() { return new Loaded(ReportBook.emptySnapshot(), status()); }
        @Override public void enqueue(ReportBook.Snapshot snapshot) { if (fail) throw new IllegalStateException("injected"); snapshots.add(snapshot); }
        @Override public List<Completion> drainCompletions() { return List.of(); }
        @Override public Status status() { return new Status(snapshots.isEmpty() ? SaveState.CLEAN : SaveState.PENDING,
                snapshots.isEmpty() ? 0 : snapshots.getLast().revision(), 0, "djhacker.store.pending"); }
        @Override public boolean flush(Duration timeout) { return snapshots.isEmpty(); }
        @Override public void close() {}
    }
    private static final class UseCase {
        final ReportBook book = ReportBook.create(); final RecordingStore store = new RecordingStore();
        final AtomicReference<ReportService.Context> current = new AtomicReference<>();
        final ReportService.Local service = ReportService.create(book, store, current::get);
        UseCase() { publish(List.of(profile(A, "Alice")), T); }
        ReportService.Context publish(List<ReportService.Profile> profiles, Instant at) {
            ReportService.Context context = new ReportService.Context(Optional.of(S), Optional.of(profile(SELF, "LocalSelf")), profiles, at);
            current.set(context); return context;
        }
    }
    public static final class CommandTreeTests {
        private record Row(String name, String suffix, int result, ReportBook.Change change) {}
        public static void run(Runner r) {
            List<Row> rows = List.of(new Row("root", "", 0, REJECTED), new Row("single-space", " ", 0, REJECTED),
                    new Row("spaces", "   ", 0, REJECTED), new Row("mixed-tail-space", " \t", 0, REJECTED),
                    new Row("valid", " Alice", 1, ADDED), new Row("tail-space", " Alice ", 1, ADDED),
                    new Row("ignored-reason", "  Alice  SECRET_REASON \"quoted\" @a", 1, ADDED),
                    new Row("selector", " @a reason", 0, REJECTED), new Row("quoted-name", " \"Alice\"", 0, REJECTED),
                    new Row("long-name", " abcdefghijklmnopq", 0, REJECTED), new Row("invalid-name", " bad-name", 0, REJECTED), new Row("self", " LocalSelf", 0, REJECTED),
                    new Row("pending", " Unknown SECRET_REASON", 1, PENDING));
            for (int copies : new int[]{0, 1, 2}) for (String alias : ALIASES) for (Row row : rows) {
                r.check("commands", copies + "/" + alias + "/" + row.name(), () -> {
                    UseCase f = new UseCase(); AtomicInteger calls = new AtomicInteger();
                    AtomicReference<ReportService.Outcome> outcome = new AtomicReference<>();
                    CommandDispatcher<Object> tree = tree(copies, f, calls, outcome);
                    eq(3, tree.getRoot().getChildren().size());
                    for (String root : ALIASES) eq(1, tree.getRoot().getChild(root).getChildren().size());
                    eq(row.result(), tree.execute(alias + row.suffix(), new Object())); eq(row.change(), outcome.get().change().change());
                    long revision = f.book.snapshot().revision();
                    eq(row.result(), tree.execute(alias + row.suffix(), new Object())); eq(2, calls.get());
                    eq(revision, f.book.snapshot().revision());
                    if (row.result() == 1) { eq(EXISTING, outcome.get().change().change()); eq(1, outcome.get().feedback().size()); }
                    ok(!ReportJson.gson().encode(f.book.snapshot()).contains("SECRET_REASON"));
                });
            }
            for (int copies : new int[]{0, 1, 2}) for (String input : List.of("reporter Alice", "jbfoo Alice", "other Alice", " report Alice", "report\tAlice", "Report Alice", "hello world")) {
                r.check("commands", "nonmatch-" + copies + "-" + input, () -> {
                    AtomicInteger calls = new AtomicInteger(); CommandDispatcher<Object> tree = tree(copies, new UseCase(), calls, new AtomicReference<>());
                    try { tree.execute(input, new Object()); throw new AssertionError("Unexpected local match"); }
                    catch (CommandSyntaxException error) {
                        ok(error.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand()
                                || error.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownArgument());
                    }
                    eq(0, calls.get());
                });
            }
            r.check("aliases", "normalization-and-invalid", () -> {
                eq(List.of("report", "jb", "jvbao"), AliasRules.standard().normalize(List.of(" /REPORT ", "jb", "report", "jvbao", "/Jb")).aliases());
                ok(!AliasRules.standard().normalize(List.of("bad alias", "@a", "/", "")).valid());
                ok(!AliasRules.standard().normalize(Arrays.asList(null, "report")).valid());
                for (String good : List.of("A", "a_b9", "A".repeat(16))) ok(AliasRules.standard().validUsername(good));
                for (String bad : List.of("", "a".repeat(17), "@a", "\"Alice\"", "bad-name")) ok(!AliasRules.standard().validUsername(bad));
                ok(AliasRules.isAliasRoot("/report Alice", ALIASES)); ok(AliasRules.isAliasRoot("report ", ALIASES));
                for (String bad : List.of("reporter", "jbfoo Alice", " report Alice", "report\tAlice", "/other", "//report")) ok(!AliasRules.isAliasRoot(bad, ALIASES));
            });
            r.check("aliases", "pending-registration-freeze-reconnect", () -> {
                AliasRules.SessionAliases session = new AliasRules.SessionAliases(); Object connection = new Object();
                session.configure(List.of("report")); eq(List.of("report"), session.forRegistration());
                session.configure(List.of("jb")); eq(List.of("report"), session.begin(connection));
                eq(List.of("report"), session.forRegistration()); eq(List.of("report"), session.begin(connection));
                session.end(); eq(List.of(), session.active()); eq(List.of("jb"), session.forRegistration());
                eq(List.of("jb"), session.begin(new Object()));
            });
        }
        private static CommandDispatcher<Object> tree(int copies, UseCase f, AtomicInteger calls, AtomicReference<ReportService.Outcome> result) {
            CommandDispatcher<Object> tree = new CommandDispatcher<>();
            ReportCommandTree.register(tree, ALIASES, (source, tail) -> { calls.incrementAndGet(); ReportService.Outcome out = f.service.report(tail); result.set(out); return out.commandResult(); });
            for (int i = 0; i < copies; i++) { CommandDispatcher<Object> next = new CommandDispatcher<>(); copy(tree.getRoot(), next.getRoot()); tree = next; }
            return tree;
        }
        /** Exact NeoForge ClientCommandHandler.copy algorithm, including fresh map per recursion. */
        private static <S> void copy(CommandNode<S> source, CommandNode<S> destination) {
            Map<CommandNode<S>, CommandNode<S>> nodes = new IdentityHashMap<>(); nodes.put(source, destination);
            for (CommandNode<S> child : source.getChildren()) destination.addChild(nodes.computeIfAbsent(child, inner -> {
                ArgumentBuilder<S, ?> builder = inner.createBuilder(); CommandNode<S> copied = builder.build(); copy(inner, copied); return copied;
            }));
        }
    }
    public static final class IdentityStoreTests {
        public static void run(Runner r) {
            r.check("scope", "host-idn-ipv6-path-isolation", () -> {
                eq(scope("Example.ORG"), scope("example.org:25565")); eq(S, scope("example.org.")); eq(S, scope("example.org:025565"));
                ok(ScopeKey.standardFactory().server("example.org..").isEmpty()); ok(ScopeKey.standardFactory().server("host:99999999999999999999").isEmpty());
                eq(scope("BÜCHER.example"), scope("xn--bcher-kva.example"));
                eq(scope("[2001:DB8::1]"), scope("2001:db8:0:0:0:0:0:1"));
                eq(scope("[::ffff:192.0.2.1]"), scope("[0:0:0:0:0:ffff:c000:201]"));
                ok(!S.equals(S2)); ok(!S.equals(scope("127.0.0.1"))); ok(!scope("[::1]:25566").equals(scope("[::1]")));
                ScopeKey.Factory factory = ScopeKey.standardFactory();
                eq(factory.singleplayer(WORK.resolve("world-one/../world-one")), factory.singleplayer(WORK.resolve("world-one")));
                ok(!factory.singleplayer(WORK.resolve("world-one")).equals(factory.singleplayer(WORK.resolve("world-two"))));
                ok(factory.singleplayer(null).isEmpty()); ok(factory.singleplayer(Path.of("")).isEmpty());
                eq(Optional.of(S), ScopeKey.parse(S.value())); ok(ScopeKey.parse("server:EXAMPLE.org:25565").isEmpty());
                for (String bad : List.of("", " ", "bad host", "host:0", "host:65536", "host:-1", "[::1", "[gg::]", "[::1%zone]", "host:abc")) ok(factory.server(bad).isEmpty());
            });
            r.check("book", "uuid-rename-clock-rollback-and-no-name-migration", () -> {
                ReportBook book = ReportBook.create(); book.markBound(S, A, "Alice", T); long revision = book.snapshot().revision();
                eq(EXISTING, book.markBound(S, A, "Alice", T.minusSeconds(50)).change()); eq(revision, book.snapshot().revision());
                book.rename(S, A, "Renamed"); book.markBound(S, B, "Alice", T.plusSeconds(1));
                eq(2, entries(book).reports().size()); eq(T, entries(book).reports().getFirst().reportedAt());
                eq(A, entries(book).reports().getFirst().uuid()); eq("Renamed", entries(book).reports().getFirst().name());
                eq(EXISTING, book.markPending(S, "renamed", T).change()); ok(entries(book).pending().isEmpty());
                book.markPending(S, "Unknown", T); revision = book.snapshot().revision();
                eq(EXISTING, book.markPending(S, "UNKNOWN", T.minusSeconds(90)).change()); eq(revision, book.snapshot().revision()); eq(T, entries(book).pending().getFirst().reportedAt());
            });
            r.check("book", "merge-deep-snapshot-removals-fixed-scope", () -> {
                ReportBook book = ReportBook.create(); book.markBound(S, A, "Alice", T); book.markPending(S, "Other", T.minusSeconds(10));
                ReportBook.Snapshot frozen = book.snapshot(); long before = frozen.revision(); book.bind(S, "other", A, "Renamed");
                eq(before + 1, book.snapshot().revision()); eq(T.minusSeconds(10), entries(book).reports().getFirst().reportedAt()); ok(entries(book).pending().isEmpty());
                eq("Alice", frozen.scopes().get(S).reports().getFirst().name()); eq(1, frozen.scopes().get(S).pending().size());
                expect(UnsupportedOperationException.class, () -> frozen.scopes().clear()); expect(UnsupportedOperationException.class, () -> frozen.scopes().get(S).reports().clear());
                book.markBound(S2, B, "Bob", T); book.markPending(S, "Temp", T); eq(REMOVED, book.removePending(S, "TEMP").change());
                eq(CLEARED, book.clear(S2).change()); ok(book.snapshot().scopes().containsKey(S)); eq(REMOVED, book.removeBound(S, A).change());
                eq(REJECTED, book.markPending(null, "Unknown", T).change());
            });
            r.check("identity", "pending-ambiguity-uuid-dedup-self", () -> {
                UseCase f = new UseCase(); f.publish(List.of(), T); eq(PENDING, f.service.report("Alice private reason").change().change());
                f.publish(List.of(profile(A, "Alice"), profile(B, "ALICE")), T.plusSeconds(1)); f.service.reconcile(f.current.get());
                eq(1, entries(f.book).pending().size()); ok(entries(f.book).reports().isEmpty());
                f.publish(List.of(profile(A, "Alice"), profile(A, "ALICE")), T.plusSeconds(2)); f.service.reconcile(f.current.get());
                eq(1, entries(f.book).reports().size()); ok(entries(f.book).pending().isEmpty()); eq(T, entries(f.book).reports().getFirst().reportedAt());
                f.publish(List.of(profile(SELF, "OtherSelf")), T); eq(0, f.service.report("OtherSelf").commandResult()); eq(0, f.service.report("localself").commandResult());
            });
            r.check("identity", "ambiguous-report-and-pending-cannot-bind-self", () -> {
                UseCase ambiguous = new UseCase(); ambiguous.publish(List.of(profile(A, "Alice"), profile(B, "ALICE")), T);
                eq(PENDING, ambiguous.service.report("alice").change().change()); ok(entries(ambiguous.book).reports().isEmpty());
                UseCase self = new UseCase(); self.publish(List.of(), T); eq(PENDING, self.service.report("OtherSelf").change().change());
                self.publish(List.of(profile(SELF, "OtherSelf")), T); self.service.reconcile(self.current.get());
                eq(1, entries(self.book).pending().size()); ok(entries(self.book).reports().isEmpty());
                self.current.set(new ReportService.Context(Optional.of(S), Optional.empty(), List.of(profile(A, "OtherSelf")), T));
                eq(0, self.service.report("OtherSelf").commandResult()); self.service.reconcile(self.current.get()); ok(entries(self.book).reports().isEmpty());
            });
            r.check("identity", "rename-new-owner-stale-context-and-memory-queue", () -> {
                UseCase f = new UseCase(); f.service.report("Alice SECRET_REASON"); ReportBook.Snapshot queued = f.store.snapshots.getFirst();
                ReportService.Context old = f.current.get(); f.publish(List.of(profile(A, "Renamed"), profile(B, "Alice")), T.plusSeconds(1)); f.service.reconcile(f.current.get());
                eq(1, entries(f.book).reports().size()); eq("Renamed", entries(f.book).reports().getFirst().name());
                f.service.report("Alice"); eq(2, entries(f.book).reports().size()); eq("Alice", queued.scopes().get(S).reports().getFirst().name());
                long before = f.book.snapshot().revision(); eq(0, f.service.report(old, "Unknown").commandResult()); eq(before, f.book.snapshot().revision());
                f.publish(List.of(), T); eq(EXISTING, f.service.report("Renamed").change().change()); ok(entries(f.book).pending().isEmpty());
                f.current.set(new ReportService.Context(Optional.of(S2), Optional.of(profile(SELF, "LocalSelf")), List.of(profile(B, "Unknown")), T));
                f.service.reconcile(old); ok(!f.book.snapshot().scopes().containsKey(S2));
                f.publish(List.of(), T); f.store.fail = true; ReportService.Outcome failed = f.service.report("Unknown SECRET_REASON");
                eq(PENDING, failed.change().change()); eq("djhacker.store.failed", failed.feedback().getLast().translationKey()); eq(1, entries(f.book).pending().size());
                ok(!ReportJson.gson().encode(f.book.snapshot()).contains("SECRET_REASON"));
                f.current.set(new ReportService.Context(Optional.empty(), Optional.empty(), List.of(), T)); eq(0, f.service.report("Unknown").commandResult());
            });
            r.check("json", "multi-scope-roundtrip-no-reason-or-revision", () -> {
                ReportBook book = ReportBook.create(); book.markBound(S, A, "Alice", T); book.markPending(S2, "UNKNOWN", T.plusSeconds(1));
                String encoded = ReportJson.gson().encode(book.snapshot()); ReportBook.Snapshot decoded = ReportJson.gson().decode(encoded);
                eq(book.snapshot().scopes(), decoded.scopes()); eq(0L, decoded.revision()); ok(!encoded.contains("reason")); ok(!encoded.contains("revision"));
                eq(2, ReportJson.gson().decode(document(bound(A) + "," + bound(B), "")).scopes().get(S).reports().size());
            });
            for (String bad : malformed()) r.check("json-protected", "case-" + Integer.toHexString(bad.hashCode()), () -> {
                expect(IOException.class, () -> ReportJson.gson().decode(bad)); protection(bad.getBytes(StandardCharsets.UTF_8));
            });
            r.check("store", "malformed-utf8-world-path-is-protected", () -> {
                ReportBook book = ReportBook.create(); ScopeKey world = ScopeKey.standardFactory().singleplayer(WORK.resolve("utf8-X")).orElseThrow(); book.markBound(world, A, "Alice", T);
                String[] parts = ReportJson.gson().encode(book.snapshot()).split("utf8-X", -1); eq(2, parts.length);
                ByteArrayOutputStream raw = new ByteArrayOutputStream(); raw.write(parts[0].getBytes(StandardCharsets.UTF_8)); raw.write(new byte[]{(byte) 0xc3, 0x28}); raw.write(parts[1].getBytes(StandardCharsets.UTF_8)); protection(raw.toByteArray());
            });
            for (boolean move : new boolean[]{false, true}) r.check("store", move ? "atomic-move-failure-old-disk" : "write-failure-old-disk", () -> fault(move));
            r.check("store", "serial-old-ack-latest-revision-flush", IdentityStoreTests::serial);
            r.check("store", "bounded-close-stops-acceptance", IdentityStoreTests::boundedClose);
        }
        private static String bound(UUID uuid) { return "{\"uuid\":\"" + uuid + "\",\"name\":\"Alice\",\"reportedAt\":\"" + T + "\"}"; }
        private static String document(String reports, String pending) {
            return "{\"schemaVersion\":1,\"scopes\":{\"" + S.value() + "\":{\"reports\":[" + reports + "],\"pending\":[" + pending + "]}}}";
        }
        private static List<String> malformed() {
            String valid = document(bound(A), ""), pending = "{\"pendingName\":\"Alice\",\"reportedAt\":\"" + T + "\"}";
            String scopeBody = "\"" + S.value() + "\":{\"reports\":[],\"pending\":[]}";
            return List.of("", "{", valid.substring(0, valid.length() - 1), valid + "{}", valid.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                    valid.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""), "{\"schemaVersion\":1,\"schemaVersion\":1,\"scopes\":{}}", "{\"schemaVersion\":1,\"scopes\":[]}",
                    "{\"schemaVersion\":1,\"scopes\":{},\"reason\":\"not-permitted\"}", valid.replace(A.toString(), "1-1-1-1-1"), valid.replace(A.toString(), A.toString().toUpperCase(Locale.ROOT)),
                    valid.replace(T.toString(), "not-time"), valid.replace(T.toString(), "2025-01-01T00:00:00+00:00"), valid.replace("\"name\":\"Alice\"", "\"name\":42"),
                    valid.replace(S.value(), "server:EXAMPLE.org:25565"), valid.replace("\"pending\":[]", "\"pending\":null"), document(bound(A) + "," + bound(A), ""), document("", pending + "," + pending.replace("Alice", "alice")),
                    "{\"schemaVersion\":1}", "{\"schemaVersion\":1,\"scopes\":{" + scopeBody + "," + scopeBody + "}}",
                    valid.replace("\"name\":\"Alice\"", "\"name\":\"Alice\",\"name\":\"Alice\""), valid.replace("\"name\":\"Alice\"", "\"name\":\"Alice\",\"reason\":\"private\""));
        }
        private static void protection(byte[] original) throws Exception {
            Path target = directory().resolve("reports.json"); Files.write(target, original); FaultFiles files = new FaultFiles();
            try (ReportStore.Atomic store = ReportStore.open(target, files, ReportJson.gson())) {
                eq(ReportStore.SaveState.PROTECTED, store.status().state()); ReportBook book = ReportBook.from(store.load().snapshot()); book.markBound(S, A, "Alice", T);
                store.enqueue(book.snapshot()); store.retry(); ok(!store.flush(Duration.ofMillis(50))); eq(-1L, store.status().savedRevision());
                store.load(); eq(1, files.reads.get()); eq(0, files.writes.get()); eq(0, files.moves.get()); bytes(original, Files.readAllBytes(target)); ok(store.drainCompletions().stream().noneMatch(ReportStore.Completion::saved));
            }
            bytes(original, Files.readAllBytes(target));
        }
        private static void fault(boolean move) throws Exception {
            Path target = directory().resolve("reports.json"), foreign = target.resolveSibling(".djhacker-reports-foreign.tmp");
            ReportBook initial = ReportBook.create(); initial.markBound(S, A, "Alice", T); byte[] old = ReportJson.gson().encode(initial.snapshot()).getBytes(StandardCharsets.UTF_8);
            Files.write(target, old); byte[] marker = new byte[]{1, 2, 3}; Files.write(foreign, marker); FaultFiles files = new FaultFiles(); files.failWrite = !move; files.failMove = move;
            try (ReportStore.Atomic store = ReportStore.open(target, files, ReportJson.gson())) {
                ReportBook book = ReportBook.from(store.load().snapshot()); book.markPending(S, "Bob", T); store.enqueue(book.snapshot());
                ok(!store.flush(Duration.ofSeconds(3))); eq(ReportStore.SaveState.FAILED, store.status().state()); bytes(old, Files.readAllBytes(target)); eq(1, entries(book).pending().size());
                store.drainCompletions(); ok(!store.flush(Duration.ZERO)); eq(1, files.writes.get());
                for (Path temporary : files.temporaries) ok(!Files.exists(temporary)); bytes(marker, Files.readAllBytes(foreign));
                files.failWrite = false; files.failMove = false; store.retry(); ok(store.flush(Duration.ofSeconds(3)));
                eq(book.snapshot().scopes(), ReportJson.gson().decode(Files.readString(target)).scopes()); eq(book.snapshot().revision(), store.status().savedRevision());
            }
        }
        private static void serial() throws Exception {
            Path target = directory().resolve("reports.json"); Gate first = new Gate(), second = new Gate(); FaultFiles files = new FaultFiles(Map.of(1, first, 2, second));
            try (ReportStore.Atomic store = ReportStore.open(target, files, ReportJson.gson())) {
                eq(ReportStore.SaveState.CLEAN, store.status().state()); ok(store.load().snapshot().scopes().isEmpty()); eq(0, files.reads.get());
                ReportBook book = ReportBook.from(store.load().snapshot()); book.markBound(S, A, "Alice", T); ReportBook.Snapshot one = book.snapshot(); store.enqueue(one); first.awaitEntry();
                book.markPending(S, "Bob", T); ReportBook.Snapshot two = book.snapshot(); store.enqueue(two); eq(1L, second.entered.getCount());
                first.release.countDown(); second.awaitEntry(); eq(one.revision(), store.status().savedRevision()); eq(two.revision(), store.status().dirtyRevision()); eq(ReportStore.SaveState.PENDING, store.status().state());
                eq(one.scopes(), ReportJson.gson().decode(Files.readString(target)).scopes()); ok(store.drainCompletions().stream().anyMatch(c -> c.saved() && c.revision() == one.revision()));
                ok(!store.flush(Duration.ZERO)); second.release.countDown(); ok(store.flush(Duration.ofSeconds(3))); eq(ReportStore.SaveState.CLEAN, store.status().state());
                eq(two.revision(), store.status().savedRevision()); eq(two.scopes(), ReportJson.gson().decode(Files.readString(target)).scopes()); eq(2, files.writes.get());
            } finally { first.release.countDown(); second.release.countDown(); }
        }
        private static void boundedClose() throws Exception {
            Gate gate = new Gate(); FaultFiles files = new FaultFiles(Map.of(1, gate)); ReportStore.Atomic store = ReportStore.open(directory().resolve("reports.json"), files, ReportJson.gson());
            try {
                ReportBook book = ReportBook.create(); book.markBound(S, A, "Alice", T); store.enqueue(book.snapshot()); gate.awaitEntry(); long started = System.nanoTime();
                ok(!store.close(Duration.ofMillis(20))); ok(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2)); eq(ReportStore.SaveState.PENDING, store.status().state()); eq("djhacker.store.flush_timeout", store.status().messageKey());
                expect(IllegalStateException.class, () -> store.enqueue(book.snapshot())); gate.release.countDown(); ok(store.flush(Duration.ofSeconds(3)));
            } finally { gate.release.countDown(); store.close(Duration.ofSeconds(3)); }
        }
    }
    private static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        void awaitEntry() throws InterruptedException { ok(entered.await(3, TimeUnit.SECONDS)); }
        void block() throws IOException {
            entered.countDown(); try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Gate timeout"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Gate interrupted"); }
        }
    }
    private static final class FaultFiles implements ReportStore.FileOps {
        final ReportStore.FileOps delegate = ReportStore.nioFileOps(); final AtomicInteger writes = new AtomicInteger(), moves = new AtomicInteger(), reads = new AtomicInteger();
        final List<Path> temporaries = new ArrayList<>(); final Map<Integer, Gate> gates; volatile boolean failWrite, failMove;
        FaultFiles() { this(Map.of()); } FaultFiles(Map<Integer, Gate> gates) { this.gates = gates; }
        @Override public byte[] read(Path target) throws IOException { reads.incrementAndGet(); return delegate.read(target); }
        @Override public boolean exists(Path target) throws IOException { return delegate.exists(target); }
        @Override public Path createTemporarySibling(Path target) throws IOException { Path temp = delegate.createTemporarySibling(target); temporaries.add(temp); return temp; }
        @Override public void writeAndForce(Path temporary, byte[] utf8) throws IOException {
            Gate gate = gates.get(writes.incrementAndGet()); if (gate != null) gate.block(); if (failWrite) throw new IOException("Injected write failure"); delegate.writeAndForce(temporary, utf8);
        }
        @Override public void atomicReplace(Path temporary, Path target) throws IOException {
            moves.incrementAndGet(); if (failMove) throw new AtomicMoveNotSupportedException(temporary.toString(), target.toString(), "Injected unsupported atomic move"); delegate.atomicReplace(temporary, target);
        }
        @Override public void removeOwnedTemporary(Path temporary) throws IOException { delegate.removeOwnedTemporary(temporary); }
    }
}
