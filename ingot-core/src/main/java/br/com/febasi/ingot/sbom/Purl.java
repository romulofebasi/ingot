package br.com.febasi.ingot.sbom;

import br.com.febasi.ingot.manifest.PackagePath;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Package URLs (purl, ECMA-427) for the components of an SBOM (docs/sbom.md#package-urls).
 *
 * <ul>
 *   <li>A git package on {@code github.com} is {@code pkg:github/owner/repo@version}, the type
 *       that vulnerability databases key GitHub repositories on.
 *   <li>A git package on any other host is {@code pkg:generic/host/.../repo@version} with a
 *       {@code vcs_url} qualifier that names the source and the commit, so the purl alone
 *       locates the exact code.
 *   <li>A package in a repository subdirectory adds the subdirectory as the purl subpath.
 *   <li>A Maven artifact is {@code pkg:maven/group/artifact@version}, with {@code classifier}
 *       and {@code type} qualifiers when it is not a plain jar.
 * </ul>
 */
public final class Purl {
    private Purl() {}

    /**
     * @param path the package path (ADR-0002), with the subdirectory when there is one
     * @param subdir the repository subdirectory, or empty
     * @param version the selected version, or {@code rev} for a revision, which the commit replaces
     * @param source the git URL of the lock
     */
    public static String git(String path, String subdir, String version, String commit, String source) {
        String repository = subdir.isEmpty() ? path : PackagePath.repository(path, subdir);
        if (repository == null) {
            repository = path;
        }
        String v = "rev".equals(version) ? commit : version;
        List<String> segments = List.of(repository.split("/"));
        StringBuilder sb = new StringBuilder("pkg:");
        String host = segments.getFirst().toLowerCase(Locale.ROOT);
        if (host.equals("github.com") && segments.size() == 3) {
            sb.append("github/").append(encode(segments.get(1).toLowerCase(Locale.ROOT))).append('/')
                    .append(encode(segments.get(2).toLowerCase(Locale.ROOT)));
            sb.append('@').append(encode(v));
        } else {
            sb.append("generic/");
            List<String> encoded = new ArrayList<>();
            segments.forEach(s -> encoded.add(encode(s)));
            sb.append(String.join("/", encoded)).append('@').append(encode(v));
            if (source.contains("://")) {
                sb.append("?vcs_url=").append(encode("git+" + source + "@" + commit));
            }
        }
        if (!subdir.isEmpty()) {
            sb.append('#').append(subpath(subdir));
        }
        return sb.toString();
    }

    /**
     * @param key {@code group:artifact}, followed by {@code :extension[:classifier]} as in {@code [[maven]]}
     */
    public static String maven(String key, String version) {
        String[] p = key.split(":", -1);
        StringBuilder sb = new StringBuilder("pkg:maven/");
        sb.append(encode(p[0]));
        sb.append('/').append(encode(p[1])).append('@').append(encode(version));
        String extension = p.length > 2 ? p[2] : "jar";
        String classifier = p.length > 3 ? p[3] : "";
        List<String> qualifiers = new ArrayList<>();
        if (!classifier.isEmpty()) {
            qualifiers.add("classifier=" + encode(classifier));
        }
        if (!extension.equals("jar")) {
            qualifiers.add("type=" + encode(extension));
        }
        if (!qualifiers.isEmpty()) {
            sb.append('?').append(String.join("&", qualifiers));
        }
        return sb.toString();
    }

    private static String subpath(String subdir) {
        List<String> out = new ArrayList<>();
        for (String s : subdir.split("/")) {
            if (!s.isEmpty() && !s.equals(".") && !s.equals("..")) {
                out.add(encode(s));
            }
        }
        return String.join("/", out);
    }

    /** Percent-encodes everything but ASCII letters, digits, {@code .-_~} and {@code :}, as the purl specification allows. */
    static String encode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_'
                    || c == '~' || c == ':') {
                sb.append((char) c);
            } else {
                sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return sb.toString();
    }
}
