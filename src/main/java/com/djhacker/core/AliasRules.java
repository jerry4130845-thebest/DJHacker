package com.djhacker.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Pure normalization; aliases remain distinct from a frozen connection snapshot. */
public interface AliasRules {
    record Result(List<String> aliases, List<String> errors) {
        public Result { aliases = List.copyOf(aliases); errors = List.copyOf(errors); }
        public boolean valid() { return errors.isEmpty() && !aliases.isEmpty(); }
    }
    Result normalize(List<String> configured);
    boolean validUsername(String name);

    static AliasRules standard() { return Standard.INSTANCE; }

    /** Exact Brigadier root, optional leading slash, ASCII-space separator only. */
    static boolean isAliasRoot(String input, List<String> activeAliases) {
        if (input == null || input.isEmpty()) return false;
        int start = input.charAt(0) == '/' ? 1 : 0;
        int space = input.indexOf(' ', start);
        String root = input.substring(start, space < 0 ? input.length() : space);
        return activeAliases.contains(root);
    }

    /** Client-thread state: capture before login, attach at login, clear only on disconnect. */
    final class SessionAliases {
        private List<String> configured = List.of("report", "jvbao", "jb");
        private List<String> pending;
        private List<String> active;
        private Object connection;

        public void configure(List<String> aliases) {
            Result result = AliasRules.standard().normalize(aliases);
            if (!result.valid()) throw new IllegalArgumentException("Invalid command aliases");
            configured = result.aliases();
        }
        public List<String> configured() { return configured; }
        public List<String> forRegistration() {
            if (active != null) return active;
            if (pending == null) pending = List.copyOf(configured);
            return pending;
        }
        public List<String> begin(Object connectionIdentity) {
            if (connectionIdentity == null) throw new IllegalArgumentException("Missing connection identity");
            if (connection == connectionIdentity && active != null) return active;
            connection = connectionIdentity;
            active = pending != null ? pending : List.copyOf(configured);
            pending = null;
            return active;
        }
        public List<String> active() { return active == null ? List.of() : active; }
        public void end() { connection = null; pending = null; active = null; }
    }

    final class Standard implements AliasRules {
        private static final Standard INSTANCE = new Standard();
        private Standard() {}
        @Override public Result normalize(List<String> configured) {
            LinkedHashSet<String> aliases = new LinkedHashSet<>();
            List<String> errors = new ArrayList<>();
            if (configured != null) for (String raw : configured) {
                if (raw == null) { errors.add("djhacker.alias.invalid"); continue; }
                String alias = raw.strip();
                while (alias.startsWith("/")) alias = alias.substring(1);
                alias = alias.toLowerCase(Locale.ROOT);
                if (!alias.matches("[a-z][a-z0-9_-]*")) errors.add("djhacker.alias.invalid");
                else aliases.add(alias);
            }
            if (aliases.isEmpty()) errors.add("djhacker.alias.empty");
            return new Result(List.copyOf(aliases), errors);
        }
        @Override public boolean validUsername(String name) {
            if (name == null || name.isEmpty() || name.length() > 16) return false;
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (!(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z')
                        && !(c >= '0' && c <= '9') && c != '_') return false;
            }
            return true;
        }
    }
}
