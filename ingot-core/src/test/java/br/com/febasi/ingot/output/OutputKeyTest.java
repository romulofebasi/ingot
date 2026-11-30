package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import br.com.febasi.ingot.manifest.Dependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * ING-32: the compile key covers every input of the compile and nothing else. One input
 * changes at a time on an in-memory build list: app requires lib, lib requires base.
 */
class OutputKeyTest {
    private static final String APP = "example.com/acme/app";
    private static final String LIB = "example.com/acme/lib";
    private static final String BASE = "example.com/acme/base";

    /** One package of the build list, with the fields the key may depend on. */
    private record Pkg(String path, String version, String commit, String hash, String java, List<String> deps,
            List<String> maven, String dir) {
        Pkg with(String field, String value) {
            return switch (field) {
                case "version" -> new Pkg(path, value, commit, hash, java, deps, maven, dir);
                case "commit" -> new Pkg(path, version, value, hash, java, deps, maven, dir);
                case "hash" -> new Pkg(path, version, commit, value, java, deps, maven, dir);
                case "java" -> new Pkg(path, version, commit, hash, value, deps, maven, dir);
                case "maven" -> new Pkg(path, version, commit, hash, java, deps, List.of(value), dir);
                case "dir" -> new Pkg(path, version, commit, hash, java, deps, maven, value);
                default -> throw new IllegalArgumentException(field);
            };
        }
    }

    private static List<Pkg> base() {
        return List.of(
                new Pkg(APP, "1.0.0", "a".repeat(40), "sha256:aa", "25", List.of(LIB), List.of(), "/src/app"),
                new Pkg(LIB, "2.0.0", "b".repeat(40), "sha256:bb", "25", List.of(BASE), List.of(), "/src/lib"),
                new Pkg(BASE, "3.0.0", "c".repeat(40), "sha256:cc", "21", List.of(), List.of("com.acme:helper:1.0.0"), "/src/base"));
    }

    private static Map<String, Output> plan(String compiler, List<Pkg> packages) {
        List<ResolvedPackage> resolved = new ArrayList<>();
        Map<String, Materialized> sources = new LinkedHashMap<>();
        for (Pkg p : packages) {
            List<Dependency> deps = new ArrayList<>();
            for (String m : p.maven()) {
                String[] gav = m.split(":");
                deps.add(new MavenDependency(gav[0], gav[1], gav[2]));
            }
            String name = p.path().substring(p.path().lastIndexOf('/') + 1);
            Manifest manifest = new Manifest("", new PackageInfo(name, null, p.java(), null, null, List.of()), deps, List.of());
            resolved.add(new ResolvedPackage(new PackageRef(p.path(), "file:///" + name), p.version(), "v" + p.version(), p.commit(),
                    manifest, p.deps()));
            sources.put(p.path(), new Materialized(Path.of(p.dir()), p.hash()));
        }
        Resolution resolution = new Resolution(new Manifest("", new PackageInfo("root", null, null, null, null, List.of()),
                List.of(), List.of()), resolved);
        return new OutputCache(Path.of("/home"), compiler, w -> {}).plan(resolution, sources);
    }

    private static List<Pkg> change(String path, String field, String value) {
        return base().stream().map(p -> p.path().equals(path) ? p.with(field, value) : p).toList();
    }

    private static String key(List<Pkg> packages, String path) {
        return plan("JDK 25.0.1", packages).get(path).key();
    }

    @Test
    void everyInputOfTheCompileOfAPackageOrOfItsClosureChangesItsKey() {
        String before = key(base(), APP);
        for (String field : List.of("version", "commit", "hash", "java")) {
            for (String path : List.of(APP, LIB, BASE)) {
                String value = field.equals("java") ? "17" : field + "-changed";
                assertNotEquals(before, key(change(path, field, value), APP), field + " of " + path);
            }
        }
        assertNotEquals(before, key(change(BASE, "maven", "com.acme:helper:1.0.1"), APP), "a Maven artifact of the closure");
        assertNotEquals(before, plan("JDK 25.0.2", base()).get(APP).key(), "the JDK");
    }

    @Test
    void whatTheCompileDoesNotReadLeavesTheKeyAlone() {
        assertEquals(key(base(), APP), key(change(APP, "dir", "/elsewhere/app"), APP), "where the tree is on disk");
        assertEquals(key(base(), BASE), key(change(APP, "commit", "d".repeat(40)), BASE), "a package that depends on it");
        assertEquals(key(base(), LIB), key(change(APP, "version", "9.0.0"), LIB));
    }

    @Test
    void theClosureIsTransitiveAndItsMavenArtifactsMakeTheOutputNeedTheHost() {
        Map<String, Output> plan = plan("JDK 25.0.1", base());

        assertEquals(List.of(BASE, LIB), plan.get(APP).closure());
        assertEquals(List.of("example.com.acme:lib:2.0.0"), plan.get(APP).dependencies(), "metadata lists direct dependencies");
        assertEquals(List.of("com.acme:helper:1.0.0"), plan.get(APP).maven());
        assertEquals(List.of("example.com/acme/app@1.0.0-aaaaaaaaaaaa", "example.com/acme/base@3.0.0-cccccccccccc",
                "example.com/acme/lib@2.0.0-bbbbbbbbbbbb"), plan.get(APP).trees());
        assertEquals("21", plan.get(BASE).release());
    }
}
