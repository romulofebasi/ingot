package br.com.febasi.ingot.intellij.cli;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The two questions the plugin asks {@code ingot lsp}, as functions of an open
 * {@link LspSession}. The answers are the language server's own, so they match what the editor
 * shows in {@code ingot.toml}.
 */
public final class LspQueries {
    /** Diagnostic codes {@code ingot lock} fixes (ingot-lsp Diagnostics.LOCK_CODES). */
    public static final Set<String> LOCK_CODES = Set.of("lock-missing", "lock-missing-entry", "lock-stale");
    /** A locked tag that named another commit at the last host read; {@code ingot lock --refresh} records the new one. */
    public static final String TAG_MOVED = "tag-moved";

    /** A document the server treats as a manifest but that no file backs, so no lock is read for it. */
    static final String PROBE_URI = "untitled:/ingot-intellij/ingot.toml";

    private LspQueries() {}

    /** A version tag of a repository, newest first as the server sorts them. */
    public record Tag(String version, String detail) {}

    /** One diagnostic about the lock: its code and message. */
    public record LockProblem(String code, String message, int line) {}

    /**
     * The version tags of {@code path}, as completion inside {@code "path" = "..."} lists them.
     * The server reads them from the git host ({@code git ls-remote}), so this contacts the network,
     * and only when the user asks.
     */
    public static List<Tag> tags(LspSession session, String path) throws IOException {
        String problem = ManifestEdit.pathProblem(path);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        String key = "\"" + path + "\" = \"";
        String text = "[package]\nname = \"probe\"\n\n[dependencies]\n" + key + "0.0.0\"\n";
        session.open(PROBE_URI, text);
        List<Tag> out = new ArrayList<>();
        for (Map<String, Object> item : session.completion(PROBE_URI, 4, key.length())) {
            if (item.get("label") instanceof String label && ManifestEdit.isVersion(label)) {
                out.add(new Tag(label, item.get("detail") instanceof String d ? d : ""));
            }
        }
        return out;
    }

    /**
     * The lock problems of the manifest at {@code uri} with the content {@code text}: no lock, a
     * lock that no longer matches the manifest, a locked tag that moved. Offline: the server reads
     * the buffer, {@code ingot.lock} and the freshness records of earlier host reads.
     */
    public static List<LockProblem> lockProblems(LspSession session, String uri, String text) throws IOException {
        session.open(uri, text);
        List<LockProblem> out = new ArrayList<>();
        for (Map<String, Object> d : session.diagnostics(uri)) {
            if (d.get("code") instanceof String code && (LOCK_CODES.contains(code) || TAG_MOVED.equals(code))) {
                String message = d.get("message") instanceof String m ? m : code;
                out.add(new LockProblem(code, message, line(d)));
            }
        }
        return out;
    }

    private static int line(Map<String, Object> diagnostic) {
        if (diagnostic.get("range") instanceof Map<?, ?> range && range.get("start") instanceof Map<?, ?> start
                && start.get("line") instanceof Long l) {
            return l.intValue();
        }
        return 0;
    }
}
