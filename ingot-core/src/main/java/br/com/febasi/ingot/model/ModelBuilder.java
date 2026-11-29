package br.com.febasi.ingot.model;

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

/**
 * Builds the {@code ingot.model/1} document (ADR-0006, docs/model.md) as ordered maps, ready
 * for {@link br.com.febasi.ingot.json.Json}. Fields are only ever added within {@code /1}.
 */
public final class ModelBuilder {
    public static final String SCHEMA = "ingot.model/1";

    private ModelBuilder() {}

    /**
     * @param hashes content hash per package path, when known
     * @param directories materialized source directory per package path, when known
     */
    public static Map<String, Object> build(Path rootDir, Resolution res, Map<String, String> hashes, Map<String, Path> directories) {
        Manifest root = res.root();
        Map<String, Object> rootNode = new LinkedHashMap<>();
        rootNode.put("name", root.pkg().name());
        rootNode.put("module", root.pkg().module());
        rootNode.put("java", root.pkg().java());
        rootNode.put("directory", rootDir.toAbsolutePath().normalize().toString());
        rootNode.put("dependencies", paths(root.gitDependencies()));
        rootNode.put("devDependencies", paths(root.gitDevDependencies()));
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
            Path dir = directories.get(p.path());
            n.put("directory", dir == null ? null : dir.toAbsolutePath().normalize().toString());
            n.put("dependencies", p.dependencies());
            n.put("maven", maven(p.manifest().mavenDependencies(), "main", providers));
            n.put("provides", info.provides().stream().map(c -> "maven:" + c).toList());
            packages.add(n);
        }

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("schema", SCHEMA);
        model.put("root", rootNode);
        model.put("packages", packages);
        return model;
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
            out.add(n);
        }
        return out;
    }
}
