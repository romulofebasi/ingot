package br.com.febasi.ingot.lsp;

import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.source.PackageRef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A lenient, line-based reading of an {@code ingot.toml} buffer. Completion runs while the
 * user is typing, when the text is usually not valid TOML yet (an unterminated string, a
 * missing brace), so this scanner finds the dependency on a line without the full parser.
 * Validation stays with the core's {@code ManifestParser}; nothing here decides whether a
 * manifest is correct.
 */
final class ManifestText {
    /**
     * The name of the table that holds {@code line}: the last {@code [name]} header above it, or
     * {@code null} before the first one.
     */
    static String tableAt(String[] lines, int line) {
        for (int i = Math.min(line, lines.length - 1); i >= 0; i--) {
            String s = lines[i].strip();
            if (s.startsWith("[") && !s.startsWith("[[")) {
                int end = s.indexOf(']');
                return end < 0 ? null : s.substring(1, end).strip();
            }
        }
        return null;
    }

    /** The dependency tables whose keys are package paths or Maven coordinates. */
    static final List<String> DEPENDENCY_TABLES = List.of("dependencies", "dev-dependencies");

    /**
     * A string literal on one line. {@code start} is the column of the opening quote,
     * {@code end} the column of the closing quote, or the line length when unterminated.
     */
    record Str(int start, int end, String content) {
        int contentStart() {
            return start + 1;
        }

        boolean contains(int column) {
            return column >= contentStart() && column <= end;
        }
    }

    /**
     * A {@code key = value} line of a dependency table.
     *
     * @param value the string after {@code =}, when the value is a plain string
     * @param fields the string fields of an inline table ({@code version}, {@code tag}, {@code git}, {@code rev}, {@code path}, {@code kind})
     */
    record Dependency(int line, String table, String key, int keyStart, int keyEnd, Str value, Map<String, Str> fields) {
        boolean isMaven() {
            return key.startsWith("maven:");
        }

        /** The URL git is asked to fetch, as {@code GitDependency.url()} computes it: the repository's, without the subdirectory. */
        String url() {
            Str git = fields.get("git");
            if (git != null && !git.content().isBlank()) {
                return git.content();
            }
            String repository = PackagePath.repository(key, subdir());
            return PackagePath.defaultUrl(repository == null ? key : repository);
        }

        /** The repository subdirectory of the package ({@code path = "lib"}, ADR-0016), or empty. */
        String subdir() {
            Str path = fields.get("path");
            return path == null || PackagePath.subdirectoryProblem(path.content()) != null ? "" : path.content();
        }

        /** What a source is asked for: the package, its URL and its subdirectory, whose tags carry its prefix. */
        PackageRef ref() {
            return new PackageRef(key, url(), subdir());
        }

        /** The string that holds the version requirement and its kind ({@code version} or {@code tag}). */
        Optional<Map.Entry<String, Str>> requirement() {
            if (value != null) {
                return Optional.of(Map.entry("version", value));
            }
            for (String k : List.of("version", "tag")) {
                if (fields.containsKey(k)) {
                    return Optional.of(Map.entry(k, fields.get(k)));
                }
            }
            return Optional.empty();
        }
    }

    private ManifestText() {}

    static String[] lines(String text) {
        return text.split("\r?\n", -1);
    }

    /** The dependency declared on {@code line} (0-based), if that line is in a dependency table. */
    static Optional<Dependency> dependencyAt(String text, int line) {
        String[] lines = lines(text);
        if (line < 0 || line >= lines.length) {
            return Optional.empty();
        }
        String table = null;
        for (int i = 0; i < line; i++) {
            String header = header(lines[i]);
            if (header != null) {
                table = header;
            }
        }
        if (table == null || !DEPENDENCY_TABLES.contains(table)) {
            return Optional.empty();
        }
        return Optional.ofNullable(parse(lines[line], line, table));
    }

    /** The table name of a {@code [name]} or {@code [[name]]} line, or {@code null}. */
    private static String header(String line) {
        String t = line.strip();
        if (!t.startsWith("[")) {
            return null;
        }
        int close = t.indexOf(']');
        if (close < 0) {
            return null;
        }
        String name = t.substring(0, close).replace("[", "").strip();
        if (name.length() >= 2 && (name.startsWith("\"") || name.startsWith("'"))) {
            name = name.substring(1, name.length() - 1);
        }
        return name;
    }

    private static Dependency parse(String line, int lineNo, String table) {
        int i = spaces(line, 0);
        if (i >= line.length() || line.charAt(i) == '#' || line.charAt(i) == '[') {
            return null;
        }
        String key;
        int keyStart = i;
        int keyEnd;
        if (line.charAt(i) == '"' || line.charAt(i) == '\'') {
            Str k = string(line, i);
            key = k.content();
            keyEnd = Math.min(line.length(), k.end() + 1);
        } else {
            int j = i;
            while (j < line.length() && !Character.isWhitespace(line.charAt(j)) && line.charAt(j) != '=') {
                j++;
            }
            key = line.substring(i, j);
            keyEnd = j;
        }
        Str value = null;
        Map<String, Str> fields = new LinkedHashMap<>();
        i = spaces(line, keyEnd);
        if (i < line.length() && line.charAt(i) == '=') {
            i = spaces(line, i + 1);
            if (i < line.length() && (line.charAt(i) == '"' || line.charAt(i) == '\'')) {
                value = string(line, i);
            } else if (i < line.length() && line.charAt(i) == '{') {
                inlineTable(line, i + 1, fields);
            }
        }
        return new Dependency(lineNo, table, key, keyStart, keyEnd, value, fields);
    }

    private static void inlineTable(String line, int from, Map<String, Str> fields) {
        int i = from;
        while (true) {
            i = spaces(line, i);
            if (i >= line.length() || line.charAt(i) == '}') {
                return;
            }
            String name;
            if (line.charAt(i) == '"' || line.charAt(i) == '\'') {
                Str k = string(line, i);
                name = k.content();
                i = k.end() + 1;
            } else {
                int j = i;
                while (j < line.length() && (Character.isLetterOrDigit(line.charAt(j)) || line.charAt(j) == '-' || line.charAt(j) == '_')) {
                    j++;
                }
                if (j == i) {
                    return;
                }
                name = line.substring(i, j);
                i = j;
            }
            i = spaces(line, i);
            if (i >= line.length() || line.charAt(i) != '=') {
                return;
            }
            i = spaces(line, i + 1);
            if (i < line.length() && (line.charAt(i) == '"' || line.charAt(i) == '\'')) {
                Str s = string(line, i);
                fields.put(name, s);
                i = s.end() + 1;
            } else {
                while (i < line.length() && line.charAt(i) != ',' && line.charAt(i) != '}') {
                    i++;
                }
            }
            i = spaces(line, i);
            if (i < line.length() && line.charAt(i) == ',') {
                i++;
            } else {
                return;
            }
        }
    }

    /** The string that starts with the quote at {@code start}; an unterminated one ends at the line end. */
    private static Str string(String line, int start) {
        char quote = line.charAt(start);
        int j = start + 1;
        while (j < line.length()) {
            char c = line.charAt(j);
            if (quote == '"' && c == '\\') {
                j += 2;
                continue;
            }
            if (c == quote) {
                return new Str(start, j, line.substring(start + 1, j));
            }
            j++;
        }
        return new Str(start, line.length(), line.substring(Math.min(start + 1, line.length())));
    }

    private static int spaces(String line, int i) {
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        return i;
    }

    /**
     * The end column (exclusive, 0-based) of the token that starts at {@code column} on
     * {@code line}: a quoted string through its closing quote, a table header through its
     * last bracket, otherwise the run of
     * characters up to a separator. Never shorter than one character on a non-empty line.
     */
    static int tokenEnd(String line, int column) {
        if (column >= line.length()) {
            return column;
        }
        char c = line.charAt(column);
        if (c == '"' || c == '\'') {
            Str s = string(line, column);
            return Math.min(line.length(), s.end() + 1);
        }
        if (c == '[') {
            int close = line.lastIndexOf(']');
            return close > column ? close + 1 : column + 1;
        }
        int j = column;
        while (j < line.length() && !Character.isWhitespace(line.charAt(j)) && "=,{}[]".indexOf(line.charAt(j)) < 0) {
            j++;
        }
        return Math.max(j, column + 1);
    }
}
