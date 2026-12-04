package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.manifest.Dependency;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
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
            List<String> maven, String dir, String module) {
        Pkg(String path, String version, String commit, String hash, String java, List<String> deps, List<String> maven, String dir) {
            this(path, version, commit, hash, java, deps, maven, dir, null);
        }

        Pkg with(String field, String value) {
            return switch (field) {
                case "version" -> new Pkg(path, value, commit, hash, java, deps, maven, dir, module);
                case "commit" -> new Pkg(path, version, value, hash, java, deps, maven, dir, module);
                case "hash" -> new Pkg(path, version, commit, value, java, deps, maven, dir, module);
                case "java" -> new Pkg(path, version, commit, hash, value, deps, maven, dir, module);
                case "maven" -> new Pkg(path, version, commit, hash, java, deps, List.of(value), dir, module);
                case "dir" -> new Pkg(path, version, commit, hash, java, deps, maven, value, module);
                case "module" -> new Pkg(path, version, commit, hash, java, deps, maven, dir, value);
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
            // "path" or "path@kind", "g:a:v" or "g:a:v@kind" (ADR-0017); no suffix is a plain compile entry.
            List<Dependency> deps = new ArrayList<>();
            List<String> paths = new ArrayList<>();
            for (String d : p.deps()) {
                String[] f = d.split("@");
                paths.add(f[0]);
                if (f.length > 1) {
                    deps.add(new GitDependency(f[0], new Requirement.Minimum(Version.parse("1.0.0")), null, "", kind(f[1])));
                }
            }
            for (String m : p.maven()) {
                String[] f = m.split("@");
                String[] gav = f[0].split(":");
                deps.add(f.length > 1 ? new MavenDependency(gav[0], gav[1], gav[2], kind(f[1])) : new MavenDependency(gav[0], gav[1], gav[2]));
            }
            String name = p.path().substring(p.path().lastIndexOf('/') + 1);
            Manifest manifest = new Manifest("", new PackageInfo(name, p.module(), p.java(), null, null, List.of()), deps, List.of());
            resolved.add(new ResolvedPackage(new PackageRef(p.path(), "file:///" + name), p.version(), "v" + p.version(), p.commit(),
                    manifest, paths.stream().sorted().toList()));
            sources.put(p.path(), new Materialized(Path.of(p.dir()), p.hash()));
        }
        Resolution resolution = new Resolution(new Manifest("", new PackageInfo("root", null, null, null, null, List.of()),
                List.of(), List.of()), resolved);
        return new OutputCache(Path.of("/home"), compiler, w -> {}).plan(resolution, sources);
    }

    private static DependencyKind kind(String label) {
        return switch (label) {
            case "compile" -> DependencyKind.COMPILE;
            case "compile-only" -> DependencyKind.COMPILE_ONLY;
            case "runtime-only" -> DependencyKind.RUNTIME_ONLY;
            case "optional" -> DependencyKind.OPTIONAL;
            default -> throw new IllegalArgumentException(label);
        };
    }

    /** {@link #base()} with app's edge to lib, and base's Maven artifact, of the given kinds. */
    private static List<Pkg> kinds(String libEdge, String mavenEdge) {
        return List.of(
                new Pkg(APP, "1.0.0", "a".repeat(40), "sha256:aa", "25", List.of(LIB + libEdge), List.of(), "/src/app"),
                new Pkg(LIB, "2.0.0", "b".repeat(40), "sha256:bb", "25", List.of(BASE), List.of(), "/src/lib"),
                new Pkg(BASE, "3.0.0", "c".repeat(40), "sha256:cc", "21", List.of(), List.of("com.acme:helper:1.0.0" + mavenEdge),
                        "/src/base"));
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
    void theModuleNameEntersTheKeyOfItsPackageOnly() {
        // ING-75: the name is written into the jar's manifest, so another name is another jar.
        String before = key(base(), LIB);
        String named = key(change(LIB, "module", "com.acme.lib"), LIB);
        assertNotEquals(before, named);
        assertNotEquals(named, key(change(LIB, "module", "com.acme.library"), LIB));
        assertEquals(named, key(change(LIB, "module", "com.acme.lib"), LIB));
        assertEquals("com.acme.lib", plan("JDK 25.0.1", change(LIB, "module", "com.acme.lib")).get(LIB).moduleName());
        assertEquals("", plan("JDK 25.0.1", base()).get(LIB).moduleName());
        assertEquals(key(base(), BASE), key(change(LIB, "module", "com.acme.lib"), BASE), "a package lib depends on");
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

    @Test
    void anExplicitCompileKindLeavesEveryKeyAsItWas() {
        // ADR-0017: manifests written before kinds existed keep their outputs.
        Map<String, Output> before = plan("JDK 25.0.1", base());
        Map<String, Output> spelled = plan("JDK 25.0.1", kinds("@compile", "@compile"));
        for (String path : List.of(APP, LIB, BASE)) {
            assertEquals(before.get(path).key(), spelled.get(path).key(), path);
            assertEquals(before.get(path).closure(), spelled.get(path).closure(), path);
        }
    }

    @Test
    void aCompileOnlyDependencyIsCompiledAgainstAndEntersTheKeyWithItsKind() {
        Map<String, Output> plain = plan("JDK 25.0.1", base());
        Map<String, Output> compileOnly = plan("JDK 25.0.1", kinds("@compile-only", ""));

        assertEquals(List.of(BASE, LIB), compileOnly.get(APP).closure(), "lib and what lib exports are on app's compile class path");
        assertNotEquals(plain.get(APP).key(), compileOnly.get(APP).key(), "the metadata of app differs, so the output does");
        assertEquals(List.of("compile-only example.com.acme:lib:2.0.0"), compileOnly.get(APP).kinds());
        assertNotEquals(compileOnly.get(APP).key(), plan("JDK 25.0.1", kinds("@compile-only", "").stream()
                .map(p -> p.path().equals(BASE) ? p.with("hash", "sha256:changed") : p).toList()).get(APP).key(),
                "every package app compiles against enters its key");
        assertNotEquals(compileOnly.get(APP).key(), plan("JDK 25.0.1", kinds("@optional", "")).get(APP).key());
    }

    @Test
    void aRuntimeOnlyDependencyIsNotCompiledAgainstButItsSelectedVersionEntersTheKey() {
        Map<String, Output> runtimeOnly = plan("JDK 25.0.1", kinds("@runtime-only", ""));

        assertEquals(List.of(), runtimeOnly.get(APP).closure(), "app does not compile against lib or base");
        assertEquals(List.of(), runtimeOnly.get(APP).maven());
        String key = runtimeOnly.get(APP).key();
        List<Pkg> otherHash = kinds("@runtime-only", "").stream()
                .map(p -> p.path().equals(LIB) ? p.with("hash", "sha256:changed") : p).toList();
        assertEquals(key, plan("JDK 25.0.1", otherHash).get(APP).key(), "the class files of app do not depend on lib");
        List<Pkg> otherVersion = kinds("@runtime-only", "").stream()
                .map(p -> p.path().equals(LIB) ? p.with("version", "2.1.0") : p).toList();
        assertNotEquals(key, plan("JDK 25.0.1", otherVersion).get(APP).key(), "the metadata names lib's selected version");
    }

    @Test
    void onlyMavenArtifactsOnTheCompileClassPathMakeTheOutputNeedTheHost() {
        Map<String, Output> runtimeOnly = plan("JDK 25.0.1", kinds("", "@runtime-only"));
        assertTrue(runtimeOnly.get(BASE).selfContained(), "a runtime-only artifact is not needed to compile base");
        assertTrue(runtimeOnly.get(APP).selfContained());
        assertEquals(List.of("runtime-only com.acme:helper:1.0.0"), runtimeOnly.get(BASE).kinds());

        Map<String, Output> compileOnly = plan("JDK 25.0.1", kinds("", "@compile-only"));
        assertFalse(compileOnly.get(BASE).selfContained(), "base compiles against its compile-only artifact");
        assertFalse(compileOnly.get(LIB).selfContained(), "lib does not inherit it, but compiles against base, which needs the host");
        assertEquals(List.of("com.acme:helper:1.0.0"), compileOnly.get(LIB).maven());
        assertNotEquals(plan("JDK 25.0.1", base()).get(BASE).key(), compileOnly.get(BASE).key());
    }
}
