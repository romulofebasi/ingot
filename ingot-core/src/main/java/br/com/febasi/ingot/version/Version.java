package br.com.febasi.ingot.version;

import br.com.febasi.ingot.IngotException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Semantic Versioning 2.0.0 version. Ordering follows the specification's precedence
 * rules; build metadata is kept for display but ignored by {@link #compareTo} and
 * {@link #equals}, as precedence requires.
 */
public final class Version implements Comparable<Version> {
    // The official SemVer regex, without the optional leading "v" (tags add it).
    private static final Pattern SEMVER = Pattern.compile(
            "(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
                    + "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
                    + "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?");

    private final long major;
    private final long minor;
    private final long patch;
    private final List<String> preRelease;
    private final String build;

    private Version(long major, long minor, long patch, List<String> preRelease, String build) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.preRelease = List.copyOf(preRelease);
        this.build = build;
    }

    /** Parses {@code 1.4.0}, {@code 1.5.0-rc.1}, {@code 1.0.0+build.5}. No leading {@code v}. */
    public static Version parse(String text) {
        return tryParse(text).orElseThrow(() -> new IngotException(
                "\"" + text + "\" is not a semantic version (expected MAJOR.MINOR.PATCH, for example 1.4.0)"));
    }

    public static Optional<Version> tryParse(String text) {
        Matcher m = SEMVER.matcher(text);
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            List<String> pre = m.group(4) == null ? List.of() : List.of(m.group(4).split("\\."));
            return Optional.of(new Version(Long.parseLong(m.group(1)), Long.parseLong(m.group(2)),
                    Long.parseLong(m.group(3)), pre, m.group(5)));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Reads a version tag ({@code v1.4.0}). Other tags, including {@code 1.4.0}, are not versions. */
    public static Optional<Version> fromTag(String tag) {
        if (tag.length() < 2 || tag.charAt(0) != 'v') {
            return Optional.empty();
        }
        return tryParse(tag.substring(1));
    }

    /**
     * Reads a version tag of the package in the repository subdirectory {@code subdir}
     * (ING-21): {@code lib/v1.4.0} for {@code lib}, {@code v1.4.0} for the repository root
     * ({@code subdir} empty). A tag of another subdirectory, or of the root when
     * {@code subdir} is not empty, is not a version of this package.
     */
    public static Optional<Version> fromTag(String tag, String subdir) {
        String prefix = tagPrefix(subdir);
        if (!tag.startsWith(prefix)) {
            return Optional.empty();
        }
        // A version tag has no '/', so lib/x/v1.0.0 is never a version of lib.
        return fromTag(tag.substring(prefix.length()));
    }

    /** {@code subdir + "/"}, or empty for the repository root: what precedes {@code v} in a tag. */
    public static String tagPrefix(String subdir) {
        return subdir.isEmpty() ? "" : subdir + "/";
    }

    public long major() {
        return major;
    }

    public long minor() {
        return minor;
    }

    public long patch() {
        return patch;
    }

    public boolean isPreRelease() {
        return !preRelease.isEmpty();
    }

    /** The tag this version is published under. */
    public String tag() {
        return "v" + this;
    }

    /** The tag this version is published under by the package in {@code subdir} ({@link #fromTag(String, String)}). */
    public String tag(String subdir) {
        return tagPrefix(subdir) + tag();
    }

    @Override
    public int compareTo(Version o) {
        int c = Long.compare(major, o.major);
        if (c == 0) {
            c = Long.compare(minor, o.minor);
        }
        if (c == 0) {
            c = Long.compare(patch, o.patch);
        }
        if (c != 0) {
            return c;
        }
        // A pre-release has lower precedence than the release itself.
        if (preRelease.isEmpty() || o.preRelease.isEmpty()) {
            return Boolean.compare(preRelease.isEmpty(), o.preRelease.isEmpty());
        }
        for (int i = 0; i < Math.min(preRelease.size(), o.preRelease.size()); i++) {
            c = compareIdentifier(preRelease.get(i), o.preRelease.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(preRelease.size(), o.preRelease.size());
    }

    private static int compareIdentifier(String a, String b) {
        boolean an = isNumeric(a);
        boolean bn = isNumeric(b);
        if (an && bn) {
            return a.length() != b.length() ? Integer.compare(a.length(), b.length()) : a.compareTo(b);
        }
        if (an != bn) {
            return an ? -1 : 1; // numeric identifiers sort before alphanumeric ones
        }
        return a.compareTo(b);
    }

    private static boolean isNumeric(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Version v && compareTo(v) == 0;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(major) * 961 + Long.hashCode(minor) * 31 + Long.hashCode(patch) + preRelease.hashCode();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder().append(major).append('.').append(minor).append('.').append(patch);
        if (!preRelease.isEmpty()) {
            sb.append('-').append(String.join(".", new ArrayList<>(preRelease)));
        }
        if (build != null) {
            sb.append('+').append(build);
        }
        return sb.toString();
    }
}
