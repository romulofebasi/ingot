package br.com.febasi.ingot.manifest;

import java.util.regex.Pattern;

/** Rules for package paths (ADR-0002): a host with a dot, then at least two segments. */
public final class PackagePath {
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9._-]+");

    private PackagePath() {}

    /** Returns {@code null} when valid, otherwise the reason. */
    public static String problem(String path) {
        String[] segments = path.split("/", -1);
        if (segments.length < 3) {
            return "a package path needs a host and at least two segments, for example github.com/acme/money-java";
        }
        if (!segments[0].contains(".")) {
            return "the first segment of a package path is a host name such as github.com";
        }
        for (String s : segments) {
            if (s.isEmpty() || s.equals(".") || s.equals("..") || !SEGMENT.matcher(s).matches()) {
                return "invalid segment \"" + s + "\": use letters, digits, '.', '_' and '-'";
            }
        }
        if (path.endsWith(".git")) {
            return "drop the .git suffix from the package path";
        }
        return null;
    }

    /**
     * Returns {@code null} when {@code subdir} is a safe repository subdirectory (ING-21),
     * otherwise the reason: relative, separated by {@code /}, each segment letters, digits,
     * {@code .}, {@code _} and {@code -}, and never {@code .} or {@code ..}. A package in a
     * subdirectory can never name a file outside it.
     */
    public static String subdirectoryProblem(String subdir) {
        if (subdir.isEmpty()) {
            return "a subdirectory cannot be empty; omit path for a package at the repository root";
        }
        if (subdir.startsWith("/") || subdir.contains("\\")) {
            return "a subdirectory is relative to the repository root and separated by '/'";
        }
        for (String s : subdir.split("/", -1)) {
            if (s.isEmpty() || s.equals(".") || s.equals("..") || !SEGMENT.matcher(s).matches()) {
                return "invalid segment \"" + s + "\" in subdirectory \"" + subdir
                        + "\": use letters, digits, '.', '_' and '-', and no '.' or '..' segments";
            }
        }
        return null;
    }

    /**
     * The repository path of the package {@code path} in {@code subdir}: {@code path} without
     * its trailing {@code /subdir}, or {@code path} itself when {@code subdir} is empty.
     * Returns {@code null} when {@code path} does not end with {@code /subdir}.
     */
    public static String repository(String path, String subdir) {
        if (subdir.isEmpty()) {
            return path;
        }
        String suffix = "/" + subdir;
        return path.endsWith(suffix) ? path.substring(0, path.length() - suffix.length()) : null;
    }

    public static String defaultUrl(String path) {
        return "https://" + path + ".git";
    }

    /** The last segment, used as a display name when a manifest is not available. */
    public static String lastSegment(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
