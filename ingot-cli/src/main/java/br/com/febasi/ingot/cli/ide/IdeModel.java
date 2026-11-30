package br.com.febasi.ingot.cli.ide;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.model.ModelBuilder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The parts of an {@code ingot.model/1} document (docs/model.md) that editors need, read from
 * the document itself so the IDE files describe exactly what every other integration sees
 * (ADR-0006). Nothing here resolves.
 */
record IdeModel(Local root, List<Local> members, List<Pkg> packages) {
    /**
     * The kind of an edge (ADR-0017), from {@code dependencyKinds} or a Maven entry's
     * {@code kind} and {@code optional}; absent is {@link #COMPILE}.
     */
    enum Kind {
        COMPILE, COMPILE_ONLY, RUNTIME_ONLY, OPTIONAL;

        /** The dependent compiles against it. */
        boolean compiles() {
            return this != RUNTIME_ONLY;
        }

        /** The dependent's consumers see it: compile for both, runtime-only at run time. */
        boolean exported() {
            return this == COMPILE || this == RUNTIME_ONLY;
        }

        static Kind of(Object kind, Object optional) {
            if (Boolean.TRUE.equals(optional)) {
                return OPTIONAL;
            }
            if (kind == null || "compile".equals(kind)) {
                return COMPILE;
            }
            return switch (kind.toString()) {
                case "compile-only" -> COMPILE_ONLY;
                case "runtime-only" -> RUNTIME_ONLY;
                default -> throw new IngotException("malformed " + ModelBuilder.SCHEMA + " document: unknown kind " + kind);
            };
        }
    }

    /** A Maven entry; {@code providedBy} is the package that replaces it, or {@code null}. */
    record Maven(String coordinate, String version, boolean test, String providedBy, Kind kind) {}

    /**
     * A project built from the checkout: the root, or a workspace member (ADR-0016).
     *
     * @param subdir {@code ""} for the root, else the member's subdirectory
     * @param path the member's package path; {@code null} for the root
     */
    record Local(String name, String module, String java, Path directory, String subdir, String path, List<String> dependencies,
            List<String> devDependencies, Map<String, Kind> kinds, List<Maven> maven) {
        boolean isRoot() {
            return subdir.isEmpty();
        }

        Kind kind(String dependency) {
            return kinds.getOrDefault(dependency, Kind.COMPILE);
        }
    }

    /** A git package; {@code directory} is {@code null} when its tree was not materialized. */
    record Pkg(String path, String name, String module, String java, String version, String commit, Path directory,
            List<String> dependencies, Map<String, Kind> kinds, List<Maven> maven) {
        Kind kind(String dependency) {
            return kinds.getOrDefault(dependency, Kind.COMPILE);
        }
    }

    static IdeModel of(Map<String, Object> doc) {
        if (!ModelBuilder.SCHEMA.equals(doc.get("schema"))) {
            throw new IngotException("expected an " + ModelBuilder.SCHEMA + " document, found schema " + doc.get("schema"));
        }
        Local root = local(map(doc.get("root")), "", null);
        List<Local> members = new ArrayList<>();
        for (Object o : list(doc.get("members"))) {
            Map<String, Object> m = map(o);
            members.add(local(m, string(m, "subdir"), string(m, "path")));
        }
        List<Pkg> packages = new ArrayList<>();
        for (Object o : list(doc.get("packages"))) {
            Map<String, Object> p = map(o);
            String dir = string(p, "directory");
            packages.add(new Pkg(string(p, "path"), string(p, "name"), string(p, "module"), string(p, "java"),
                    string(p, "version"), string(p, "commit"), dir == null ? null : Path.of(dir), strings(p.get("dependencies")),
                    kinds(p.get("dependencyKinds")), maven(p.get("maven"))));
        }
        packages.sort((a, b) -> a.path().compareTo(b.path()));
        return new IdeModel(root, List.copyOf(members), List.copyOf(packages));
    }

    /** The root, then the members in {@code [workspace]} order. */
    List<Local> locals() {
        List<Local> all = new ArrayList<>();
        all.add(root);
        all.addAll(members);
        return all;
    }

    /** The member with package path {@code path}, or {@code null}. */
    Local member(String path) {
        return members.stream().filter(m -> m.path().equals(path)).findFirst().orElse(null);
    }

    private static Local local(Map<String, Object> n, String subdir, String path) {
        return new Local(string(n, "name"), string(n, "module"), string(n, "java"), Path.of(string(n, "directory")), subdir, path,
                strings(n.get("dependencies")), strings(n.get("devDependencies")), kinds(n.get("dependencyKinds")), maven(n.get("maven")));
    }

    private static Map<String, Kind> kinds(Object value) {
        Map<String, Kind> out = new TreeMap<>();
        if (value != null) {
            map(value).forEach((path, k) -> {
                Map<String, Object> kind = map(k);
                out.put(path, Kind.of(kind.get("kind"), kind.get("optional")));
            });
        }
        return out;
    }

    private static List<Maven> maven(Object value) {
        List<Maven> out = new ArrayList<>();
        for (Object o : list(value)) {
            Map<String, Object> m = map(o);
            out.add(new Maven(string(m, "coordinate"), string(m, "version"), "test".equals(m.get("scope")), string(m, "providedBy"),
                    Kind.of(m.get("kind"), m.get("optional"))));
        }
        return List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new IngotException("malformed " + ModelBuilder.SCHEMA + " document: expected an object, found " + value);
    }

    private static List<?> list(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> l) {
            return l;
        }
        throw new IngotException("malformed " + ModelBuilder.SCHEMA + " document: expected an array, found " + value);
    }

    private static List<String> strings(Object value) {
        return list(value).stream().map(String::valueOf).sorted().distinct().toList();
    }

    private static String string(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : v.toString();
    }
}
