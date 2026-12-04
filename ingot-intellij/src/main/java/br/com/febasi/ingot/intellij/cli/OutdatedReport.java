package br.com.febasi.ingot.intellij.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code ingot outdated --format json} ({@code ingot.outdated/1}, docs/freshness.md): every
 * locked package compared with its git host. It contacts the hosts, so the plugin runs it only
 * when the user asks.
 */
public record OutdatedReport(String checked, List<Entry> packages) {
    public static final String SCHEMA = "ingot.outdated/1";

    /** A release newer than the locked one. */
    public record Release(String version, String tag, String commit) {}

    /** A locked tag that names another commit at the host ({@code moved}) or no longer exists ({@code deleted}). */
    public record Drift(String kind, String tag, String locked, String host) {}

    public record Entry(String path, boolean direct, String locked, Release compatible, Release latest, Drift drift, String error) {

        /** Whether this entry needs the user's attention. */
        public boolean notable() {
            return compatible != null || latest != null || drift != null || error != null;
        }

        /** One line: the newer releases, the drift or the error. */
        public String summary() {
            List<String> parts = new ArrayList<>();
            if (compatible != null) {
                parts.add(compatible.version() + " available");
            }
            if (latest != null) {
                parts.add("new major " + latest.version());
            }
            if (drift != null) {
                parts.add("tag " + drift.tag() + " " + drift.kind() + " at the host");
            }
            if (error != null) {
                parts.add("host not read: " + error);
            }
            return String.join(", ", parts);
        }
    }

    public static OutdatedReport parse(String text) {
        Map<String, Object> doc = Json.parseObject(text);
        Fields.schema(doc, SCHEMA);
        List<Entry> entries = new ArrayList<>();
        for (Map<String, Object> p : Fields.objects(doc, "packages")) {
            Map<String, Object> locked = Fields.object(p, "locked");
            Map<String, Object> drift = Fields.object(p, "drift");
            entries.add(new Entry(
                    Fields.required(p, "path"),
                    Fields.bool(p, "direct"),
                    locked == null ? null : Fields.string(locked, "version"),
                    release(Fields.object(p, "compatible")),
                    release(Fields.object(p, "latest")),
                    drift == null ? null : new Drift(Fields.string(drift, "kind"), Fields.string(drift, "tag"),
                            Fields.string(drift, "locked"), Fields.string(drift, "host")),
                    Fields.string(p, "error")));
        }
        return new OutdatedReport(Fields.string(doc, "checked"), List.copyOf(entries));
    }

    private static Release release(Map<String, Object> o) {
        return o == null ? null : new Release(Fields.string(o, "version"), Fields.string(o, "tag"), Fields.string(o, "commit"));
    }

    public Optional<Entry> find(String path) {
        return packages.stream().filter(e -> e.path().equals(path)).findFirst();
    }

    /** The packages whose locked tag moved or was deleted at the host. */
    public List<Entry> drifted() {
        return packages.stream().filter(e -> e.drift() != null).toList();
    }
}
