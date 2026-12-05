package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.lock.ProcessorPath;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.manifest.AnnotationProcessor;
import br.com.febasi.ingot.manifest.BuildInfo;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.ProcessorFixture;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-43 (ADR-0020 rules 11 and 12): binary mode compiles a package with its declared
 * processors on an explicit processor path. Processors and their options enter the key, the
 * generated sources reach the sources jar, and a deterministic processor gives the same bytes.
 */
class ProcessorOutputTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String BILLING = "example.com/acme/billing";
    private static final String JDK = "Test JDK 25.0.1";

    @TempDir
    Path tmp;

    /** money at v1.0.0 with processor 1.0.0 and no option, v1.1.0 with 1.1.0, v1.2.0 with 1.1.0 and an option. */
    private GitFixture money() {
        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.file("src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                public final class Money {
                    private Money() {}

                    public static String generated() {
                        return MoneyGen.describe();
                    }
                }
                """);
        String[][] releases = {{"v1.0.0", "1.0.0", ""}, {"v1.1.0", "1.1.0", ""},
                {"v1.2.0", "1.1.0", "processor-options = { \"gen.greeting\" = \"ola\" }\n"}};
        for (String[] r : releases) {
            money.manifest("[package]\nname = \"money\"\n\n[build]\nannotation-processors = [\"" + ProcessorFixture.coordinate(r[1])
                    + "\"]\n" + r[2]);
            money.commit("money " + r[0]);
            money.tag(r[0]);
        }
        return money;
    }

    private Map<String, Output> plan(Path home, GitFixture money, String version) throws IOException {
        GitFixture billing = GitFixture.create(tmp.resolve("billing-" + version + "-" + home.getFileName()));
        billing.manifest(GitFixture.packageManifest("billing",
                "\"" + MONEY + "\" = { version = \"" + version + "\", git = \"" + money.url() + "\" }"));
        billing.file("src/main/java/com/acme/billing/Billing.java",
                "package com.acme.billing; public final class Billing { public static String m() { return com.acme.money.Money.generated(); } }\n");
        billing.commit("billing");
        billing.tag("v1.0.0");
        Path app = tmp.resolve("app-" + version + "-" + home.getFileName());
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n\"" + BILLING
                + "\" = { version = \"1.0.0\", git = \"" + billing.url() + "\" }\n");
        Workspace.LockResult r = new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).lock(false, true);
        // The build pins money's processor path, as a bridge or standalone mode does before compiling.
        String processor = version.equals("1.0.0") ? "1.0.0" : "1.1.0";
        Processors.verify(app, MONEY, List.of(GEN + ":" + processor), List.of(new Processors.Jar(GEN, processor, processorJar(processor))),
                false);
        lastLock = Lockfile.read(app).orElseThrow();
        lastResult = r;
        return new OutputCache(home, JDK, w -> {}).plan(r.resolution(), r.sources(), lastLock);
    }

    private static final String GEN = ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT;
    private Lockfile lastLock;
    private Workspace.LockResult lastResult;

    private Path processorJar(String version) throws IOException {
        Path p = tmp.resolve("processors").resolve("gen-processor-" + version + ".jar");
        Files.createDirectories(p.getParent());
        Files.write(p, ProcessorFixture.jar(version));
        return p;
    }

    @Test
    void processorsAndTheirOptionsEnterTheKeyAndMakeThePackageAndItsConsumersHostBuilt() throws IOException {
        GitFixture money = money();
        Path home = tmp.resolve("home");
        Output v10 = plan(home, money, "1.0.0").get(MONEY);
        Map<String, Output> plan11 = plan(home, money, "1.1.0");
        Output v12 = plan(home, money, "1.2.0").get(MONEY);

        assertEquals(List.of(ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT + ":1.0.0"), v10.processors());
        assertEquals(List.of("gen.greeting=ola"), v12.processorOptions());
        assertNotEquals(v10.key(), plan11.get(MONEY).key());
        assertNotEquals(plan11.get(MONEY).key(), v12.key());
        assertFalse(plan11.get(MONEY).selfContained(), "the host resolves the processor path");
        assertFalse(plan11.get(BILLING).selfContained(), "billing compiles against money, which the host builds");
        assertEquals(plan11.get(MONEY).processors(), Output.decode(plan11.get(MONEY).encode()).processors());
    }

    private Path store(Path home, Output o, Map<String, Output> plan, List<Path> classpath, String processor) throws IOException {
        OutputCache cache = new OutputCache(home, JDK, w -> {});
        CompileClasspath cp = new CompileClasspath();
        classpath.forEach(p -> cp.file(p.getFileName().toString(), p));
        cache.store(o, cp, List.of(processorJar(processor)));
        return cache.entry(o).resolve(o.jar());
    }

    @Test
    void theProcessorRunsAndItsSourcesAndResourcesShipReproducibly() throws Exception {
        GitFixture money = money();
        Path home = tmp.resolve("home");
        Map<String, Output> plan = plan(home, money, "1.2.0");
        Output o = plan.get(MONEY);

        Path jar = store(home, o, plan, List.of(), "1.1.0");

        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            Object text = loader.loadClass("com.acme.money.Money").getMethod("generated").invoke(null);
            assertEquals("ola from Money by gen 1.1.0", text);
        }
        try (JarFile j = new JarFile(jar.toFile())) {
            assertNotNull(j.getEntry("com/acme/money/MoneyGen.class"));
            assertEquals("ola from Money by gen 1.1.0\n", new String(j.getInputStream(j.getEntry("META-INF/gen/com.acme.money.Money.txt"))
                    .readAllBytes(), StandardCharsets.UTF_8));
        }
        Path sources = new OutputCache(home, JDK, w -> {}).entry(o).resolve(o.file("-sources.jar"));
        try (JarFile j = new JarFile(sources.toFile())) {
            assertNotNull(j.getEntry("com/acme/money/MoneyGen.java"), "generated sources are part of the API consumers see");
            assertNotNull(j.getEntry("com/acme/money/Money.java"));
        }

        Path other = tmp.resolve("other-home");
        Map<String, Output> again = plan(other, money, "1.2.0");
        assertEquals(o.key(), again.get(MONEY).key());
        Path second = store(other, again.get(MONEY), again, List.of(), "1.1.0");
        assertArrayEquals(Files.readAllBytes(jar), Files.readAllBytes(second));
        assertArrayEquals(Files.readAllBytes(sources), Files.readAllBytes(
                new OutputCache(other, JDK, w -> {}).entry(again.get(MONEY)).resolve(o.file("-sources.jar"))));
        assertTrue(Files.readString(new OutputCache(home, JDK, w -> {}).entry(o).resolve(OutputCache.RECORD))
                .contains("processor " + ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT + ":1.1.0"));
    }

    /** {@code resolution} with the {@code [build]} of {@code path} replaced; the sources, commit and content hash stay. */
    private static Resolution withBuild(Resolution resolution, String path, BuildInfo build) {
        List<ResolvedPackage> packages = new ArrayList<>();
        for (ResolvedPackage p : resolution.packages()) {
            Manifest m = p.manifest();
            packages.add(!p.path().equals(path) ? p : new ResolvedPackage(p.ref(), p.version(), p.tag(), p.commit(),
                    new Manifest(m.source(), m.pkg(), m.dependencies(), m.devDependencies(), m.workspace(), m.mavenRepositories(), build,
                            m.allowedProcessors()), p.dependencies()));
        }
        return new Resolution(resolution.root(), packages);
    }

    @Test
    void theKeyNamesTheProcessorsAndOptionsItselfNotOnlyThroughTheContentHash() throws IOException {
        GitFixture money = money();
        Path home = tmp.resolve("home");
        plan(home, money, "1.2.0");
        Workspace.LockResult r = new Workspace(tmp.resolve("app-1.2.0-home"), new GitSource(home, new GitRunner(), w -> {}))
                .lock(false, false);
        OutputCache cache = new OutputCache(home, JDK, w -> {});
        AnnotationProcessor v11 = new AnnotationProcessor(ProcessorFixture.GROUP, ProcessorFixture.ARTIFACT, "1.1.0");
        AnnotationProcessor v10 = new AnnotationProcessor(ProcessorFixture.GROUP, ProcessorFixture.ARTIFACT, "1.0.0");
        String base = cache.plan(withBuild(r.resolution(), MONEY, new BuildInfo(List.of(v11), Map.of("gen.greeting", "ola"))),
                r.sources()).get(MONEY).key();

        assertNotEquals(base, cache.plan(withBuild(r.resolution(), MONEY, new BuildInfo(List.of(v10), Map.of("gen.greeting", "ola"))),
                r.sources()).get(MONEY).key(), "another processor version");
        assertNotEquals(base, cache.plan(withBuild(r.resolution(), MONEY, new BuildInfo(List.of(v11), Map.of("gen.greeting", "oi"))),
                r.sources()).get(MONEY).key(), "another option");
        assertNotEquals(base, cache.plan(withBuild(r.resolution(), MONEY, BuildInfo.EMPTY), r.sources()).get(MONEY).key(),
                "no processors");
    }

    @Test
    void theKeyNamesThePinnedProcessorBytesAndAnUnpinnedOrDifferentPathIsNeverStored() throws IOException {
        GitFixture money = money();
        Path home = tmp.resolve("home");
        Output pinned = plan(home, money, "1.2.0").get(MONEY);
        assertEquals(List.of(GEN + ":1.1.0 " + Processors.sha256(processorJar("1.1.0"))), pinned.processorJars());

        // Another project on the same machine pins other bytes for the same coordinates (a mirror,
        // another mediation, an accepted replaced release): another key, so no shared output.
        List<ProcessorLockEntry> other = lastLock.processors().stream()
                .map(e -> new ProcessorLockEntry(e.pkg(), e.artifact(), e.version(), "sha256:" + "e".repeat(64))).toList();
        Lockfile otherLock = lastLock.withProcessors(other, List.of(ProcessorPath.of(MONEY, List.of(GEN + ":1.1.0"), other)));
        OutputCache cache = new OutputCache(home, JDK, w -> {});
        Output otherBytes = cache.plan(lastResult.resolution(), lastResult.sources(), otherLock).get(MONEY);
        assertNotEquals(pinned.key(), otherBytes.key());

        // Without pins the key cannot name the bytes: compiled, never stored.
        Output unpinned = cache.plan(lastResult.resolution(), lastResult.sources()).get(MONEY);
        assertEquals(List.of(), unpinned.processorJars());
        cache.store(unpinned, new CompileClasspath(), List.of(processorJar("1.1.0")));
        assertFalse(cache.present(unpinned));

        // A path whose bytes differ from the key's pins is never stored under that key.
        cache.store(otherBytes, new CompileClasspath(), List.of(processorJar("1.1.0")));
        assertFalse(cache.present(otherBytes));
        cache.store(pinned, new CompileClasspath(), List.of(processorJar("1.1.0")));
        assertTrue(cache.present(pinned));
    }
}
