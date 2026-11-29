package br.com.febasi.ingot.cli.ide;

import br.com.febasi.ingot.IngotException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * What both editors are told, derived from {@link IdeModel} and the file system only: the
 * source folders of the root and of every materialized package, which packages only the
 * tests reach, and the Maven artifacts found in a local repository. The Eclipse and IntelliJ
 * writers only render this.
 */
final class IdeLayout {
    /** A source folder relative to its tree, in the standard layout (docs/model.md). */
    record Folder(String path, boolean test, boolean resources) {}

    /**
     * A git package with its tree. {@code id} is unique among packages: the package name, or
     * its path with {@code /} replaced by {@code _} when two packages share a name.
     */
    record Unit(IdeModel.Pkg pkg, String id, boolean test, List<Folder> folders) {}

    /** A passed-through Maven artifact present in the local repository. */
    record Library(String coordinate, String version, Path jar, Path sources, boolean test) {
        String label() {
            return coordinate + ":" + version;
        }
    }

    static final List<Folder> STANDARD = List.of(
            new Folder("src/main/java", false, false),
            new Folder("src/main/resources", false, true),
            new Folder("src/test/java", true, false),
            new Folder("src/test/resources", true, true));

    final IdeModel model;
    final List<Folder> rootFolders;
    final List<Unit> units;
    final Map<String, Library> libraries;

    private IdeLayout(IdeModel model, List<Folder> rootFolders, List<Unit> units, Map<String, Library> libraries) {
        this.model = model;
        this.rootFolders = rootFolders;
        this.units = units;
        this.libraries = libraries;
    }

    /**
     * @param mavenRepository the local Maven repository searched for passthrough artifacts
     * @param warnings receives one line per package or artifact the editors will not see
     */
    static IdeLayout of(IdeModel model, Path mavenRepository, Consumer<String> warnings) {
        List<Folder> rootFolders = new ArrayList<>();
        for (Folder f : STANDARD) {
            // src/main/java is always declared, so a new project has a place for its first class.
            if (f.path().equals("src/main/java") || Files.isDirectory(model.root().directory().resolve(f.path()))) {
                rootFolders.add(f);
            }
        }

        Set<String> main = mainReachable(model);
        Map<String, Integer> names = new HashMap<>();
        model.packages().forEach(p -> names.merge(p.name(), 1, Integer::sum));
        List<Unit> units = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (IdeModel.Pkg p : model.packages()) {
            if (p.directory() == null) {
                warnings.accept(p.path() + " " + p.version() + " has no source tree in the cache, so the editors will not see it;"
                        + " run `ingot fetch` and sync again");
                continue;
            }
            String id = names.get(p.name()) == 1 ? p.name() : p.path().replace('/', '_');
            if (!ids.add(id)) {
                throw new IngotException("two packages map to the IDE name " + id + "; rename one of them");
            }
            List<Folder> folders = new ArrayList<>();
            for (Folder f : STANDARD) {
                if (!f.test() && Files.isDirectory(p.directory().resolve(f.path()))) {
                    folders.add(f);
                }
            }
            if (folders.isEmpty()) {
                warnings.accept(p.path() + " " + p.version() + " has no src/main/java or src/main/resources");
            }
            units.add(new Unit(p, id, !main.contains(p.path()), List.copyOf(folders)));
        }
        return new IdeLayout(model, List.copyOf(rootFolders), List.copyOf(units), libraries(model, main, mavenRepository, warnings));
    }

    Unit unit(String path) {
        return units.stream().filter(u -> u.pkg().path().equals(path)).findFirst().orElse(null);
    }

    /** Packages the main sources reach: the root's dependencies and the providers of its main Maven entries, transitively. */
    private static Set<String> mainReachable(IdeModel model) {
        Map<String, IdeModel.Pkg> byPath = new HashMap<>();
        model.packages().forEach(p -> byPath.put(p.path(), p));
        Deque<String> todo = new ArrayDeque<>(model.root().dependencies());
        model.root().maven().stream().filter(m -> !m.test() && m.providedBy() != null).forEach(m -> todo.add(m.providedBy()));
        Set<String> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            String path = todo.pop();
            IdeModel.Pkg p = byPath.get(path);
            if (p == null || !seen.add(path)) {
                continue;
            }
            todo.addAll(p.dependencies());
            p.maven().stream().filter(m -> m.providedBy() != null).forEach(m -> todo.add(m.providedBy()));
        }
        return seen;
    }

    /**
     * Every passed-through artifact of the graph, once per coordinate. Ingot does not choose
     * between Maven versions; when two are requested, the root's wins, else the first package's
     * in path order, and a warning says so. Transitive Maven dependencies are not added.
     */
    private static Map<String, Library> libraries(IdeModel model, Set<String> main, Path repo, Consumer<String> warnings) {
        record Use(IdeModel.Maven maven, boolean test) {}
        Map<String, List<Use>> uses = new LinkedHashMap<>();
        model.root().maven().stream().filter(m -> m.providedBy() == null)
                .forEach(m -> uses.computeIfAbsent(m.coordinate(), k -> new ArrayList<>()).add(new Use(m, m.test())));
        for (IdeModel.Pkg p : model.packages()) {
            p.maven().stream().filter(m -> m.providedBy() == null)
                    .forEach(m -> uses.computeIfAbsent(m.coordinate(), k -> new ArrayList<>()).add(new Use(m, !main.contains(p.path()))));
        }
        Map<String, Library> out = new TreeMap<>();
        for (Map.Entry<String, List<Use>> e : uses.entrySet()) {
            String coordinate = e.getKey();
            String version = e.getValue().getFirst().maven().version();
            Set<String> versions = new TreeSet<>();
            e.getValue().forEach(u -> versions.add(u.maven().version()));
            if (versions.size() > 1) {
                warnings.accept("maven:" + coordinate + " is requested at " + String.join(", ", versions) + "; the IDE files use "
                        + version + " (Ingot passes Maven artifacts through and does not choose a version)");
            }
            boolean test = e.getValue().stream().allMatch(Use::test);
            String[] ga = coordinate.split(":", 2);
            Path dir = repo.resolve(ga[0].replace('.', '/')).resolve(ga[1]).resolve(version);
            Path jar = dir.resolve(ga[1] + "-" + version + ".jar");
            Path sources = dir.resolve(ga[1] + "-" + version + "-sources.jar");
            if (!Files.isRegularFile(jar)) {
                warnings.accept("maven:" + coordinate + ":" + version + " is not in the local Maven repository " + repo
                        + ", so the editors will not see it; Ingot passes Maven artifacts through and does not download them");
                continue;
            }
            out.put(coordinate, new Library(coordinate, version, jar.toAbsolutePath().normalize(),
                    Files.isRegularFile(sources) ? sources.toAbsolutePath().normalize() : null, test));
        }
        return out;
    }
}
