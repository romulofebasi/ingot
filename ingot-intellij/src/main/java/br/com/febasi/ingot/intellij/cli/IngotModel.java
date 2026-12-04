package br.com.febasi.ingot.intellij.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The parts of {@code ingot.model/1} (docs/model.md) the plugin shows. It is read from
 * {@code ingot model --no-fetch}; the plugin never resolves on its own (ADR-0006). Unknown
 * fields are ignored, and a document with another {@code schema} is refused.
 *
 * @param root the root manifest as written
 * @param packages every git package of the build list, sorted by path
 * @param members the workspace members, empty outside a workspace
 */
public record IngotModel(Local root, List<GitPackage> packages, List<Local> members) {
    public static final String SCHEMA = "ingot.model/1";

    /** A Maven artifact the build tool resolves, or a package replaces ({@code providedBy}). */
    public record Maven(String coordinate, String version, String scope, String providedBy, String kind, boolean optional) {}

    /** The root manifest or a workspace member: a local project. */
    public record Local(String path, String name, String java, List<String> dependencies, List<String> devDependencies,
            Map<String, String> dependencyKinds, List<Maven> maven) {}

    /** A git package at the commit the lock records. */
    public record GitPackage(String path, String name, String version, String tag, String commit, String source, String subdir,
            List<String> dependencies, Map<String, String> dependencyKinds, List<Maven> maven, List<String> provides) {

        /** The first 12 characters of the commit, as the CLI prints it. */
        public String shortCommit() {
            return commit == null ? "" : commit.substring(0, Math.min(12, commit.length()));
        }
    }

    /** Parses {@code text}; fails with {@link Json.JsonException} when it is not an {@code ingot.model/1} document. */
    public static IngotModel parse(String text) {
        Map<String, Object> doc = Json.parseObject(text);
        Fields.schema(doc, SCHEMA);
        Map<String, Object> root = Fields.object(doc, "root");
        if (root == null) {
            throw new Json.JsonException("\"root\" is missing");
        }
        List<GitPackage> packages = new ArrayList<>();
        for (Map<String, Object> p : Fields.objects(doc, "packages")) {
            packages.add(new GitPackage(
                    Fields.required(p, "path"),
                    Fields.string(p, "name"),
                    Fields.string(p, "version"),
                    Fields.string(p, "tag"),
                    Fields.string(p, "commit"),
                    Fields.string(p, "source"),
                    Fields.string(p, "subdir"),
                    Fields.strings(p, "dependencies"),
                    kinds(p),
                    maven(p),
                    Fields.strings(p, "provides")));
        }
        List<Local> members = new ArrayList<>();
        for (Map<String, Object> m : Fields.objects(doc, "members")) {
            members.add(project(m));
        }
        return new IngotModel(project(root), List.copyOf(packages), List.copyOf(members));
    }

    private static Local project(Map<String, Object> o) {
        return new Local(Fields.string(o, "path"), Fields.string(o, "name"), Fields.string(o, "java"),
                Fields.strings(o, "dependencies"), Fields.strings(o, "devDependencies"), kinds(o), maven(o));
    }

    private static List<Maven> maven(Map<String, Object> o) {
        List<Maven> out = new ArrayList<>();
        for (Map<String, Object> m : Fields.objects(o, "maven")) {
            out.add(new Maven(Fields.required(m, "coordinate"), Fields.string(m, "version"), Fields.string(m, "scope"),
                    Fields.string(m, "providedBy"), Fields.string(m, "kind"), Fields.bool(m, "optional")));
        }
        return List.copyOf(out);
    }

    /** {@code dependencyKinds} as one word per path: the kind, or {@code optional}; absent paths are compile. */
    private static Map<String, String> kinds(Map<String, Object> o) {
        Map<String, Object> kinds = Fields.object(o, "dependencyKinds");
        Map<String, String> out = new LinkedHashMap<>();
        if (kinds == null) {
            return out;
        }
        for (String path : kinds.keySet()) {
            Map<String, Object> k = Fields.object(kinds, path);
            if (k == null) {
                continue;
            }
            String kind = Fields.string(k, "kind");
            if (kind != null) {
                out.put(path, kind);
            } else if (Fields.bool(k, "optional")) {
                out.put(path, "optional");
            }
        }
        return out;
    }

    /** The package at {@code path}, if the build list has it. */
    public Optional<GitPackage> find(String path) {
        return packages.stream().filter(p -> p.path().equals(path)).findFirst();
    }

    /** The member at {@code path}, if the workspace has it. */
    public Optional<Local> member(String path) {
        return members.stream().filter(m -> path.equals(m.path())).findFirst();
    }
}
