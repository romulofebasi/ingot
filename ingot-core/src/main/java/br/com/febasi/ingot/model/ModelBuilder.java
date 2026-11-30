package br.com.febasi.ingot.model;

import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Builds the {@code ingot.model/1} document (ADR-0006, docs/model.md) as ordered maps, ready
 * for {@link br.com.febasi.ingot.json.Json}. Fields are only ever added within {@code /1}.
 */
public final class ModelBuilder {
    public static final String SCHEMA = "ingot.model/1";

    private ModelBuilder() {}

    /**
     * A member of a workspace (ADR-0016), presented as a local project.
     *
     * @param path its package path, {@code <repository>/<subdir>}
     * @param subdir its subdirectory, relative to the root directory
     * @param directory its absolute directory
     */
    public record Member(String path, String subdir, Path directory, Manifest manifest) {}

    /**
     * @param hashes content hash per package path, when known
     * @param directories materialized source directory per package path, when known
     */
    public static Map<String, Object> build(Path rootDir, Resolution res, Map<String, String> hashes, Map<String, Path> directories) {
        return build(rootDir, res, hashes, directories, res.root(), List.of());
    }

    /**
     * The model of a workspace: {@code root} is the root manifest as written (the resolution
     * starts from it and its members together), and each member is listed under {@code members}.
     * Without members the document is the one {@link #build(Path, Resolution, Map, Map)} gives.
     */
    public static Map<String, Object> build(Path rootDir, Resolution res, Map<String, String> hashes, Map<String, Path> directories,
            Manifest root, List<Member> members) {
        Map<String, Object> rootNode = new LinkedHashMap<>();
        rootNode.put("name", root.pkg().name());
        rootNode.put("module", root.pkg().module());
        rootNode.put("java", root.pkg().java());
        rootNode.put("directory", rootDir.toAbsolutePath().normalize().toString());
        rootNode.put("dependencies", paths(root.gitDependencies()));
        rootNode.put("devDependencies", paths(root.gitDevDependencies()));
        kinds(rootNode, root);
        Map<String, String> providers = res.providers();
        List<Object> maven = new ArrayList<>(maven(root.mavenDependencies(), "main", providers));
        maven.addAll(maven(root.mavenDevDependencies(), "test", providers));
        rootNode.put("maven", maven);

        List<Object> packages = new ArrayList<>();
        for (ResolvedPackage p : res.packages()) {
            PackageInfo info = p.manifest().pkg();
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("path", p.path());
            n.put("name", info.name());
            n.put("module", info.module());
            n.put("java", info.java());
            n.put("version", p.version());
            n.put("tag", p.tag());
            n.put("commit", p.commit());
            n.put("hash", hashes.get(p.path()));
            n.put("source", p.ref().url());
            if (!p.ref().subdir().isEmpty()) {
                // Added in 0.7.0, only for a package in a repository subdirectory (ADR-0016).
                n.put("subdir", p.ref().subdir());
            }
            Path dir = directories.get(p.path());
            n.put("directory", dir == null ? null : dir.toAbsolutePath().normalize().toString());
            n.put("dependencies", p.dependencies());
            kinds(n, p.manifest());
            n.put("maven", maven(p.manifest().mavenDependencies(), "main", providers));
            n.put("provides", info.provides().stream().map(c -> "maven:" + c).toList());
            packages.add(n);
        }

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("schema", SCHEMA);
        model.put("root", rootNode);
        model.put("packages", packages);
        if (!members.isEmpty()) {
            // Added in 0.7.0, only for the root of a workspace (ADR-0016).
            List<Object> local = new ArrayList<>();
            for (Member m : members) {
                PackageInfo info = m.manifest().pkg();
                Map<String, Object> n = new LinkedHashMap<>();
                n.put("path", m.path());
                n.put("name", info.name());
                n.put("module", info.module());
                n.put("java", info.java());
                n.put("subdir", m.subdir());
                n.put("directory", m.directory().toAbsolutePath().normalize().toString());
                n.put("dependencies", paths(m.manifest().gitDependencies()));
                n.put("devDependencies", paths(m.manifest().gitDevDependencies()));
                kinds(n, m.manifest());
                List<Object> memberMaven = new ArrayList<>(maven(m.manifest().mavenDependencies(), "main", providers));
                memberMaven.addAll(maven(m.manifest().mavenDevDependencies(), "test", providers));
                n.put("maven", memberMaven);
                local.add(n);
            }
            model.put("members", local);
        }
        return model;
    }


    /**
     * {@code dependencyKinds}: the kind of every git dependency that is not {@code compile}
     * (ADR-0017), by path. Added in 0.7.0, only when there is one, so the document of a
     * manifest without kinds is unchanged.
     */
    private static void kinds(Map<String, Object> node, Manifest m) {
        Map<String, Object> kinds = new TreeMap<>();
        for (GitDependency d : m.gitDependencies()) {
            if (d.kind() != DependencyKind.COMPILE) {
                kinds.put(d.path(), kind(new LinkedHashMap<>(), d.kind()));
            }
        }
        if (!kinds.isEmpty()) {
            node.put("dependencyKinds", kinds);
        }
    }

    /** {@code kind} unless compile and {@code optional} when true, the manifest's spelling. */
    private static Map<String, Object> kind(Map<String, Object> n, DependencyKind kind) {
        if (!kind.key().equals(DependencyKind.COMPILE.key())) {
            n.put("kind", kind.key());
        }
        if (kind.optional()) {
            n.put("optional", true);
        }
        return n;
    }

    private static List<String> paths(List<GitDependency> deps) {
        return deps.stream().map(GitDependency::path).sorted().distinct().toList();
    }

    /** Each entry names the package that replaces it ({@code providedBy}), or {@code null} when it is passed through. */
    private static List<Object> maven(List<MavenDependency> deps, String scope, Map<String, String> providers) {
        List<Object> out = new ArrayList<>();
        for (MavenDependency m : deps) {
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("coordinate", m.coordinate());
            n.put("version", m.version());
            n.put("scope", scope);
            n.put("providedBy", providers.get(m.coordinate()));
            kind(n, m.kind());
            out.add(n);
        }
        return out;
    }
}
