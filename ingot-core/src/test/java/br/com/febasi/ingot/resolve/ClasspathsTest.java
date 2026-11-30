package br.com.febasi.ingot.resolve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.source.PackageRef;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * ADR-0017: which class paths a selected package is on, by the kinds of the edges that reach
 * it. The rules standalone mode (ING-16) and the compile key of binary mode (ING-32) follow.
 */
class ClasspathsTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String API = "example.com/acme/api";
    private static final String BINDING = "example.com/acme/binding";
    private static final String PLUGIN = "example.com/acme/plugin";
    private static final String EXTRA = "example.com/acme/extra";
    private static final String SHARED = "example.com/acme/shared";
    private static final String CORE = "example.com/acme/core";
    private static final String FORK = "example.com/acme/fork";

    private static ResolvedPackage pkg(String path, String deps) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        Manifest m = ManifestParser.parse(path + "/ingot.toml", "[package]\nname = \"" + name + "\"\n" + deps);
        String commit = (Integer.toHexString(path.hashCode()) + "0".repeat(40)).substring(0, 40);
        List<String> paths = m.gitDependencies().stream().map(GitDependency::path).sorted().toList();
        return new ResolvedPackage(new PackageRef(path, "https://" + path + ".git"), "1.0.0", "v1.0.0", commit, m, paths);
    }

    /**
     * lib: api compile-only, binding runtime-only, plugin optional, shared compile; plugin
     * requires extra; shared requires core; binding requires core. Maven artifacts of each kind.
     */
    private static Resolution graph(String rootDeps, String rootDevDeps) {
        List<ResolvedPackage> packages = new ArrayList<>();
        packages.add(pkg(LIB, """
                [dependencies]
                "example.com/acme/api" = { version = "1.0.0", kind = "compile-only" }
                "example.com/acme/binding" = { version = "1.0.0", kind = "runtime-only" }
                "example.com/acme/plugin" = { version = "1.0.0", optional = true }
                "example.com/acme/shared" = "1.0.0"
                "maven:jakarta.servlet:jakarta.servlet-api" = { version = "6.1.0", kind = "compile-only" }
                "maven:org.slf4j:slf4j-simple" = { version = "2.0.16", kind = "runtime-only" }
                "maven:com.acme:integration" = { version = "1.0", optional = true }
                "maven:org.slf4j:slf4j-api" = "2.0.16"
                """));
        packages.add(pkg(API, ""));
        packages.add(pkg(BINDING, "[dependencies]\n\"example.com/acme/core\" = \"1.0.0\"\n"));
        packages.add(pkg(PLUGIN, "[dependencies]\n\"example.com/acme/extra\" = \"1.0.0\"\n"));
        packages.add(pkg(EXTRA, ""));
        packages.add(pkg(SHARED, "[dependencies]\n\"example.com/acme/core\" = \"1.0.0\"\n\"maven:com.acme:shared-maven\" = \"1.0\"\n"));
        packages.add(pkg(CORE, ""));
        packages.sort((a, b) -> a.path().compareTo(b.path()));
        Manifest root = ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n[dependencies]\n" + rootDeps
                + "\n[dev-dependencies]\n" + rootDevDeps);
        return new Resolution(root, packages);
    }

    private static Resolution graph() {
        return graph("\"example.com/acme/lib\" = \"1.0.0\"\n", "");
    }

    private static List<String> coordinates(Classpaths.Classpath cp) {
        return cp.maven().stream().map(m -> m.coordinate() + ":" + m.version()).toList();
    }

    @Test
    void aPackageCompilesAgainstEveryCompileEdgeAndTheirCompileClosure() {
        Classpaths.Classpath cp = new Classpaths(graph()).compile(LIB);

        assertEquals(List.of(API, CORE, EXTRA, PLUGIN, SHARED), cp.packages(),
                "compile-only and optional edges compile the package; plugin brings extra; runtime-only binding does not");
        assertEquals(List.of("jakarta.servlet:jakarta.servlet-api:6.1.0", "com.acme:integration:1.0", "org.slf4j:slf4j-api:2.0.16",
                "com.acme:shared-maven:1.0"), coordinates(cp));
    }

    @Test
    void aConsumerCompilesAgainstCompileEdgesOnly() {
        Classpaths.Classpath cp = new Classpaths(graph()).rootCompile();

        assertEquals(List.of(CORE, LIB, SHARED), cp.packages(), "api, binding and plugin are not inherited for compiling");
        assertEquals(List.of("org.slf4j:slf4j-api:2.0.16", "com.acme:shared-maven:1.0"), coordinates(cp));
    }

    @Test
    void aConsumerRunsWithCompileAndRuntimeOnlyEdgesButNeverCompileOnlyOrOptionalOnes() {
        Classpaths.Classpath cp = new Classpaths(graph()).rootRuntime();

        assertEquals(List.of(BINDING, CORE, LIB, SHARED), cp.packages());
        assertEquals(List.of("org.slf4j:slf4j-simple:2.0.16", "org.slf4j:slf4j-api:2.0.16", "com.acme:shared-maven:1.0"),
                coordinates(cp));
    }

    @Test
    void theRootsOwnKindsApplyToItsOwnClassPaths() {
        Resolution r = graph("""
                "example.com/acme/lib" = { version = "1.0.0", kind = "compile-only" }
                "example.com/acme/binding" = { version = "1.0.0", kind = "runtime-only" }
                "example.com/acme/plugin" = { version = "1.0.0", optional = true }
                """, "\"example.com/acme/extra\" = \"1.0.0\"\n");
        Classpaths c = new Classpaths(r);

        assertEquals(List.of(CORE, EXTRA, LIB, PLUGIN, SHARED), c.rootCompile().packages(),
                "the root compiles against its compile-only and optional dependencies, not its runtime-only one");
        assertEquals(List.of(BINDING, CORE, EXTRA, PLUGIN), c.rootRuntime().packages(),
                "the root runs with its optional dependency, not with its compile-only one");
        assertEquals(List.of(CORE, EXTRA, LIB, PLUGIN, SHARED), c.rootTestCompile().packages());
        assertEquals(List.of(BINDING, CORE, EXTRA, LIB, PLUGIN, SHARED), c.rootTestRuntime().packages(),
                "tests run with compile-only dependencies, as Maven's provided scope, and with dev-dependencies");
    }

    @Test
    void aPackageOnAClassPathThroughAnyEdgeIsOnIt() {
        // core is runtime-only through binding and compile through shared: a union, never a removal.
        Resolution r = graph("\"example.com/acme/lib\" = \"1.0.0\"\n\"example.com/acme/core\" = { version = \"1.0.0\", kind = \"compile-only\" }\n", "");
        assertTrue(new Classpaths(r).rootRuntime().packages().contains(CORE));
    }

    @Test
    void aProvidedCoordinateIsAnEdgeToItsPackageWithTheMavenEntrysKind() {
        ResolvedPackage fork = pkg(FORK, "");
        fork = new ResolvedPackage(fork.ref(), fork.version(), fork.tag(), fork.commit(),
                ManifestParser.parse("fork/ingot.toml", "[package]\nname = \"fork\"\nprovides = [\"maven:com.acme:money\"]\n"), List.of());
        ResolvedPackage user = pkg(LIB, "[dependencies]\n\"maven:com.acme:money\" = { version = \"2.0\", kind = \"compile-only\" }\n");
        Manifest root = ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n[dependencies]\n\"example.com/acme/lib\" = \"1.0.0\"\n");
        Resolution r = new Resolution(root, List.of(fork, user));

        assertEquals(Map.of(FORK, DependencyKind.COMPILE_ONLY), r.edges(user));
        assertEquals(List.of(FORK), new Classpaths(r).compile(LIB).packages());
        assertEquals(List.of(LIB), new Classpaths(r).rootRuntime().packages(), "the fork is compile-only for lib");
        assertEquals(List.of(), new Classpaths(r).compile(LIB).maven());
    }

    @Test
    void anEdgeDeclaredTwiceWithIncompatibleKindsIsAnError() {
        ResolvedPackage fork = new ResolvedPackage(new PackageRef(FORK, "https://" + FORK + ".git"), "1.0.0", "v1.0.0", "f".repeat(40),
                ManifestParser.parse("fork/ingot.toml", "[package]\nname = \"fork\"\nprovides = [\"maven:com.acme:money\"]\n"), List.of());
        ResolvedPackage twice = pkg(LIB, """
                [dependencies]
                "example.com/acme/fork" = { version = "1.0.0", kind = "compile-only" }
                "maven:com.acme:money" = { version = "2.0", kind = "runtime-only" }
                """);
        Manifest root = ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n");
        IngotException e = assertThrows(IngotException.class, () -> new Resolution(root, List.of(fork, twice)));
        assertEquals(LIB + "@1.0.0 depends on " + FORK + " twice, with kind = \"compile-only\" and, through maven:com.acme:money"
                + " which it provides, with kind = \"runtime-only\"; give both the same kind", e.getMessage());

        ResolvedPackage compatible = pkg(LIB, """
                [dependencies]
                "example.com/acme/fork" = { version = "1.0.0", kind = "compile-only" }
                "maven:com.acme:money" = "2.0"
                """);
        assertEquals(Map.of(FORK, DependencyKind.COMPILE), new Resolution(root, List.of(fork, compatible)).edges(compatible),
                "compile covers every other kind");
    }

    @Test
    void withoutKindsEveryClassPathIsTheTransitiveClosure() {
        Resolution r = new Resolution(ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n[dependencies]\n\"example.com/acme/shared\" = \"1.0.0\"\n"),
                List.of(pkg(CORE, ""), pkg(SHARED, "[dependencies]\n\"example.com/acme/core\" = \"1.0.0\"\n\"maven:com.acme:shared-maven\" = \"1.0\"\n")));
        Classpaths c = new Classpaths(r);
        for (Classpaths.Classpath cp : List.of(c.rootCompile(), c.rootRuntime(), c.rootTestCompile(), c.rootTestRuntime())) {
            assertEquals(List.of(CORE, SHARED), cp.packages());
            assertEquals(List.of(new MavenDependency("com.acme", "shared-maven", "1.0")), cp.maven());
        }
    }
}
