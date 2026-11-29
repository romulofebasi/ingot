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

    public static String defaultUrl(String path) {
        return "https://" + path + ".git";
    }

    /** The last segment, used as a display name when a manifest is not available. */
    public static String lastSegment(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
