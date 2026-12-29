package com.djhacker.core;

import java.net.IDN;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** Client-visible address or actual world root; never a shared unknown/global scope. */
public record ScopeKey(String value) {
    public ScopeKey {
        Objects.requireNonNull(value);
        if ((!value.startsWith("server:") && !value.startsWith("singleplayer:"))
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid scope key");
        }
        if (value.equals("server:") || value.equals("singleplayer:")) {
            throw new IllegalArgumentException("Empty scope key");
        }
    }
    public interface Factory {
        Optional<ScopeKey> server(String clientVisibleAddress);
        Optional<ScopeKey> singleplayer(Path actualWorldRoot);
    }
    public static Factory standardFactory() { return Standard.INSTANCE; }

    /** Validate persisted keys without resolving DNS or inventing a fallback scope. */
    public static Optional<ScopeKey> parse(String value) {
        if (value == null) return Optional.empty();
        try {
            Optional<ScopeKey> result;
            if (value.startsWith("server:")) result = standardFactory().server(value.substring(7));
            else if (value.startsWith("singleplayer:")) {
                result = standardFactory().singleplayer(Path.of(value.substring(13)));
            } else return Optional.empty();
            return result.filter(key -> key.value().equals(value));
        } catch (RuntimeException invalid) { return Optional.empty(); }
    }

    private static final class Standard implements Factory {
        private static final Standard INSTANCE = new Standard();
        @Override public Optional<ScopeKey> server(String input) {
            if (input == null || input.isBlank()) return Optional.empty();
            try {
                String address = input.strip();
                if (address.chars().anyMatch(Character::isWhitespace)) return Optional.empty();
                String host;
                int port = 25565;
                boolean ipv6;
                if (address.startsWith("[")) {
                    int close = address.indexOf(']');
                    if (close < 0) return Optional.empty();
                    host = address.substring(1, close);
                    String suffix = address.substring(close + 1);
                    if (!suffix.isEmpty()) {
                        if (!suffix.startsWith(":")) return Optional.empty();
                        port = port(suffix.substring(1));
                    }
                    ipv6 = true;
                } else {
                    int first = address.indexOf(':');
                    int last = address.lastIndexOf(':');
                    ipv6 = first >= 0 && first != last;
                    if (first >= 0 && !ipv6) {
                        host = address.substring(0, first);
                        port = port(address.substring(first + 1));
                    } else host = address;
                }
                if (ipv6) host = "[" + ipv6(host) + "]";
                else {
                    host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
                    if (host.endsWith("..")) return Optional.empty();
                    if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
                    if (host.isEmpty() || host.length() > 253 || host.contains("..")) return Optional.empty();
                }
                return Optional.of(new ScopeKey("server:" + host + ":" + port));
            } catch (IllegalArgumentException invalid) { return Optional.empty(); }
        }
        @Override public Optional<ScopeKey> singleplayer(Path root) {
            if (root == null || root.toString().isBlank()) return Optional.empty();
            try { return Optional.of(new ScopeKey("singleplayer:" + root.toAbsolutePath().normalize())); }
            catch (RuntimeException invalid) { return Optional.empty(); }
        }
        private static int port(String text) {
            if (!text.matches("[0-9]+")) throw new IllegalArgumentException("Invalid port");
            int port = Integer.parseInt(text);
            if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid port");
            return port;
        }
        /** Lexical IPv6 expansion only: no InetAddress, DNS, network, or zone aliasing. */
        private static String ipv6(String host) {
            if (host.contains("%") || host.isEmpty()) throw new IllegalArgumentException("Invalid IPv6");
            if (host.contains(".")) {
                int colon = host.lastIndexOf(':');
                if (colon < 0) throw new IllegalArgumentException("Invalid IPv6");
                String[] bytes = host.substring(colon + 1).split("\\.", -1);
                if (bytes.length != 4) throw new IllegalArgumentException("Invalid IPv4 suffix");
                int[] n = new int[4];
                for (int i = 0; i < 4; i++) {
                    if (!bytes[i].matches("[0-9]{1,3}")) throw new IllegalArgumentException("Invalid IPv4 suffix");
                    n[i] = Integer.parseInt(bytes[i]);
                    if (n[i] > 255) throw new IllegalArgumentException("Invalid IPv4 suffix");
                }
                host = host.substring(0, colon + 1) + Integer.toHexString(n[0] * 256 + n[1])
                        + ":" + Integer.toHexString(n[2] * 256 + n[3]);
            }
            int compression = host.indexOf("::");
            if (compression >= 0 && host.indexOf("::", compression + 2) >= 0) {
                throw new IllegalArgumentException("Invalid IPv6 compression");
            }
            List<String> left = groups(compression < 0 ? host : host.substring(0, compression));
            List<String> right = compression < 0 ? List.of() : groups(host.substring(compression + 2));
            int missing = 8 - left.size() - right.size();
            if ((compression < 0 && missing != 0) || (compression >= 0 && missing < 1)) {
                throw new IllegalArgumentException("Invalid IPv6 length");
            }
            List<String> words = new ArrayList<>(left);
            for (int i = 0; i < missing; i++) words.add("0");
            words.addAll(right);
            return String.join(":", words);
        }
        private static List<String> groups(String part) {
            if (part.isEmpty()) return List.of();
            List<String> result = new ArrayList<>();
            for (String group : part.split(":", -1)) {
                if (!group.matches("[0-9A-Fa-f]{1,4}")) throw new IllegalArgumentException("Invalid IPv6 group");
                result.add(Integer.toHexString(Integer.parseInt(group, 16)));
            }
            return result;
        }
    }
}
