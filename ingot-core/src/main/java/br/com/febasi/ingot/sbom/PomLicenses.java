package br.com.febasi.ingot.sbom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The licenses of Maven artifacts, read from their POMs in local repositories only
 * (docs/sbom.md#licenses-of-maven-artifacts): Ingot's own ({@code $INGOT_HOME/maven/repository}),
 * a Maven local repository and Gradle's module cache. Nothing is downloaded. A POM without
 * {@code <licenses>} inherits its parent's, as Maven does. The POM is not covered by the lock,
 * so what it says is information, not a verified fact.
 */
public final class PomLicenses {
    /** Coordinates as they appear in a repository path: never a separator or a parent reference. */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]+");
    private static final int MAX_PARENTS = 10;
    private static final long MAX_POM_BYTES = 4L << 20;

    private final List<Path> repositories;
    private final Path gradleCache;
    private final Map<String, Optional<Pom>> poms = new ConcurrentHashMap<>();

    /**
     * @param repositories local repositories in the {@code maven2} layout, in the order they are searched
     * @param gradleCache Gradle's {@code caches/modules-2/files-2.1}, or {@code null}
     */
    public PomLicenses(List<Path> repositories, Path gradleCache) {
        this.repositories = List.copyOf(repositories);
        this.gradleCache = gradleCache;
    }

    /** The license of {@code group:artifact:version} from its POM, or {@link License.Status#NONE} with the reason. */
    public License find(String group, String artifact, String version) {
        Set<String> seen = new HashSet<>();
        String g = group;
        String a = artifact;
        String v = version;
        for (int depth = 0; depth <= MAX_PARENTS && seen.add(g + ":" + a + ":" + v); depth++) {
            Optional<Pom> pom = pom(g, a, v);
            if (pom.isEmpty()) {
                return depth == 0
                        ? License.none("pom", "the POM is not in a local repository")
                        : License.none("pom", "the parent POM " + g + ":" + a + ":" + v + " is not in a local repository");
            }
            if (!pom.get().licenses().isEmpty()) {
                return normalize(pom.get().licenses());
            }
            if (pom.get().parent() == null) {
                break;
            }
            String[] p = pom.get().parent();
            g = p[0];
            a = p[1];
            v = p[2];
        }
        return License.none("pom", "the POM declares no license");
    }

    /**
     * POM licenses normalized to SPDX: each by its name as an expression, by the SPDX full name,
     * by a well-known alias or by a well-known URL. Several licenses are a choice (Maven's POM
     * reference: "the user can select any of them"), so they are joined with {@code OR}. When one
     * of them cannot be normalized, the whole is {@link License.Status#UNKNOWN}.
     */
    public static License normalize(List<License.Declared> declared) {
        List<String> ids = new ArrayList<>();
        for (License.Declared d : declared) {
            Optional<String> id = identify(d);
            if (id.isEmpty()) {
                return new License(License.Status.UNKNOWN, Optional.empty(), declared, "pom", "");
            }
            ids.add(id.get());
        }
        Set<String> distinct = new LinkedHashSet<>(ids);
        String text = distinct.size() == 1 ? distinct.iterator().next()
                : String.join(" OR ", distinct.stream().map(s -> s.contains(" ") ? "(" + s + ")" : s).toList());
        Optional<LicenseExpression> e = LicenseExpression.parse(text);
        if (e.isEmpty() || !e.get().known()) {
            return new License(License.Status.UNKNOWN, Optional.empty(), declared, "pom", "");
        }
        return new License(License.Status.SPDX, e, declared, "pom", "");
    }

    private static Optional<String> identify(License.Declared d) {
        SpdxLicenseList list = SpdxLicenseList.get();
        if (!d.name().isEmpty()) {
            Optional<LicenseExpression> e = LicenseExpression.parse(d.name());
            if (e.isPresent() && e.get().known() && !(e.get() instanceof LicenseExpression.Id id && id.license().startsWith("LicenseRef-"))) {
                return Optional.of(e.get().render());
            }
            Optional<String> byName = list.byName(d.name());
            if (byName.isPresent()) {
                return byName;
            }
            String alias = Aliases.NAMES.get(SpdxLicenseList.nameKey(d.name()).replaceAll("[,()]", "").replaceAll("\\s+", " "));
            if (alias != null) {
                return Optional.of(alias);
            }
        }
        if (!d.url().isEmpty()) {
            return Optional.ofNullable(Aliases.URLS.get(urlKey(d.url())));
        }
        return Optional.empty();
    }

    static String urlKey(String url) {
        String u = url.strip().toLowerCase(Locale.ROOT).replaceFirst("^[a-z]+://", "").replaceFirst("^www\\.", "");
        u = u.replaceFirst("[?#].*$", "").replaceFirst("/+$", "");
        return u.replaceFirst("\\.(txt|html?|php)$", "");
    }

    /** Names and URLs found in POMs whose SPDX identifier is not in doubt. Keys are lower case, without commas or parentheses. */
    private static final class Aliases {
        static final Map<String, String> NAMES = Map.ofEntries(
                Map.entry("apache license version 2.0", "Apache-2.0"),
                Map.entry("apache software license version 2.0", "Apache-2.0"),
                Map.entry("apache software license - version 2.0", "Apache-2.0"),
                Map.entry("apache license 2", "Apache-2.0"),
                Map.entry("apache 2.0", "Apache-2.0"),
                Map.entry("apache 2", "Apache-2.0"),
                Map.entry("apache-2", "Apache-2.0"),
                Map.entry("apache license v2.0", "Apache-2.0"),
                Map.entry("asl 2.0", "Apache-2.0"),
                Map.entry("mit", "MIT"),
                Map.entry("mit license mit", "MIT"),
                Map.entry("bsd 3-clause", "BSD-3-Clause"),
                Map.entry("bsd 3-clause license", "BSD-3-Clause"),
                Map.entry("3-clause bsd license", "BSD-3-Clause"),
                Map.entry("new bsd license", "BSD-3-Clause"),
                Map.entry("revised bsd license", "BSD-3-Clause"),
                Map.entry("modified bsd license", "BSD-3-Clause"),
                Map.entry("bsd 2-clause", "BSD-2-Clause"),
                Map.entry("bsd 2-clause license", "BSD-2-Clause"),
                Map.entry("2-clause bsd license", "BSD-2-Clause"),
                Map.entry("simplified bsd license", "BSD-2-Clause"),
                Map.entry("eclipse public license - v 1.0", "EPL-1.0"),
                Map.entry("eclipse public license - version 1.0", "EPL-1.0"),
                Map.entry("eclipse public license v1.0", "EPL-1.0"),
                Map.entry("epl 1.0", "EPL-1.0"),
                Map.entry("eclipse public license - v 2.0", "EPL-2.0"),
                Map.entry("eclipse public license - version 2.0", "EPL-2.0"),
                Map.entry("eclipse public license v2.0", "EPL-2.0"),
                Map.entry("eclipse public license v. 2.0", "EPL-2.0"),
                Map.entry("epl 2.0", "EPL-2.0"),
                // SPDX identifies the Eclipse Distribution License 1.0 as BSD-3-Clause.
                Map.entry("eclipse distribution license - v 1.0", "BSD-3-Clause"),
                Map.entry("eclipse distribution license v. 1.0", "BSD-3-Clause"),
                Map.entry("edl 1.0", "BSD-3-Clause"),
                Map.entry("mozilla public license version 2.0", "MPL-2.0"),
                Map.entry("mpl 2.0", "MPL-2.0"),
                Map.entry("cc0", "CC0-1.0"),
                Map.entry("cc0 1.0 universal", "CC0-1.0"),
                Map.entry("universal permissive license version 1.0", "UPL-1.0"),
                Map.entry("upl 1.0", "UPL-1.0"),
                Map.entry("gpl2 w/ cpe", "GPL-2.0-only WITH Classpath-exception-2.0"),
                Map.entry("gnu general public license version 2 with the classpath exception", "GPL-2.0-only WITH Classpath-exception-2.0"));

        static final Map<String, String> URLS = Map.ofEntries(
                Map.entry("apache.org/licenses/license-2.0", "Apache-2.0"),
                Map.entry("opensource.org/licenses/apache-2.0", "Apache-2.0"),
                Map.entry("opensource.org/licenses/mit", "MIT"),
                Map.entry("opensource.org/license/mit", "MIT"),
                Map.entry("opensource.org/licenses/bsd-3-clause", "BSD-3-Clause"),
                Map.entry("opensource.org/license/bsd-3-clause", "BSD-3-Clause"),
                Map.entry("opensource.org/licenses/bsd-2-clause", "BSD-2-Clause"),
                Map.entry("opensource.org/license/bsd-2-clause", "BSD-2-Clause"),
                Map.entry("eclipse.org/legal/epl-v10", "EPL-1.0"),
                Map.entry("eclipse.org/legal/epl-2.0", "EPL-2.0"),
                Map.entry("eclipse.org/legal/epl-v20", "EPL-2.0"),
                Map.entry("eclipse.org/org/documents/edl-v10", "BSD-3-Clause"),
                Map.entry("mozilla.org/mpl/2.0", "MPL-2.0"),
                Map.entry("creativecommons.org/publicdomain/zero/1.0", "CC0-1.0"),
                Map.entry("oss.oracle.com/licenses/upl", "UPL-1.0"));
    }

    private Optional<Pom> pom(String group, String artifact, String version) {
        if (!SAFE.matcher(group).matches() || !SAFE.matcher(artifact).matches() || !SAFE.matcher(version).matches()
                || version.startsWith(".")) {
            return Optional.empty();
        }
        return poms.computeIfAbsent(group + ":" + artifact + ":" + version, k -> locate(group, artifact, version).flatMap(PomLicenses::read));
    }

    private Optional<Path> locate(String group, String artifact, String version) {
        String name = artifact + "-" + version + ".pom";
        for (Path repo : repositories) {
            Path file = repo.resolve(group.replace('.', '/')).resolve(artifact).resolve(version).resolve(name);
            if (Files.isRegularFile(file)) {
                return Optional.of(file);
            }
        }
        if (gradleCache != null) {
            Path dir = gradleCache.resolve(group).resolve(artifact).resolve(version);
            if (Files.isDirectory(dir)) {
                List<Path> found = new ArrayList<>();
                try (DirectoryStream<Path> hashes = Files.newDirectoryStream(dir)) {
                    for (Path h : hashes) {
                        Path file = h.resolve(name);
                        if (Files.isRegularFile(file)) {
                            found.add(file);
                        }
                    }
                } catch (IOException e) {
                    return Optional.empty();
                }
                return found.stream().sorted().findFirst();
            }
        }
        return Optional.empty();
    }

    /** The parent coordinates and the licenses of a POM file, or empty when it cannot be read. */
    static Optional<Pom> read(Path file) {
        try {
            if (Files.size(file) > MAX_POM_BYTES) {
                return Optional.empty();
            }
            return Optional.of(Pom.parse(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * What a POM says about licenses and its parent. Read with a small XML scanner rather than
     * a JAXP parser: no DTD or external entity is ever processed, and the native image needs no
     * XML service (docs/native-image.md).
     *
     * @param parent {@code {groupId, artifactId, version}} of {@code <parent>}, or {@code null}
     */
    record Pom(String[] parent, List<License.Declared> licenses) {
        static Pom parse(String xml) {
            List<String> path = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            String[] parent = new String[3];
            List<License.Declared> licenses = new ArrayList<>();
            String name = null;
            String url = null;
            int i = 0;
            int n = xml.length();
            while (i < n) {
                char c = xml.charAt(i);
                if (c != '<') {
                    int end = xml.indexOf('<', i);
                    end = end < 0 ? n : end;
                    text.append(decode(xml.substring(i, end)));
                    i = end;
                    continue;
                }
                if (xml.startsWith("<!--", i)) {
                    i = after(xml, "-->", i + 4);
                } else if (xml.startsWith("<![CDATA[", i)) {
                    int end = xml.indexOf("]]>", i + 9);
                    if (end < 0) {
                        throw new IllegalArgumentException("unterminated CDATA");
                    }
                    text.append(xml, i + 9, end);
                    i = end + 3;
                } else if (xml.startsWith("<?", i)) {
                    i = after(xml, "?>", i + 2);
                } else if (xml.startsWith("<!", i)) {
                    // A DOCTYPE, with an internal subset in brackets: skipped, never processed.
                    int depth = 0;
                    int j = i + 2;
                    while (j < n && (xml.charAt(j) != '>' || depth > 0)) {
                        depth += xml.charAt(j) == '[' ? 1 : xml.charAt(j) == ']' ? -1 : 0;
                        j++;
                    }
                    i = j + 1;
                } else if (xml.startsWith("</", i)) {
                    int end = xml.indexOf('>', i);
                    if (end < 0 || path.isEmpty()) {
                        throw new IllegalArgumentException("malformed end tag");
                    }
                    String where = String.join("/", path);
                    String value = text.toString().strip();
                    switch (where) {
                        case "project/parent/groupId" -> parent[0] = value;
                        case "project/parent/artifactId" -> parent[1] = value;
                        case "project/parent/version" -> parent[2] = value;
                        case "project/licenses/license/name" -> name = value;
                        case "project/licenses/license/url" -> url = value;
                        case "project/licenses/license" -> {
                            if ((name != null && !name.isEmpty()) || (url != null && !url.isEmpty())) {
                                licenses.add(new License.Declared(name, url));
                            }
                            name = null;
                            url = null;
                        }
                        default -> { }
                    }
                    path.remove(path.size() - 1);
                    text.setLength(0);
                    i = end + 1;
                } else {
                    int end = xml.indexOf('>', i);
                    if (end < 0) {
                        throw new IllegalArgumentException("malformed start tag");
                    }
                    String tag = xml.substring(i + 1, end);
                    boolean empty = tag.endsWith("/");
                    String element = tag.split("[\\s/]", 2)[0];
                    element = element.substring(element.indexOf(':') + 1);
                    if (!empty) {
                        path.add(element);
                    }
                    text.setLength(0);
                    i = end + 1;
                }
            }
            boolean hasParent = parent[0] != null && parent[1] != null && parent[2] != null;
            return new Pom(hasParent ? parent : null, List.copyOf(licenses));
        }

        private static int after(String xml, String terminator, int from) {
            int end = xml.indexOf(terminator, from);
            if (end < 0) {
                throw new IllegalArgumentException("unterminated " + terminator);
            }
            return end + terminator.length();
        }

        private static String decode(String s) {
            if (s.indexOf('&') < 0) {
                return s;
            }
            StringBuilder out = new StringBuilder();
            int i = 0;
            while (i < s.length()) {
                char c = s.charAt(i);
                int semi = c == '&' ? s.indexOf(';', i) : -1;
                if (semi < 0) {
                    out.append(c);
                    i++;
                    continue;
                }
                String entity = s.substring(i + 1, semi);
                String value = switch (entity) {
                    case "amp" -> "&";
                    case "lt" -> "<";
                    case "gt" -> ">";
                    case "quot" -> "\"";
                    case "apos" -> "'";
                    default -> {
                        try {
                            if (entity.startsWith("#x")) {
                                yield Character.toString(Integer.parseInt(entity.substring(2), 16));
                            }
                            if (entity.startsWith("#")) {
                                yield Character.toString(Integer.parseInt(entity.substring(1)));
                            }
                        } catch (IllegalArgumentException e) {
                            yield null;
                        }
                        yield null;
                    }
                };
                if (value == null) {
                    out.append(c);
                    i++;
                } else {
                    out.append(value);
                    i = semi + 1;
                }
            }
            return out.toString();
        }
    }
}
