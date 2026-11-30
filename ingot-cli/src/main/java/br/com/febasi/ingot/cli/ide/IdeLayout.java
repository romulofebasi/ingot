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
 * source folders of the root, of every workspace member and of every materialized package,
 * which packages each local project compiles, and the Maven artifacts found in a local
 * repository. The Eclipse and IntelliJ writers only render this.
 */
final class IdeLayout {
    /** A source folder relative to its tree, in the standard layout (docs/model.md). */
    record Folder(String path, boolean test, boolean resources) {}

    /**
     * A git package with its tree. {@code id} is unique among packages: the package name, or
     * its path with {@code /} replaced by {@code _} when two packages share a name.
     */
    record Unit(IdeModel.Pkg pkg, String id, List<Folder> folders) {}

    /** A passed-through Maven artifact present in the local repository. */
    record Library(String coordinate, String version, Path jar, Path sources) {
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
    final List<Unit> units;
    final Map<String, Library> libraries;

    private IdeLayout(IdeModel model, List<Unit> units, Map<String, Library> libraries) {
        this.model = model;
        this.units = units;
        this.libraries = libraries;
    }

    /**
     * @param mavenRepository the local Maven repository searched for passthrough artifacts
     * @param warnings receives one line per package or artifact the editors will not see
     */
    static IdeLayout of(IdeModel model, Path mavenRepository, Consumer<String> warnings) {
        Set<String> names = new HashSet<>();
        for (IdeModel.Local l : model.locals()) {
            if (!names.add(l.name())) {
                throw new IngotException("the workspace has two projects named " + l.name() + "; the IDE files name a project after"
                        + " its [package] name, so rename one of them");
            }
        }
        Map<String, Integer> counts = new HashMap<>();
        model.packages().forEach(p -> counts.merge(p.name(), 1, Integer::sum));
        List<Unit> units = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (IdeModel.Pkg p : model.packages()) {
            if (p.directory() == null) {
                warnings.accept(p.path() + " " + p.version() + " has no source tree in the cache, so the editors will not see it;"
                        + " run `ingot fetch` and sync again");
                continue;
            }
            String id = counts.get(p.name()) == 1 ? p.name() : p.path().replace('/', '_');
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
            units.add(new Unit(p, id, List.copyOf(folders)));
        }
        return new IdeLayout(model, List.copyOf(units), libraries(model, mavenRepository, warnings));
    }

    /** The standard folders of a local project: {@code src/main/java} always, the others when present. */
    static List<Folder> folders(IdeModel.Local l) {
        List<Folder> out = new ArrayList<>();
        for (Folder f : STANDARD) {
            // src/main/java is always declared, so a new project has a place for its first class.
            if (f.path().equals("src/main/java") || Files.isDirectory(l.directory().resolve(f.path()))) {
                out.add(f);
            }
        }
        return List.copyOf(out);
    }

    Unit unit(String path) {
        return units.stream().filter(u -> u.pkg().path().equals(path)).findFirst().orElse(null);
    }

    /**
     * The packages whose sources an Eclipse project of {@code l} compiles, in the order of
     * {@link #units}: the direct edges of {@code l} that compile (its dev-dependencies with
     * {@code test}), then from each package reached the edges its own compile needs
     * ({@code compile}, {@code compile-only}, {@code optional}), transitively. Runtime-only edges
     * are not followed: nothing compiles against them. Members are not packages; the project of
     * a member that {@code l} requires compiles them.
     */
    Set<String> compiled(IdeModel.Local l, boolean test) {
        Deque<String> todo = new ArrayDeque<>();
        if (test) {
            todo.addAll(l.devDependencies());
            l.maven().stream().filter(m -> m.test() && m.providedBy() != null).forEach(m -> todo.add(m.providedBy()));
        } else {
            l.dependencies().stream().filter(d -> l.kind(d).compiles()).forEach(todo::add);
            l.maven().stream().filter(m -> !m.test() && m.providedBy() != null && m.kind().compiles())
                    .forEach(m -> todo.add(m.providedBy()));
        }
        Map<String, IdeModel.Pkg> byPath = new HashMap<>();
        model.packages().forEach(p -> byPath.put(p.path(), p));
        Set<String> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            IdeModel.Pkg p = byPath.get(todo.pop());
            if (p == null || !seen.add(p.path())) {
                continue;
            }
            p.dependencies().stream().filter(d -> p.kind(d).compiles()).forEach(todo::add);
            p.maven().stream().filter(m -> m.providedBy() != null && m.kind().compiles()).forEach(m -> todo.add(m.providedBy()));
        }
        Set<String> ordered = new java.util.LinkedHashSet<>();
        units.stream().map(u -> u.pkg().path()).filter(seen::contains).forEach(ordered::add);
        return ordered;
    }

    /**
     * The Maven libraries an Eclipse project of {@code l} compiles against, by coordinate, with
     * {@code true} for the ones only its tests use: its own entries that compile and those of
     * every package it compiles. Runtime-only artifacts are left out.
     */
    Map<String, Boolean> compiledLibraries(IdeModel.Local l) {
        Map<String, Boolean> out = new TreeMap<>();
        l.maven().stream().filter(m -> m.providedBy() == null && m.kind().compiles())
                .forEach(m -> out.merge(m.coordinate(), m.test(), (a, b) -> a && b));
        Set<String> main = compiled(l, false);
        Set<String> test = compiled(l, true);
        for (IdeModel.Pkg p : model.packages()) {
            boolean inMain = main.contains(p.path());
            if (inMain || test.contains(p.path())) {
                p.maven().stream().filter(m -> m.providedBy() == null && m.kind().compiles())
                        .forEach(m -> out.merge(m.coordinate(), !inMain, (a, b) -> a && b));
            }
        }
        out.keySet().retainAll(libraries.keySet());
        return out;
    }

    /**
     * Every passed-through artifact of the graph, once per coordinate. Ingot does not choose
     * between Maven versions; when two are requested, the root's wins, then the members' in
     * {@code [workspace]} order, then the first package's in path order, and a warning says so.
     * Transitive Maven dependencies are not added.
     */
    private static Map<String, Library> libraries(IdeModel model, Path repo, Consumer<String> warnings) {
        Map<String, List<IdeModel.Maven>> uses = new LinkedHashMap<>();
        for (IdeModel.Local l : model.locals()) {
            l.maven().stream().filter(m -> m.providedBy() == null)
                    .forEach(m -> uses.computeIfAbsent(m.coordinate(), k -> new ArrayList<>()).add(m));
        }
        for (IdeModel.Pkg p : model.packages()) {
            p.maven().stream().filter(m -> m.providedBy() == null)
                    .forEach(m -> uses.computeIfAbsent(m.coordinate(), k -> new ArrayList<>()).add(m));
        }
        Map<String, Library> out = new TreeMap<>();
        for (Map.Entry<String, List<IdeModel.Maven>> e : uses.entrySet()) {
            String coordinate = e.getKey();
            String version = e.getValue().getFirst().version();
            Set<String> versions = new TreeSet<>();
            e.getValue().forEach(u -> versions.add(u.version()));
            if (versions.size() > 1) {
                warnings.accept("maven:" + coordinate + " is requested at " + String.join(", ", versions) + "; the IDE files use "
                        + version + " (Ingot passes Maven artifacts through and does not choose a version)");
            }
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
                    Files.isRegularFile(sources) ? sources.toAbsolutePath().normalize() : null));
        }
        return out;
    }
}
