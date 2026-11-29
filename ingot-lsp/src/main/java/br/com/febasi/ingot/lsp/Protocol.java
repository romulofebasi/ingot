package br.com.febasi.ingot.lsp;

import br.com.febasi.ingot.toml.Position;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** LSP structures as JSON maps, and conversions from the core's 1-based positions. */
final class Protocol {
    static final int ERROR = 1;
    static final int WARNING = 2;
    static final int INFORMATION = 3;

    private Protocol() {}

    /** A map from alternating keys and values, keeping their order. */
    static Map<String, Object> obj(Object... keyValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    static Map<String, Object> position(int line, int character) {
        return obj("line", line, "character", character);
    }

    static Map<String, Object> range(int line, int start, int end) {
        return obj("start", position(line, start), "end", position(line, end));
    }

    /**
     * The range of the token at a core {@link Position} (1-based line and column) in
     * {@code lines}, clamped to the document.
     */
    static Map<String, Object> range(String[] lines, Position at) {
        int line = Math.max(0, Math.min(at.line() - 1, lines.length - 1));
        String text = lines[line];
        int column = Math.max(0, Math.min(at.column() - 1, text.length()));
        return range(line, column, ManifestText.tokenEnd(text, column));
    }

    static Map<String, Object> diagnostic(Map<String, Object> range, int severity, String code, String message) {
        return obj("range", range, "severity", severity, "source", "ingot", "code", code, "message", message);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }

    static int integer(Object o) {
        return o instanceof Number n ? n.intValue() : -1;
    }
}
