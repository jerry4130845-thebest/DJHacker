package com.djhacker.storage;

import com.djhacker.core.ReportBook;
import com.djhacker.core.ScopeKey;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Schema-v1 codec; decoding failure is NEVER an empty-book fallback. */
public interface ReportJson {
    int SCHEMA_VERSION = 1;
    record BoundDto(String uuid, String name, String reportedAt) {}
    record PendingDto(String pendingName, String reportedAt) {}
    record ScopeDto(List<BoundDto> reports, List<PendingDto> pending) {}
    record Document(int schemaVersion, Map<String, ScopeDto> scopes) {}
    ReportBook.Snapshot decode(String utf8) throws IOException;
    String encode(ReportBook.Snapshot snapshot) throws IOException;
    static ReportJson gson() { return GsonCodec.INSTANCE; }

    /** Uses Gson streaming APIs, never reflective DTO coercion or a lenient JsonParser. */
    final class GsonCodec implements ReportJson {
        private static final GsonCodec INSTANCE = new GsonCodec();
        private static final Set<String> ROOT = Set.of("schemaVersion", "scopes");
        private static final Set<String> SCOPE = Set.of("reports", "pending");
        private static final Set<String> BOUND = Set.of("uuid", "name", "reportedAt");
        private static final Set<String> PENDING = Set.of("pendingName", "reportedAt");
        private GsonCodec() {}

        @Override public ReportBook.Snapshot decode(String utf8) throws IOException {
            if (utf8 == null) throw invalid();
            try (JsonReader reader = new JsonReader(new StringReader(utf8))) {
                validateStringSyntax(utf8);
                reader.setLenient(false);
                require(reader, JsonToken.BEGIN_OBJECT);
                reader.beginObject();
                Set<String> seen = new HashSet<>();
                Map<ScopeKey, ReportBook.ScopeReports> scopes = null;
                while (reader.hasNext()) {
                    String field = field(reader, seen, ROOT);
                    if (field.equals("schemaVersion")) {
                        require(reader, JsonToken.NUMBER);
                        if (!reader.nextString().equals(Integer.toString(SCHEMA_VERSION))) throw invalid();
                    } else scopes = readScopes(reader);
                }
                reader.endObject();
                if (!seen.equals(ROOT) || reader.peek() != JsonToken.END_DOCUMENT) throw invalid();
                // Disk schema has no revision: a fully validated load begins at process revision 0.
                return new ReportBook.Snapshot(0, scopes);
            } catch (IOException | RuntimeException malformed) {
                // No input bytes/values in the error; Store must protect the original file.
                throw invalid();
            }
        }
        private static Map<ScopeKey, ReportBook.ScopeReports> readScopes(JsonReader reader) throws IOException {
            require(reader, JsonToken.BEGIN_OBJECT);
            reader.beginObject();
            Map<ScopeKey, ReportBook.ScopeReports> result = new LinkedHashMap<>();
            while (reader.hasNext()) {
                String text = reader.nextName();
                ScopeKey scope = ScopeKey.parse(text).orElseThrow(GsonCodec::invalid);
                if (result.containsKey(scope)) throw invalid();
                result.put(scope, readScope(reader));
            }
            reader.endObject();
            return result;
        }
        private static ReportBook.ScopeReports readScope(JsonReader reader) throws IOException {
            require(reader, JsonToken.BEGIN_OBJECT);
            reader.beginObject();
            Set<String> seen = new HashSet<>();
            List<ReportBook.Bound> reports = null;
            List<ReportBook.Pending> pending = null;
            while (reader.hasNext()) {
                String field = field(reader, seen, SCOPE);
                if (field.equals("reports")) reports = readReports(reader);
                else pending = readPending(reader);
            }
            reader.endObject();
            if (!seen.equals(SCOPE)) throw invalid();
            // ScopeReports also rejects duplicate UUID and casefolded pending-name entries.
            return new ReportBook.ScopeReports(reports, pending);
        }
        private static List<ReportBook.Bound> readReports(JsonReader reader) throws IOException {
            require(reader, JsonToken.BEGIN_ARRAY);
            reader.beginArray();
            List<ReportBook.Bound> result = new ArrayList<>();
            while (reader.hasNext()) {
                Map<String, String> values = strings(reader, BOUND);
                String text = values.get("uuid");
                UUID uuid = UUID.fromString(text);
                if (!uuid.toString().equals(text)) throw invalid();
                result.add(new ReportBook.Bound(uuid, values.get("name"), time(values.get("reportedAt"))));
            }
            reader.endArray();
            return result;
        }
        private static List<ReportBook.Pending> readPending(JsonReader reader) throws IOException {
            require(reader, JsonToken.BEGIN_ARRAY);
            reader.beginArray();
            List<ReportBook.Pending> result = new ArrayList<>();
            while (reader.hasNext()) {
                Map<String, String> values = strings(reader, PENDING);
                result.add(new ReportBook.Pending(values.get("pendingName"), time(values.get("reportedAt"))));
            }
            reader.endArray();
            return result;
        }
        private static Map<String, String> strings(JsonReader reader, Set<String> required) throws IOException {
            require(reader, JsonToken.BEGIN_OBJECT);
            reader.beginObject();
            Set<String> seen = new HashSet<>();
            Map<String, String> values = new LinkedHashMap<>();
            while (reader.hasNext()) {
                String field = field(reader, seen, required);
                require(reader, JsonToken.STRING);
                values.put(field, reader.nextString());
            }
            reader.endObject();
            if (!seen.equals(required)) throw invalid();
            return values;
        }
        private static String field(JsonReader reader, Set<String> seen, Set<String> allowed) throws IOException {
            String name = reader.nextName();
            if (!allowed.contains(name) || !seen.add(name)) throw invalid();
            return name;
        }
        private static Instant time(String text) throws IOException {
            Instant parsed = Instant.parse(text);
            if (!parsed.toString().equals(text)) throw invalid();
            return parsed;
        }
        private static void require(JsonReader reader, JsonToken token) throws IOException {
            if (reader.peek() != token) throw invalid();
        }
        /** Gson 2.10.x accepts some non-RFC quoted escapes/controls even in nonlenient mode. */
        private static void validateStringSyntax(String text) throws IOException {
            boolean quoted = false;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (!quoted) { if (c == '"') quoted = true; continue; }
                if (c == '"') { quoted = false; continue; }
                if (c < 0x20) throw invalid();
                if (c == '\\') {
                    if (++i >= text.length()) throw invalid();
                    char escape = text.charAt(i);
                    if (escape == 'u') {
                        for (int digit = 0; digit < 4; digit++) {
                            if (++i >= text.length() || text.charAt(i) > 0x7f
                                    || Character.digit(text.charAt(i), 16) < 0) throw invalid();
                        }
                    } else if ("\"\\/bfnrt".indexOf(escape) < 0) throw invalid();
                }
            }
            if (quoted) throw invalid();
        }
        private static IOException invalid() { return new IOException("Invalid or unsupported report document"); }

        @Override public String encode(ReportBook.Snapshot snapshot) throws IOException {
            StringWriter output = new StringWriter();
            try (JsonWriter writer = new JsonWriter(output)) {
                writer.setIndent("  ");
                writer.setLenient(false);
                writer.beginObject().name("schemaVersion").value(SCHEMA_VERSION).name("scopes").beginObject();
                for (Map.Entry<ScopeKey, ReportBook.ScopeReports> entry : snapshot.scopes().entrySet()) {
                    String scope = entry.getKey().value();
                    if (ScopeKey.parse(scope).isEmpty()) throw invalid();
                    writer.name(scope).beginObject().name("reports").beginArray();
                    for (ReportBook.Bound bound : entry.getValue().reports()) {
                        writer.beginObject().name("uuid").value(bound.uuid().toString())
                                .name("name").value(bound.name()).name("reportedAt").value(bound.reportedAt().toString()).endObject();
                    }
                    writer.endArray().name("pending").beginArray();
                    for (ReportBook.Pending pending : entry.getValue().pending()) {
                        writer.beginObject().name("pendingName").value(pending.pendingName())
                                .name("reportedAt").value(pending.reportedAt().toString()).endObject();
                    }
                    writer.endArray().endObject();
                }
                writer.endObject().endObject();
            } catch (IOException | RuntimeException malformed) {
                throw new IOException("Cannot encode report document");
            }
            return output.toString() + "\n";
        }
    }
}
