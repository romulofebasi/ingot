package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.output.Output;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The resolved build list as the plugin needs it, and how each package maps to a Gradle
 * project or module. It travels between configuration phases as a plain string
 * ({@link #encode()}), which the configuration cache stores and compares without any custom
 * serialization.
 */
final class IngotBuild {
    /** The parent project that groups every synthesized project. */
    static final String GROUP_PROJECT = ":ingot";

    /** Built from source as a project of the build: source mode, or {@code ingot { source(...) } }. */
    static final String SOURCE = "source";

    /** Consumed as a jar from the machine-wide output cache (binary mode, ING-32). */
    static final String BINARY = "binary";

    /**
     * Binary mode, but not compiled yet and needing Maven artifacts Ingot does not resolve: a
     * project of this build whose {@code ingotCompile} task stores Ingot's compile of it, so the
     * next build consumes it as {@link #BINARY}.
     */
    static final String PENDING = "pending";

    /** Separates list items; Maven versions may contain spaces (ranges), so a space cannot. */
    private static final String LIST = "\u001f";

    /**
     * One selected package.
     *
     * @param directory the read-only materialized source tree
     * @param dependencies package paths this version requires, sorted
     * @param maven Maven coordinates with version ({@code group:artifact:version}), passed through
     * @param provides Maven coordinates ({@code group:artifact}) this package replaces in every configuration
     * @param mode how the build consumes it: {@link #SOURCE}, {@link #BINARY} or {@link #PENDING}
     * @param repository the Maven repository of its compiled output for {@link #BINARY}, empty otherwise
     * @param output the Base64 of the planned {@link Output} the {@code ingotCompile} task stores
     *     for {@link #PENDING}; for a {@link #BINARY} package whose class path Gradle resolves
     *     (ING-74), that Base64, a colon and the key of the output consumed, which
     *     {@code ingotCheck} checks; empty otherwise
     * @param kinds {@code <label> <target>} for each entry of {@code dependencies} (a package path)
     *     or {@code maven} ({@code group:artifact:version}) that is not {@code compile}, with
     *     {@link DependencyKind#label()} (ADR-0017)
     * @param processors the annotation processors ({@code group:artifact:version}) the package
     *     declares, which the root allowed (ADR-0020)
     * @param processorOptions {@code key=value} of each processor option, passed as {@code -A}
     */
    record Package(String path, String name, String version, String commit, String directory, String java,
            List<String> dependencies, List<String> maven, List<String> provides, String mode, String repository, String output,
            List<String> kinds, List<String> processors, List<String> processorOptions) {
        Package {
            dependencies = List.copyOf(dependencies);
            maven = List.copyOf(maven);
            provides = List.copyOf(provides);
            kinds = List.copyOf(kinds);
            processors = List.copyOf(processors);
            processorOptions = List.copyOf(processorOptions);
        }

        Package(String path, String name, String version, String commit, String directory, String java,
                List<String> dependencies, List<String> maven, List<String> provides, String mode, String repository, String output,
                List<String> kinds) {
            this(path, name, version, commit, directory, java, dependencies, maven, provides, mode, repository, output, kinds,
                    List.of(), List.of());
        }

        Package(String path, String name, String version, String commit, String directory, String java,
                List<String> dependencies, List<String> maven, List<String> provides, String mode, String repository, String output) {
            this(path, name, version, commit, directory, java, dependencies, maven, provides, mode, repository, output, List.of());
        }

        /** A source package in the mode of ING-8, with no compiled output. */
        Package(String path, String name, String version, String commit, String directory, String java,
                List<String> dependencies, List<String> maven, List<String> provides) {
            this(path, name, version, commit, directory, java, dependencies, maven, provides, SOURCE, "", "");
        }

        /** The kind of an entry of {@code dependencies} or {@code maven}. */
        DependencyKind kindOf(String target) {
            for (String k : kinds) {
                int space = k.indexOf(' ');
                if (k.substring(space + 1).equals(target)) {
                    return DependencyKind.ofLabel(k.substring(0, space)).orElseThrow();
                }
            }
            return DependencyKind.COMPILE;
        }

        /** A project of the build ({@link #SOURCE} or {@link #PENDING}), rather than a module of the output cache. */
        boolean project() {
            return !BINARY.equals(mode);
        }

        /**
         * A module of the output cache compiled against a class path Gradle resolves (ING-74): it
         * also has a project without sources whose {@code ingotCheck} resolves that class path
         * again and checks it against the output consumed.
         */
        boolean checked() {
            return BINARY.equals(mode) && !output.isEmpty();
        }

        /** Whether the build has a project for it: {@link #project()} or {@link #checked()}. */
        boolean synthesized() {
            return project() || checked();
        }

        /** The Base64 of the planned output, for {@link #PENDING} and {@link #checked()}. */
        String plannedOutput() {
            int colon = output.indexOf(':');
            return colon < 0 ? output : output.substring(0, colon);
        }

        /** The key of the output a {@link #checked()} package is consumed as, empty otherwise. */
        String consumedKey() {
            int colon = output.indexOf(':');
            return colon < 0 ? "" : output.substring(colon + 1);
        }

        /** {@code group:name:version}. */
        String module() {
            return coordinate(path) + ":" + version;
        }
    }

    /**
     * A member of the workspace at the root (ADR-0016): one of the build's own projects, built
     * from its directory, that stands for its package path.
     *
     * @param directory the member's absolute directory
     * @param projectPath its Gradle project path, such as {@code :lib}; empty until the settings
     *     plugin includes or finds the project
     */
    record Member(String path, String directory, String projectPath) {}

    /** Starts a member line; a package path never starts with it. */
    private static final String MEMBER = "@member";

    private final Map<String, Package> packages = new LinkedHashMap<>();
    private final Map<String, String> projectNames = new HashMap<>();
    private final Map<String, Member> members = new LinkedHashMap<>();

    IngotBuild(List<Package> packages) {
        this(packages, List.of());
    }

    IngotBuild(List<Package> packages, List<Member> members) {
        members.forEach(m -> this.members.put(m.path(), m));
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

    /** The packages that are projects of the build. */
    List<Package> projects() {
        return packages.values().stream().filter(Package::project).toList();
    }

    /** The packages that have a project in the build: {@link #projects()} and the {@link Package#checked()} ones. */
    List<Package> synthesized() {
        return packages.values().stream().filter(Package::synthesized).toList();
    }

    Optional<Package> find(String path) {
        return Optional.ofNullable(packages.get(path));
    }

    List<Member> members() {
        return List.copyOf(members.values());
    }

    Optional<Member> member(String path) {
        return Optional.ofNullable(members.get(path));
    }

    /** This build with the members' project paths set: {@code projectPaths} maps a member's package path to its project. */
    IngotBuild withMemberProjects(Map<String, String> projectPaths) {
        List<Member> out = new ArrayList<>();
        for (Member m : members.values()) {
            out.add(new Member(m.path(), m.directory(), projectPaths.getOrDefault(m.path(), m.projectPath())));
        }
        return new IngotBuild(List.copyOf(packages.values()), out);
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
        return Output.coordinate(path);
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
            List<String> values = new ArrayList<>(List.of(p.path(), p.name(), p.version(), p.commit(), p.directory(), p.java(),
                    p.mode(), p.repository(), p.output()));
            values.addAll(p.dependencies());
            values.addAll(p.maven());
            values.addAll(p.provides());
            values.addAll(p.kinds());
            values.addAll(p.processors());
            values.addAll(p.processorOptions());
            for (String v : values) {
                if (v.indexOf('\t') >= 0 || v.indexOf('\n') >= 0 || v.contains(LIST)) {
                    throw new IllegalArgumentException("a tab, line break or unit separator is not supported in " + v);
                }
            }
            sb.append(String.join("\t", p.path(), p.name(), p.version(), p.commit(), p.directory(), p.java(),
                    String.join(LIST, p.dependencies()), String.join(LIST, p.maven()), String.join(LIST, p.provides()),
                    p.mode(), p.repository(), p.output(), String.join(LIST, p.kinds()), String.join(LIST, p.processors()),
                    String.join(LIST, p.processorOptions()))).append('\n');
        }
        for (Member m : members.values()) {
            for (String v : List.of(m.path(), m.directory(), m.projectPath())) {
                if (v.indexOf('\t') >= 0 || v.indexOf('\n') >= 0) {
                    throw new IllegalArgumentException("a tab or line break is not supported in " + v);
                }
            }
            sb.append(String.join("\t", MEMBER, m.path(), m.directory(), m.projectPath())).append('\n');
        }
        return sb.toString();
    }

    static IngotBuild decode(String text) {
        List<Package> out = new ArrayList<>();
        List<Member> members = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f[0].equals(MEMBER)) {
                if (f.length != 4) {
                    throw new IllegalArgumentException("malformed member line: " + line);
                }
                members.add(new Member(f[1], f[2], f[3]));
                continue;
            }
            if (f.length != 15) {
                throw new IllegalArgumentException("malformed build list line: " + line);
            }
            out.add(new Package(f[0], f[1], f[2], f[3], f[4], f[5], list(f[6]), list(f[7]), list(f[8]), f[9], f[10], f[11],
                    list(f[12]), list(f[13]), list(f[14])));
        }
        return new IngotBuild(out, members);

    }

    private static List<String> list(String field) {
        return field.isEmpty() ? List.of() : List.of(field.split(LIST));
    }
}
