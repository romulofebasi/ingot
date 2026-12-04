package br.com.febasi.ingot.intellij.cli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Adds a git dependency to the text of an {@code ingot.toml}: one {@code "path" = "version"}
 * line at the end of {@code [dependencies]}, or a new table at the end of the file. Everything
 * else stays as written, comments and layout included. Only names the manifest accepts are
 * written (docs/manifest.md), so a value read from a dialog or from the CLI cannot inject TOML.
 */
public final class ManifestEdit {
    /** A git package path: a host with a dot, then segments, never {@code .} or {@code ..} (schemas/ingot.toml.schema.json). */
    private static final Pattern PACKAGE_PATH = Pattern.compile("[A-Za-z0-9._~-]*\\.[A-Za-z0-9._~-]*(/[A-Za-z0-9._~-]+)+");
    private static final Pattern DOT_SEGMENT = Pattern.compile("(^|/)\\.{1,2}(/|$)");
    /** MAJOR.MINOR.PATCH with an optional pre-release and build, as the CLI writes versions. */
    private static final Pattern VERSION = Pattern.compile(
            "(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(-[0-9A-Za-z.-]+)?(\\+[0-9A-Za-z.-]+)?");

    private ManifestEdit() {}

    /** Why {@code path} cannot be a git dependency, or {@code null} when it can. */
    public static String pathProblem(String path) {
        if (path == null || path.isBlank()) {
            return "Enter a package path, for example github.com/acme/money-java";
        }
        if (path.startsWith("maven:")) {
            return "This action adds git packages; write maven: coordinates in ingot.toml directly";
        }
        if (path.contains("://") || path.startsWith("git@")) {
            return "Enter the package path without a scheme, for example github.com/acme/money-java";
        }
        if (!PACKAGE_PATH.matcher(path).matches() || DOT_SEGMENT.matcher(path).find()) {
            return "Not a package path: a host with a dot followed by /segments of letters, digits, '.', '_', '~' or '-'";
        }
        return null;
    }

    /** Whether {@code version} is a semantic version the manifest accepts. */
    public static boolean isVersion(String version) {
        return version != null && VERSION.matcher(version).matches();
    }

    /**
     * The text with {@code "path" = "version"} added under {@code [dependencies]}.
     *
     * @throws IllegalArgumentException when the path or version is not valid, or the table already declares the path
     */
    public static String addDependency(String text, String path, String version) {
        String problem = pathProblem(path);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        if (!isVersion(version)) {
            throw new IllegalArgumentException("Not a version: " + version);
        }
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String entry = "\"" + path + "\" = \"" + version + "\"";
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\r?\n", -1)));
        boolean trailing = !lines.isEmpty() && lines.getLast().isEmpty();
        if (trailing) {
            lines.removeLast();
        }
        String other = otherSpelling(lines);
        if (other != null) {
            throw new IllegalArgumentException("ingot.toml declares its dependencies as " + other
                    + ", which this action does not edit. Add " + entry + " there by hand.");
        }
        int header = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (isHeader(lines.get(i), "dependencies")) {
                header = i;
                break;
            }
        }
        if (header < 0) {
            if (!lines.isEmpty() && !lines.getLast().isBlank()) {
                lines.add("");
            }
            lines.add("[dependencies]");
            lines.add(entry);
        } else {
            int last = header;
            for (int i = header + 1; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (t.startsWith("[")) {
                    break;
                }
                if (declares(t, path)) {
                    throw new IllegalArgumentException(path + " is already in [dependencies]; change its version there or run ingot update");
                }
                if (!t.isEmpty() && !t.startsWith("#")) {
                    last = i;
                }
            }
            lines.add(last + 1, entry);
        }
        return String.join(nl, lines) + nl;
    }

    /** A top-level key before the first table header: {@code dependencies = {...}} or {@code dependencies."a/b" = ...}. */
    private static final Pattern TOP_LEVEL = Pattern.compile("[\"']?dependencies[\"']?\\s*([.=]).*");
    /** A sub-table of dependencies: {@code [dependencies."github.com/a/b"]}. */
    private static final Pattern SUBTABLE = Pattern.compile("\\[\\s*[\"']?dependencies[\"']?\\s*\\..*");

    /**
     * How the manifest spells its dependencies when that is not a {@code [dependencies]} table of
     * {@code "path" = ...} lines, or {@code null}. Appending a table then would declare them twice.
     */
    private static String otherSpelling(List<String> lines) {
        boolean topLevel = true;
        for (String line : lines) {
            String t = line.trim();
            if (SUBTABLE.matcher(t).matches()) {
                return "[dependencies.<path>] tables";
            }
            if (t.startsWith("[")) {
                topLevel = false;
                continue;
            }
            java.util.regex.Matcher m = TOP_LEVEL.matcher(t);
            if (topLevel && m.matches()) {
                return m.group(1).equals("=") ? "an inline table (dependencies = { ... })" : "dotted keys (dependencies.\"<path>\" = ...)";
            }
        }
        return null;
    }

    private static boolean isHeader(String line, String table) {
        String t = line.trim();
        int hash = t.indexOf('#');
        if (hash >= 0) {
            t = t.substring(0, hash).trim();
        }
        return t.equals("[" + table + "]");
    }

    private static boolean declares(String trimmed, String path) {
        for (String quoted : List.of("\"" + path + "\"", "'" + path + "'")) {
            if (trimmed.startsWith(quoted) && trimmed.substring(quoted.length()).trim().startsWith("=")) {
                return true;
            }
        }
        return false;
    }
}
