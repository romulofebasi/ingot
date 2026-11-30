package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Version;

/**
 * Edits of an {@code ingot.toml} text that keep everything else byte for byte: comments,
 * ordering, quoting and spacing. Only the string that holds a requirement is rewritten.
 */
public final class ManifestEdit {
    private ManifestEdit() {}

    /**
     * {@code text} with the root requirement of {@code path} set to {@code version}: a plain
     * string or {@code version = "..."} gets {@code 1.5.0}, {@code tag = "..."} gets
     * {@code v1.5.0} ({@code lib/v1.5.0} for a package in the subdirectory {@code lib}). A {@code rev} requirement is refused; a commit is chosen by hand.
     *
     * @throws IngotException when {@code path} is not a git dependency of {@code text}
     */
    public static String setRequirement(String text, String path, Version version) {
        TomlTable root = TomlParser.parse(ManifestParser.FILE_NAME, text);
        for (String table : new String[] {"dependencies", "dev-dependencies"}) {
            if (!(root.get(table) instanceof TomlTable deps) || !deps.has(path)) {
                continue;
            }
            TomlTable.Entry e = deps.entry(path);
            if (e.value() instanceof String) {
                return replaceString(text, e.valuePosition(), version.toString());
            }
            if (e.value() instanceof TomlTable t) {
                if (t.has("version")) {
                    return replaceString(text, t.entry("version").valuePosition(), version.toString());
                }
                if (t.has("tag")) {
                    String subdir = t.get("path") instanceof String p ? p : "";
                    return replaceString(text, t.entry("tag").valuePosition(), version.tag(subdir));
                }
                if (t.has("rev")) {
                    throw new IngotException(path + " is pinned by rev in " + ManifestParser.FILE_NAME
                            + "; choose the commit by hand, or replace rev with a version");
                }
            }
            throw new IngotException(path + " in " + ManifestParser.FILE_NAME + " has no version requirement to update");
        }
        throw new IngotException(path + " is not a git dependency in " + ManifestParser.FILE_NAME);
    }

    /** Replaces the content of the one-line string literal that starts at {@code at}. */
    private static String replaceString(String text, Position at, String content) {
        int offset = offset(text, at);
        if (offset >= text.length() || (text.charAt(offset) != '"' && text.charAt(offset) != '\'')) {
            throw new IngotException(at + ": expected a string to update");
        }
        char quote = text.charAt(offset);
        int end = offset + 1;
        while (end < text.length() && text.charAt(end) != quote && text.charAt(end) != '\n') {
            end += quote == '"' && text.charAt(end) == '\\' ? 2 : 1;
        }
        if (end >= text.length() || text.charAt(end) != quote) {
            throw new IngotException(at + ": expected a one-line string to update");
        }
        return text.substring(0, offset + 1) + content + text.substring(end);
    }

    /** The character offset of a 1-based line and column. */
    private static int offset(String text, Position at) {
        int offset = 0;
        for (int line = 1; line < at.line(); line++) {
            int nl = text.indexOf('\n', offset);
            if (nl < 0) {
                return text.length();
            }
            offset = nl + 1;
        }
        return offset + at.column() - 1;
    }
}
