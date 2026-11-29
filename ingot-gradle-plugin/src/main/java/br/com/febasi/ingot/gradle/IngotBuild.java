package br.com.febasi.ingot.gradle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The resolved build list as the plugin needs it, and how each package maps to a Gradle
 * project. It travels between configuration phases as a plain string ({@link #encode()}),
 * which the configuration cache stores and compares without any custom serialization.
 */
final class IngotBuild {
    /** The parent project that groups every synthesized project. */
    static final String GROUP_PROJECT = ":ingot";

    /** Separates list items; Maven versions may contain spaces (ranges), so a space cannot. */
    private static final String LIST = "\u001f";

    /**
     * One selected package.
     *
     * @param directory the read-only materialized source tree
     * @param dependencies package paths this version requires, sorted
     * @param maven Maven coordinates with version ({@code group:artifact:version}), passed through
     * @param provides Maven coordinates ({@code group:artifact}) this package replaces in every configuration
     */
    record Package(String path, String name, String version, String commit, String directory, String java,
            List<String> dependencies, List<String> maven, List<String> provides) {
        Package {
            dependencies = List.copyOf(dependencies);
            maven = List.copyOf(maven);
            provides = List.copyOf(provides);
        }
    }

    private final Map<String, Package> packages = new LinkedHashMap<>();
    private final Map<String, String> projectNames = new HashMap<>();

    IngotBuild(List<Package> packages) {
        Map<String, Integer> nameCount = new HashMap<>();
        for (Package p : packages) {
            this.packages.put(p.path(), p);
            nameCount.merge(p.name(), 1, Integer::sum);
        }
        for (Package p : packages) {
            // Two packages may share a short name (github.com/a/util, github.com/b/util); both
            // then use a name derived from the full path, so neither depends on the other's presence.
            projectNames.put(p.path(), nameCount.get(p.name()) == 1 ? p.name() : sanitize(p.path()));
        }
    }

    List<Package> packages() {
        return List.copyOf(packages.values());
    }

    Optional<Package> find(String path) {
        return Optional.ofNullable(packages.get(path));
    }

    /** The Gradle project path of a package, such as {@code :ingot:money-java}. */
    String projectPath(String path) {
        return GROUP_PROJECT + ":" + projectName(path);
    }

    String projectName(String path) {
        String name = projectNames.get(path);
        if (name == null) {
            throw new IllegalArgumentException(path + " is not in the build list");
        }
        return name;
    }

    /**
     * The module coordinate ({@code group:name}) that stands for a package path: the last
     * segment is the name and the rest, with {@code /} turned into {@code .}, is the group.
     * {@code github.com/acme/money-java} is {@code github.com.acme:money-java}.
     */
    static String coordinate(String path) {
        int slash = path.lastIndexOf('/');
        return path.substring(0, slash).replace('/', '.') + ":" + path.substring(slash + 1);
    }

    static String group(String path) {
        String c = coordinate(path);
        return c.substring(0, c.indexOf(':'));
    }

    private static String sanitize(String path) {
        return path.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-");
    }

    /** One line per package, tab-separated fields, lists separated by {@link #LIST}. */
    String encode() {
        StringBuilder sb = new StringBuilder();
        for (Package p : packages.values()) {
            List<String> values = new ArrayList<>(List.of(p.path(), p.name(), p.version(), p.commit(), p.directory(), p.java()));
            values.addAll(p.dependencies());
            values.addAll(p.maven());
            values.addAll(p.provides());
            for (String v : values) {
                if (v.indexOf('\t') >= 0 || v.indexOf('\n') >= 0 || v.contains(LIST)) {
                    throw new IllegalArgumentException("a tab, line break or unit separator is not supported in " + v);
                }
            }
            sb.append(String.join("\t", p.path(), p.name(), p.version(), p.commit(), p.directory(), p.java(),
                    String.join(LIST, p.dependencies()), String.join(LIST, p.maven()), String.join(LIST, p.provides()))).append('\n');
        }
        return sb.toString();
    }

    static IngotBuild decode(String text) {
        List<Package> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f.length != 9) {
                throw new IllegalArgumentException("malformed build list line: " + line);
            }
            out.add(new Package(f[0], f[1], f[2], f[3], f[4], f[5], list(f[6]), list(f[7]), list(f[8])));
        }
        return new IngotBuild(out);
    }

    private static List<String> list(String field) {
        return field.isEmpty() ? List.of() : List.of(field.split(LIST));
    }
}
