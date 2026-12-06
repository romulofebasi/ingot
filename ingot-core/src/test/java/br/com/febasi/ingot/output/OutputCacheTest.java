package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.StoreMaintenance;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-32: the machine-wide output cache of binary mode. Real repositories from
 * {@link GitFixture}, resolved and materialized by the core, compiled with javax.tools.
 */
class OutputCacheTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String JDK = "Test JDK 25.0.1";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path home;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void graph() throws IOException {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.compiledManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java", """
                package com.acme.decimal;

                public final class Decimal {
                    private Decimal() {}

                    public static String format(long cents) {
                        return cents / 100 + "." + String.format("%02d", cents % 100);
                    }
                }
                """);
        decimal.commit("decimal");
        decimal.tag("v0.9.0");
        decimal.file("NOTES.md", "a release that changes no class\n");
        decimal.commit("notes");
        decimal.tag("v0.9.1");

        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.compiledManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL";
                    }
                }
                """);
        money.file("src/main/resources/com/acme/money/currency.txt", "BRL\n");
        money.commit("money");
        money.tag("v1.4.0");
        home = tmp.resolve("home");
    }

    /** A project that requires money and, when {@code decimalVersion} is set, a newer decimal. */
    private Path project(String name, String decimalVersion) throws IOException {
        Path dir = tmp.resolve(name);
        Files.createDirectories(dir);
        String deps = "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n";
        if (decimalVersion != null) {
            deps += "\"" + DECIMAL + "\" = { version = \"" + decimalVersion + "\", git = \"" + decimal.url() + "\" }\n";
        }
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"" + name + "\"\n\n[dependencies]\n" + deps);
        return dir;
    }

    private Map<String, Output> plan(OutputCache cache, Path project) {
        Workspace.LockResult r = new Workspace(project, new GitSource(home, new GitRunner(), w -> {})).lock(false, true);
        return cache.plan(r.resolution(), r.sources());
    }

    private OutputCache cache(String jdk) {
        return new OutputCache(home, jdk, warnings::add);
    }

    private Path jar(OutputCache cache, Output o) {
        return cache.entry(o).resolve(o.jar());
    }

    @Test
    void aSecondProjectReusesTheCompiledDependencyWithoutCompilingItAgain() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> first = plan(cache, project("billing", null));
        assertTrue(cache.ensure(first.get(MONEY), first));
        assertTrue(cache.present(first.get(DECIMAL)), "the closure is compiled first");
        Path decimalJar = jar(cache, first.get(DECIMAL));
        long written = Files.getLastModifiedTime(decimalJar).toMillis();

        Map<String, Output> second = plan(cache, project("ledger", null));

        assertEquals(first.get(MONEY).key(), second.get(MONEY).key());
        assertFalse(cache.ensure(second.get(MONEY), second), "nothing is compiled again");
        assertFalse(cache.ensure(second.get(DECIMAL), second));
        assertEquals(written, Files.getLastModifiedTime(decimalJar).toMillis());
    }

    @Test
    void theCompiledJarRunsAndCarriesResourcesAndTheSourcesJarCarriesSources() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", null));
        Output m = plan.get(MONEY);
        cache.ensure(m, plan);

        URL[] urls = {jar(cache, m).toUri().toURL(), jar(cache, plan.get(DECIMAL)).toUri().toURL()};
        try (URLClassLoader loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            Class<?> type = loader.loadClass("com.acme.money.Money");
            Object value = type.getConstructor(long.class).newInstance(1250L);
            assertEquals("12.50 BRL", type.getMethod("text").invoke(value));
            assertEquals("BRL\n", new String(loader.getResourceAsStream("com/acme/money/currency.txt").readAllBytes(),
                    StandardCharsets.UTF_8));
        }
        try (JarFile sources = new JarFile(cache.entry(m).resolve(m.file("-sources.jar")).toFile())) {
            assertTrue(new String(sources.getInputStream(sources.getEntry("com/acme/money/Money.java")).readAllBytes(),
                    StandardCharsets.UTF_8).contains("public record Money"));
        }
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            // Windows has no POSIX modes; an output is checked against its record instead (docs/store.md#windows).
            assertFalse(Files.isWritable(jar(cache, m)), "outputs are read-only");
        }
    }

    @Test
    void theMetadataNamesTheSelectedVersionsOfTheClosure() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", "0.9.1"));
        Output m = plan.get(MONEY);

        assertEquals("example.com.acme", m.group());
        assertEquals("money", m.name());
        assertEquals(List.of("example.com.acme:decimal:0.9.1"), m.dependencies(), "the build list version, not the manifest minimum");
        assertEquals(List.of(DECIMAL), m.closure());
        assertTrue(m.selfContained());
    }

    @Test
    void theKeyChangesWithTheClosureTheJdkAndTheRecipeInputsButNotWithTheProject() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> against090 = plan(cache, project("billing", null));
        Map<String, Output> against091 = plan(cache, project("ledger", "0.9.1"));
        Map<String, Output> again = plan(cache, project("shop", "0.9.0"));
        Map<String, Output> otherJdk = plan(cache(JDK + ".1"), project("billing", null));

        // decimal 0.9.1 changes no class, yet money compiled against it is another artifact.
        assertNotEquals(against090.get(MONEY).key(), against091.get(MONEY).key());
        assertNotEquals(against090.get(DECIMAL).key(), against091.get(DECIMAL).key());
        assertEquals(against090.get(MONEY).key(), again.get(MONEY).key());
        assertNotEquals(against090.get(MONEY).key(), otherJdk.get(MONEY).key());
        assertNotEquals(against090.get(DECIMAL).key(), otherJdk.get(DECIMAL).key());
    }

    @Test
    void theKeyChangesWithTheRelease() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> before = plan(cache, project("billing", null));
        decimal.manifest("[package]\nname = \"decimal\"\njava = \"11\"\n");
        decimal.commit("java 11");
        decimal.tag("v0.9.2");
        Map<String, Output> after = plan(cache, project("ledger", "0.9.2"));

        assertEquals("11", after.get(DECIMAL).release());
        assertNotEquals(before.get(DECIMAL).key(), after.get(DECIMAL).key());
        cache.ensure(after.get(MONEY), after);
        try (JarFile jar = new JarFile(jar(cache, after.get(DECIMAL)).toFile())) {
            byte[] header = jar.getInputStream(jar.getEntry("com/acme/decimal/Decimal.class")).readNBytes(8);
            assertEquals(55, header[7], "class file major version 55 is Java 11");
        }
    }

    @Test
    void theSameInputsGiveTheSameBytesInAnotherHome() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", null));
        cache.ensure(plan.get(MONEY), plan);
        home = tmp.resolve("other-home");
        OutputCache other = cache(JDK);
        Map<String, Output> otherPlan = plan(other, project("billing", null));
        other.ensure(otherPlan.get(MONEY), otherPlan);

        Output m = plan.get(MONEY);
        assertArrayEquals(Files.readAllBytes(jar(cache, m)), Files.readAllBytes(jar(other, m)));
        assertArrayEquals(Files.readAllBytes(cache.entry(m).resolve(m.file("-sources.jar"))),
                Files.readAllBytes(other.entry(m).resolve(m.file("-sources.jar"))));
    }

    @Test
    void concurrentWritersOfOneKeyPublishOneCompleteEntry() throws Exception {
        Path project = project("billing", null);
        int writers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        try {
            List<Callable<Output>> tasks = new ArrayList<>();
            for (int i = 0; i < writers; i++) {
                tasks.add(() -> {
                    OutputCache cache = cache(JDK);
                    Map<String, Output> plan;
                    synchronized (this) {
                        plan = plan(cache, project);
                    }
                    cache.ensure(plan.get(MONEY), plan);
                    return plan.get(MONEY);
                });
            }
            List<Output> outputs = new ArrayList<>();
            for (Future<Output> f : pool.invokeAll(tasks)) {
                outputs.add(f.get());
            }
            OutputCache cache = cache(JDK);
            Output m = outputs.get(0);
            assertTrue(cache.verify(m), "the published entry is complete");
            assertEquals(2, cache.usage().entries());
            assertEquals(0, cache.usage().temporary(), "every loser removed its temporary directory");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aWriterThatLosesTheRaceKeepsThePublishedEntryAndLeavesNothingBehind() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", null));
        Output d = plan.get(DECIMAL);
        cache.ensure(d, plan);
        Path jar = jar(cache, d);
        Object inode = Files.readAttributes(jar, java.nio.file.attribute.BasicFileAttributes.class).fileKey();

        // The second writer compiled after the first one checked, and publishes after it renamed.
        cache.publish(d, JavaCompilation.compile(d, List.of()));

        assertEquals(inode, Files.readAttributes(jar, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                "the published entry is kept");
        assertTrue(cache.verify(d));
        assertEquals(0, cache.usage().temporary(), "the losing copy is removed");
        assertEquals(1, cache.usage().entries());
    }

    @Test
    void aCompileErrorNamesThePackageTheFileAndTheLine() throws Exception {
        decimal.file("src/main/java/com/acme/decimal/Broken.java", "package com.acme.decimal;\n\nclass Broken { int x = ; }\n");
        decimal.commit("broken");
        decimal.tag("v0.9.3");
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", "0.9.3"));

        IngotException e = assertThrows(IngotException.class, () -> cache.ensure(plan.get(MONEY), plan));

        assertTrue(e.getMessage().startsWith("cannot compile " + DECIMAL + " 0.9.3 (javac --release 17 of "), e.getMessage());
        assertTrue(e.getMessage().contains("src/main/java/com/acme/decimal/Broken.java:3: error: "), e.getMessage());
        assertFalse(cache.present(plan.get(DECIMAL)));
        assertFalse(cache.present(plan.get(MONEY)));
        assertEquals(0, cache.usage().temporary(), "a failed compile leaves nothing behind");
    }

    @Test
    void aPackageWithoutJavaSourcesIsNotCompiledIntoAnEmptyJar() throws Exception {
        // ING-111: every compile of the output cache checks the tree first.
        decimal.git("rm", "-q", "src/main/java/com/acme/decimal/Decimal.java");
        decimal.file("src/main/kotlin/com/acme/decimal/Decimal.kt", "package com.acme.decimal\n\nobject Decimal\n");
        decimal.commit("kotlin");
        decimal.tag("v0.9.5");
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", "0.9.5"));

        IngotException e = assertThrows(IngotException.class, () -> cache.ensure(plan.get(MONEY), plan));

        assertTrue(e.getMessage().startsWith(DECIMAL + " 0.9.5 has no Java sources in src/main/java"), e.getMessage());
        assertFalse(cache.present(plan.get(DECIMAL)), "no empty jar is cached");
    }

    @Test
    void aChangedJarIsCaughtByVerifyAndCompiledAgain() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", null));
        Output m = plan.get(MONEY);
        cache.ensure(m, plan);
        byte[] good = Files.readAllBytes(jar(cache, m));
        assertTrue(cache.verify(m));
        Path jar = jar(cache, m);
        assertTrue(jar.toFile().setWritable(true));
        Files.write(jar, "not a jar".getBytes(StandardCharsets.UTF_8));

        assertFalse(cache.verify(m));

        assertTrue(warnings.get(warnings.size() - 1).contains("was changed: " + m.jar() + " does not match its recorded SHA-256"), warnings.toString());
        assertFalse(cache.present(m));
        assertTrue(cache.ensure(m, plan));
        assertArrayEquals(good, Files.readAllBytes(jar(cache, m)));
    }

    @Test
    void aPackageThatNeedsAMavenArtifactIsCompiledAgainstTheClassPathTheHostResolved() throws Exception {
        // A jar standing in for the artifact a Maven repository serves.
        Path helperSources = tmp.resolve("helper-src/com/acme/helper/Helper.java");
        Files.createDirectories(helperSources.getParent());
        Files.writeString(helperSources, "package com.acme.helper; public final class Helper { public static String hi() { return \"hi\"; } }\n");
        Path helperClasses = tmp.resolve("helper-classes");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", helperClasses.toString(),
                helperSources.toString()));
        decimal.manifest(GitFixture.compiledManifest("decimal", "\"maven:com.acme:helper\" = \"1.0.0\""));
        decimal.file("src/main/java/com/acme/decimal/Greeting.java",
                "package com.acme.decimal; public final class Greeting { public static String text() { return com.acme.helper.Helper.hi(); } }\n");
        decimal.commit("helper");
        decimal.tag("v0.9.4");
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", "0.9.4"));
        Output d = plan.get(DECIMAL);
        Output m = plan.get(MONEY);

        assertEquals(List.of("com.acme:helper:1.0.0"), d.maven());
        assertEquals(List.of("com.acme:helper:1.0.0"), m.maven(), "the closure's artifacts are part of what money compiles against");
        assertFalse(m.selfContained());
        assertEquals(List.of("com.acme:helper:1.0.0"), d.dependencies());
        assertThrows(IllegalArgumentException.class, () -> cache.ensure(m, plan));

        Output storedD = cache.store(d, new CompileClasspath().file(helperClasses), List.of()).orElseThrow();
        Output storedM = cache.store(m, new CompileClasspath().file(helperClasses)
                .output(storedD, jar(cache, storedD)), List.of()).orElseThrow();

        assertTrue(cache.verify(storedD));
        assertTrue(cache.verify(storedM));
        assertFalse(cache.present(d), "ING-74: stored under the key of the class path it was compiled against, not the planned key");
        String pom = Files.readString(cache.entry(storedD).resolve(d.file(".pom")));
        assertTrue(pom.contains("<groupId>com.acme</groupId>") && pom.contains("<artifactId>helper</artifactId>"), pom);
    }

    @Test
    void pruneRemovesOutputsCompiledFromTreesNoLockReferences() throws Exception {
        OutputCache cache = cache(JDK);
        Path kept = project("billing", null);
        Map<String, Output> keptPlan = plan(cache, kept);
        cache.ensure(keptPlan.get(MONEY), keptPlan);
        Path gone = project("ledger", "0.9.1");
        Map<String, Output> gonePlan = plan(cache, gone);
        cache.ensure(gonePlan.get(MONEY), gonePlan);
        assertEquals(4, cache.usage().entries());

        Files.delete(gone.resolve("ingot.lock"));
        GitSource source = new GitSource(home, new GitRunner(), w -> {});
        assertEquals(0, StoreMaintenance.prune(source, Instant.now().minusSeconds(3600)).outputs(), "recent entries are kept");
        StoreMaintenance.Pruned pruned = StoreMaintenance.prune(source, Instant.now().plusSeconds(60));

        assertEquals(2, pruned.outputs(), "money and decimal of the deleted project");
        assertTrue(cache.present(keptPlan.get(MONEY)));
        assertTrue(cache.present(keptPlan.get(DECIMAL)));
        assertFalse(cache.present(gonePlan.get(MONEY)));
        assertFalse(cache.present(gonePlan.get(DECIMAL)));
        StoreMaintenance.Status status = StoreMaintenance.status(source);
        assertEquals(2, status.outputs().entries());
        assertTrue(status.outputs().bytes() > 0);
    }

    @Test
    void anEntryIsAMavenRepositoryWithPomModuleMetadataAndChecksums() throws Exception {
        OutputCache cache = cache(JDK);
        Map<String, Output> plan = plan(cache, project("billing", null));
        Output m = plan.get(MONEY);
        cache.ensure(m, plan);

        Path version = cache.repository(m).resolve("example/com/acme/money/1.4.0");
        try (Stream<Path> files = Files.list(version)) {
            assertEquals(Set.of("money-1.4.0.jar", "money-1.4.0-sources.jar", "money-1.4.0.pom", "money-1.4.0.module"),
                    Set.copyOf(files.map(p -> p.getFileName().toString()).toList()));
        }
        String module = Files.readString(version.resolve("money-1.4.0.module"));
        assertTrue(module.contains("\"org.gradle.jvm.version\": 17"), module);
        assertTrue(module.contains("\"sha256\": \"" + OutputCache.sha256(Files.readAllBytes(version.resolve("money-1.4.0.jar")))
                + "\""), module);
        assertEquals(m, Output.decode(m.encode()));
    }
}
