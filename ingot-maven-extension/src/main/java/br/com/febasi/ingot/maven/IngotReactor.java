package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.manifest.DependencyKind;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import javax.inject.Named;
import javax.inject.Singleton;
import org.apache.maven.project.MavenProject;

/**
 * The build list of the current Maven session and how each package maps to a module. The
 * lifecycle participant fills it; the workspace reader answers from it. One instance lives
 * in the Maven container, so a new session replaces the state of the previous one.
 */
@Named
@Singleton
public class IngotReactor {
    /**
     * One selected package.
     *
     * @param directory the read-only materialized source tree
     * @param dependencies package paths this version requires, sorted
     * @param maven Maven coordinates with version ({@code group:artifact:version}), passed through
     * @param provides Maven coordinates ({@code group:artifact}) this package replaces
     * @param kinds the kind of each entry of {@code dependencies} and {@code maven} (ADR-0017);
     *     an entry that is absent is {@code compile}
     * @param processors the annotation processors ({@code group:artifact:version}) the package
     *     declares and the root allowed, in processor path order (ADR-0020)
     * @param processorOptions {@code key=value} of each processor option, passed as {@code -A}
     */
    record Package(String path, String name, String version, String commit, Path directory, String java,
            List<String> dependencies, List<String> maven, List<String> provides, Map<String, DependencyKind> kinds,
            List<String> processors, List<String> processorOptions) {
        Package {
            dependencies = List.copyOf(dependencies);
            maven = List.copyOf(maven);
            provides = List.copyOf(provides);
            kinds = Map.copyOf(kinds);
            processors = List.copyOf(processors);
            processorOptions = List.copyOf(processorOptions);
        }

        Package(String path, String name, String version, String commit, Path directory, String java,
                List<String> dependencies, List<String> maven, List<String> provides, Map<String, DependencyKind> kinds) {
            this(path, name, version, commit, directory, java, dependencies, maven, provides, kinds, List.of(), List.of());
        }

        Package(String path, String name, String version, String commit, Path directory, String java,
                List<String> dependencies, List<String> maven, List<String> provides) {
            this(path, name, version, commit, directory, java, dependencies, maven, provides, Map.of());
        }

        /** The kind of an entry of {@code dependencies} or {@code maven}. */
        DependencyKind kindOf(String target) {
            return kinds.getOrDefault(target, DependencyKind.COMPILE);
        }

        /** {@code group:artifact} of the module that stands for this package. */
        String coordinate() {
            return IngotReactor.coordinate(path);
        }

        String groupId() {
            return coordinate().substring(0, coordinate().indexOf(':'));
        }

        String artifactId() {
            return coordinate().substring(coordinate().indexOf(':') + 1);
        }
    }

    /**
     * A member of the workspace at the root (ADR-0016): one of the user's own modules, found by
     * its directory, that stands for its package path.
     */
    record Member(String path, Path directory) {
        /** {@code group:artifact} that stands for this member, as for a package. */
        String coordinate() {
            return IngotReactor.coordinate(path);
        }
    }

    private volatile State state = new State(Path.of("."), List.of(), Map.of(), List.of());

    private record State(Path modulesDirectory, List<Package> packages, Map<String, MavenProject> projects, List<Member> members) {}

    /**
     * The module coordinate ({@code group:artifact}) of a package path: the last segment is
     * the artifact and the rest, with {@code /} turned into {@code .}, is the group.
     * {@code github.com/acme/money-java} is {@code github.com.acme:money-java}, as in the
     * Gradle plugin.
     */
    static String coordinate(String path) {
        int slash = path.lastIndexOf('/');
        return path.substring(0, slash).replace('/', '.') + ":" + path.substring(slash + 1);
    }

    void reset(Path modulesDirectory, List<Package> packages) {
        reset(modulesDirectory, packages, List.of());
    }

    void reset(Path modulesDirectory, List<Package> packages, List<Member> members) {
        state = new State(modulesDirectory, List.copyOf(packages), Map.of(), List.copyOf(members));
    }

    void projects(Map<String, MavenProject> byCoordinate) {
        State s = state;
        state = new State(s.modulesDirectory(), s.packages(), Map.copyOf(byCoordinate), s.members());
    }

    List<Member> members() {
        return state.members();
    }


    /** {@code .ingot/maven} under the root: where synthesized and relocation POMs are written. */
    Path modulesDirectory() {
        return state.modulesDirectory();
    }

    List<Package> packages() {
        return state.packages();
    }

    /** The package whose module coordinate is {@code coordinate}. */
    Optional<Package> byCoordinate(String coordinate) {
        return state.packages().stream().filter(p -> p.coordinate().equals(coordinate)).findFirst();
    }

    /** The package that provides the Maven coordinate {@code coordinate}. */
    Optional<Package> providerOf(String coordinate) {
        return state.packages().stream().filter(p -> p.provides().contains(coordinate)).findFirst();
    }

    Optional<Package> byPath(String path) {
        return state.packages().stream().filter(p -> p.path().equals(path)).findFirst();
    }

    /** The synthesized project the extension added to the reactor for a module coordinate. */
    Optional<MavenProject> project(String coordinate) {
        return Optional.ofNullable(state.projects().get(coordinate));
    }

    /**
     * The directory name of each package's module: the package {@code name}, or a name derived
     * from the full path when two packages share it, as the Gradle plugin names its projects.
     */
    Map<String, String> moduleNames() {
        Map<String, Integer> count = new HashMap<>();
        for (Package p : state.packages()) {
            count.merge(p.name(), 1, Integer::sum);
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Package p : state.packages()) {
            out.put(p.path(), count.get(p.name()) == 1 ? p.name()
                    : p.path().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-"));
        }
        return out;
    }
}
