package br.com.febasi.ingot.intellij.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code ingot why <path> --json} ({@code ingot.why/1}, docs/why.md): why a package is at its
 * version, as the requirement chain from the root. The CLI answers offline from the local
 * mirrors.
 */
public record WhyReport(String path, String status, String version, String commit, String lock, List<Requirement> chain) {
    public static final String SCHEMA = "ingot.why/1";

    /** One requirement: who requires {@code requires} at {@code requirement}, and where. */
    public record Requirement(String by, String pkg, String version, String file, Integer line, String requires, String requirement,
            String kind, String effect) {

        /** {@code root}, the member, or {@code path@version}: who states this requirement. */
        public String who() {
            if (pkg == null) {
                return "root";
            }
            return version == null ? pkg : pkg + "@" + version;
        }

        /** {@code file:line} when the CLI knows them. */
        public String where() {
            if (file == null) {
                return "";
            }
            return line == null ? file : file + ":" + line;
        }
    }

    public static WhyReport parse(String text) {
        Map<String, Object> doc = Json.parseObject(text);
        Fields.schema(doc, SCHEMA);
        List<Requirement> chain = new ArrayList<>();
        for (Map<String, Object> r : Fields.objects(doc, "chain")) {
            chain.add(new Requirement(Fields.string(r, "by"), Fields.string(r, "package"), Fields.string(r, "version"),
                    Fields.string(r, "file"), Fields.integer(r, "line"), Fields.string(r, "requires"),
                    Fields.string(r, "requirement"), Fields.string(r, "kind"), Fields.string(r, "effect")));
        }
        return new WhyReport(Fields.required(doc, "path"), Fields.required(doc, "status"), Fields.string(doc, "version"),
                Fields.string(doc, "commit"), Fields.string(doc, "lock"), List.copyOf(chain));
    }

    /** A few lines for the details pane: the status, then each step of the chain. */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append(path).append(": ").append(status);
        if (version != null) {
            sb.append(" at ").append(version);
        }
        sb.append('\n');
        if ("stale".equals(lock)) {
            sb.append("ingot.lock is out of date: this explains the manifests as they are now.\n");
        }
        for (Requirement r : chain) {
            sb.append("  ").append(r.who()).append(" requires ").append(r.requires()).append(' ').append(r.requirement());
            if (r.effect() != null) {
                sb.append(" (").append(r.effect()).append(')');
            }
            if (!r.where().isEmpty()) {
                sb.append(", ").append(r.where());
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
