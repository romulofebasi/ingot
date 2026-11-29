package br.com.febasi.ingot.cli.ide;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.model.ModelBuilder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The parts of an {@code ingot.model/1} document (docs/model.md) that editors need, read from
 * the document itself so the IDE files describe exactly what every other integration sees
 * (ADR-0006). Nothing here resolves.
 */
record IdeModel(Root root, List<Pkg> packages) {
    /** A Maven entry; {@code providedBy} is the package that replaces it, or {@code null}. */
    record Maven(String coordinate, String version, boolean test, String providedBy) {}

    record Root(String name, String module, String java, Path directory, List<String> dependencies,
            List<String> devDependencies, List<Maven> maven) {}

    /** A git package; {@code directory} is {@code null} when its tree was not materialized. */
    record Pkg(String path, String name, String module, String java, String version, String commit, Path directory,
            List<String> dependencies, List<Maven> maven) {}

    static IdeModel of(Map<String, Object> doc) {
        if (!ModelBuilder.SCHEMA.equals(doc.get("schema"))) {
            throw new IngotException("expected an " + ModelBuilder.SCHEMA + " document, found schema " + doc.get("schema"));
        }
        Map<String, Object> r = map(doc.get("root"));
        Root root = new Root(string(r, "name"), string(r, "module"), string(r, "java"), Path.of(string(r, "directory")),
                strings(r.get("dependencies")), strings(r.get("devDependencies")), maven(r.get("maven")));
        List<Pkg> packages = new ArrayList<>();
        for (Object o : list(doc.get("packages"))) {
            Map<String, Object> p = map(o);
            String dir = string(p, "directory");
            packages.add(new Pkg(string(p, "path"), string(p, "name"), string(p, "module"), string(p, "java"),
                    string(p, "version"), string(p, "commit"), dir == null ? null : Path.of(dir), strings(p.get("dependencies")),
                    maven(p.get("maven"))));
        }
        packages.sort((a, b) -> a.path().compareTo(b.path()));
        return new IdeModel(root, List.copyOf(packages));
    }

    private static List<Maven> maven(Object value) {
        List<Maven> out = new ArrayList<>();
        for (Object o : list(value)) {
            Map<String, Object> m = map(o);
            out.add(new Maven(string(m, "coordinate"), string(m, "version"), "test".equals(m.get("scope")), string(m, "providedBy")));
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
