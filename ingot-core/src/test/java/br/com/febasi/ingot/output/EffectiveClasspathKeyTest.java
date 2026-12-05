package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.CacheTransport;
import br.com.febasi.ingot.StoreMaintenance;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-74: an output compiled by a host build against the class path it resolved is keyed by that
 * effective class path. decimal needs the Maven artifact {@code com.acme:helper}; money compiles
 * against decimal. Two jars of helper stand for the versions two hosts may resolve.
 */
class EffectiveClasspathKeyTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private Path worker;
    private Path workerHome;
    private Workspace.LockResult lock;
    private Path helper1;
    private Path helper2;

    @BeforeEach
    void graph() throws Exception {
        helper1 = helper("1.0.0", 1);
        helper2 = helper("2.0.0", 2);
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal", "\"maven:com.acme:helper\" = \"1.0.0\""));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java",
                "package com.acme.decimal; public class Decimal { public static int v() { return com.acme.helper.Helper.VERSION; } }\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.0");
        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java",
                "package com.acme.money; public class Money { public static int v() { return com.acme.decimal.Decimal.v(); } }\n");
        money.commit("money");
        money.tag("v1.4.0");
        worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        Files.writeString(worker.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        workerHome = tmp.resolve("worker-home");
        lock = new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})).lock(false, true);
    }

    private Map<String, Output> plan(Path home) {
        return new OutputCache(home, w -> {}).plan(lock.resolution(), lock.sources());
    }

    @Test
    void theKeyOfAPackageWithoutMavenArtifactsStaysThePlannedOne() throws Exception {
        GitFixture alone = GitFixture.create(tmp.resolve("alone"));
        alone.manifest(GitFixture.packageManifest("alone"));
        alone.file("src/main/java/com/acme/alone/A.java", "package com.acme.alone; public class A {}\n");
        alone.commit("alone");
        alone.tag("v1.0.0");
        Path project = tmp.resolve("alone-project");
        Files.createDirectories(project);
        Files.writeString(project.resolve("ingot.toml"), "[package]\nname = \"p\"\n\n[dependencies]\n"
                + "\"example.com/acme/alone\" = { version = \"1.0.0\", git = \"" + alone.url() + "\" }\n");
        Workspace.LockResult r = new Workspace(project, new GitSource(workerHome, new GitRunner(), w -> {})).lock(false, true);
        Output planned = new OutputCache(workerHome, w -> {}).plan(r.resolution(), r.sources()).get("example.com/acme/alone");

        assertSame(planned, OutputCache.effective(planned, List.of("maven com.acme:x:1 sha256:" + "a".repeat(64))),
                "the plan fixes its class path, so existing caches keep their hits");
    }

    @Test
    void theEffectiveKeyNamesEveryEntryOfTheClassPathInCanonicalOrder() {
        Output d = plan(workerHome).get(DECIMAL);
        String a = "maven com.acme:helper 1.0.0 sha256:" + "a".repeat(64);
        String b = "maven com.acme:helper 2.0.0 sha256:" + "a".repeat(64);
        String c = "maven com.acme:helper 1.0.0 sha256:" + "b".repeat(64);
        String other = "maven com.acme:other 1.0.0 sha256:" + "c".repeat(64);
        String file = "file sha256:" + "d".repeat(64);
        String key = OutputCache.effective(d, List.of(a, other)).key();

        assertNotEquals(d.key(), key);
        assertEquals(key, OutputCache.effective(d, List.of(a, other)).key(), "the same class path, the same key");
        assertNotEquals(key, OutputCache.effective(d, List.of(b, other)).key(), "another version");
        assertNotEquals(key, OutputCache.effective(d, List.of(c, other)).key(), "other bytes under the same coordinates");
        assertEquals(key, OutputCache.effective(d, List.of(other, a)).key(), "the order the host lists them in plays no part");
        assertEquals(List.of(a, other, file), OutputCache.effective(d, List.of(file, other, a)).classpath(),
                "packages, then Maven artifacts, then other files");
        assertNotEquals(key, OutputCache.effective(d, List.of(a, other, file)).key(), "one entry more");
        assertNotEquals(key, OutputCache.effective(d, List.of(a)).key(), "one entry fewer");
        assertNotEquals(key, OutputCache.effective(plan(tmp.resolve("other-jdk-home")).get(MONEY), List.of(a, other)).key(),
                "another package");
        Output e = OutputCache.effective(d, List.of(a, other));
        assertEquals(e, Output.decode(e.encode()), "the record names the class path, so the key can be computed again");
    }

    @Test
    void theClassPathRecordedInTheLockGivesTheKeyTheHostComputedAndSurvivesALockRewrite() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Map<String, Output> plan = plan(workerHome);
        Output d = cache.store(plan.get(DECIMAL), new CompileClasspath().maven("com.acme:helper", "2.0.0", helper2), List.of())
                .orElseThrow();
        Output m = cache.store(plan.get(MONEY), new CompileClasspath().maven("com.acme:helper", "2.0.0", helper2)
                .output(d, cache.jar(d)), List.of()).orElseThrow();
        assertTrue(OutputCache.pinned(plan.get(DECIMAL), Map.of(), br.com.febasi.ingot.lock.Lockfile.read(worker).orElseThrow())
                .isEmpty(), "nothing recorded yet");

        assertTrue(ClasspathPins.record(worker, d));
        assertTrue(ClasspathPins.record(worker, m));
        assertFalse(ClasspathPins.record(worker, m), "unchanged: not written again");
        br.com.febasi.ingot.lock.Lockfile lock = br.com.febasi.ingot.lock.Lockfile.read(worker).orElseThrow();

        assertEquals(d.key(), OutputCache.pinned(plan.get(DECIMAL), Map.of(), lock).orElseThrow().key());
        assertEquals(m.key(), OutputCache.pinned(plan.get(MONEY), Map.of(d.module(), d.key()), lock).orElseThrow().key(),
                "the same canonical lines, whoever lists them");
        assertTrue(OutputCache.pinned(plan.get(MONEY), Map.of(), lock).isEmpty(), "a package of the closure without a key");
        assertEquals(lock, br.com.febasi.ingot.lock.Lockfile.parse("ingot.lock", lock.render()));
        assertTrue(lock.render().contains("[[classpath]]"), lock.render());

        Workspace.LockResult again = new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})).lock(false, true);
        assertEquals(lock.classpaths(), again.lockfile().classpaths(), "ingot lock keeps the recorded class paths");
    }

    @Test
    void whenTwoEntriesProvideTheSameClassTheirOrderEntersTheKey() throws Exception {
        Output d = plan(workerHome).get(DECIMAL);
        Path one = jar("one", "com/acme/dup/Dup.class", "first");
        Path two = jar("two", "com/acme/dup/Dup.class", "second");
        Path other = jar("other", "com/acme/other/Other.class", "other");

        String oneFirst = OutputCache.effective(d, new CompileClasspath().maven("com.acme:one", "1", one)
                .maven("com.acme:two", "1", two).lines()).key();
        String twoFirst = OutputCache.effective(d, new CompileClasspath().maven("com.acme:two", "1", two)
                .maven("com.acme:one", "1", one).lines()).key();
        String plain = OutputCache.effective(d, new CompileClasspath().maven("com.acme:one", "1", one)
                .maven("com.acme:other", "1", other).lines()).key();
        String plainReversed = OutputCache.effective(d, new CompileClasspath().maven("com.acme:other", "1", other)
                .maven("com.acme:one", "1", one).lines()).key();

        assertNotEquals(oneFirst, twoFirst, "javac reads the first Dup: the order decides the bytecode");
        assertEquals(plain, plainReversed, "without a class in two entries, the order plays no part");
    }

    /** A jar with one entry {@code name} holding {@code content}. */
    private Path jar(String file, String name, String content) throws IOException {
        Path jar = tmp.resolve(file + ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(name));
            out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    @Test
    void hostsThatResolveDifferentJarsStoreTwoOutputsAndTheSameJarsShareOne() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Output d = plan(workerHome).get(DECIMAL);

        Output first = cache.store(d, new CompileClasspath().maven("com.acme:helper", "1.0.0", helper1), List.of()).orElseThrow();
        Output raised = cache.store(d, new CompileClasspath().maven("com.acme:helper", "2.0.0", helper2), List.of()).orElseThrow();
        Output again = cache.store(d, new CompileClasspath().maven("com.acme:helper", "1.0.0", helper1), List.of()).orElseThrow();

        assertNotEquals(first.key(), raised.key());
        assertEquals(first.key(), again.key());
        assertEquals(2, cache.usage().entries());
        assertTrue(cache.verify(first) && cache.verify(raised));
        assertFalse(cache.present(d));
    }

    @Test
    void aJarOfTheOutputCacheEntersTheClassPathByItsEntryKey() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Map<String, Output> plan = plan(workerHome);
        Output d = cache.store(plan.get(DECIMAL), new CompileClasspath().maven("com.acme:helper", "1.0.0", helper1), List.of())
                .orElseThrow();

        CompileClasspath byModule = new CompileClasspath().module(d.group() + ":" + d.name(), d.version(), cache.jar(d), cache.root());
        CompileClasspath byOutput = new CompileClasspath().output(d, cache.jar(d));

        assertEquals(List.of("package " + d.module() + " " + d.key()), byModule.lines());
        assertEquals(byOutput.lines(), byModule.lines());
        assertEquals(Map.of(d.module(), d.key()), OutputCache.packageKeys(OutputCache.effective(plan.get(MONEY), byModule.lines())));
        assertTrue(new CompileClasspath().module("com.acme:helper", "1.0.0", helper1, cache.root()).lines().getFirst()
                .startsWith("maven com.acme:helper 1.0.0 sha256:"));
    }

    @Test
    void anOutputCompiledByAHostTravelsThroughACacheDirectoryUnderItsEffectiveKey() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Map<String, Output> plan = plan(workerHome);
        Output d = cache.store(plan.get(DECIMAL), new CompileClasspath().maven("com.acme:helper", "2.0.0", helper2), List.of())
                .orElseThrow();
        Output m = cache.store(plan.get(MONEY), new CompileClasspath().output(d, cache.jar(d))
                .maven("com.acme:helper", "2.0.0", helper2), List.of()).orElseThrow();
        Path dir = tmp.resolve("cache");
        CacheTransport.Exported exported = new CacheTransport(new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})),
                w -> {}).export(dir, "t", false);
        assertEquals(2, exported.outputs());
        assertTrue(Files.isDirectory(dir.resolve("outputs").resolve(m.key())));

        Path ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        Files.copy(worker.resolve("ingot.toml"), ci.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), ci.resolve("ingot.lock"));
        Path ciHome = tmp.resolve("ci-home");
        CacheTransport.Imported imported = new CacheTransport(new Workspace(ci, new GitSource(ciHome, new GitRunner(), w -> {})),
                w -> {}).importFrom(dir, true, 0);

        assertEquals(2, imported.outputs(), "money is imported with decimal, the output it names");
        OutputCache ciCache = new OutputCache(ciHome, w -> {});
        assertTrue(ciCache.verify(d) && ciCache.verify(m));
    }

    @Test
    void aClassPathChangedInTheRecordIsNotImported() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Output d = cache.store(plan(workerHome).get(DECIMAL), new CompileClasspath().maven("com.acme:helper", "2.0.0", helper2),
                List.of()).orElseThrow();
        Path dir = tmp.resolve("cache");
        new CacheTransport(new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})), w -> {}).export(dir, "t", false);
        // A writer claims the output was compiled against helper 1.0.0, keeping the entry's name.
        Path record = dir.resolve("outputs").resolve(d.key()).resolve(OutputCache.RECORD);
        Files.writeString(record, Files.readString(record).replace("com.acme:helper 2.0.0", "com.acme:helper 1.0.0"));

        Path ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        Files.copy(worker.resolve("ingot.toml"), ci.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), ci.resolve("ingot.lock"));
        Path ciHome = tmp.resolve("ci-home");
        CacheTransport.Imported imported = new CacheTransport(new Workspace(ci, new GitSource(ciHome, new GitRunner(), w -> {})),
                w -> {}).importFrom(dir, true, 0);

        assertEquals(0, imported.outputs(), "its key, computed again from the class path it names, is not its name");
    }

    @Test
    void aRecordThatNamesAPathInsteadOfAKeyIsRefusedBeforeAnyPathIsResolved() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Map<String, Output> plan = plan(workerHome);
        Output d = cache.store(plan.get(DECIMAL), new CompileClasspath().maven("com.acme:helper", "2.0.0", helper2), List.of())
                .orElseThrow();
        Output m = cache.store(plan.get(MONEY), new CompileClasspath().output(d, cache.jar(d))
                .maven("com.acme:helper", "2.0.0", helper2), List.of()).orElseThrow();
        Path dir = tmp.resolve("cache");
        new CacheTransport(new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})), w -> {}).export(dir, "t", false);
        // A writer leaves decimal out and names an existing directory instead of a key, as the entry money
        // was compiled against; it names money's entry by the key that class path gives.
        deleteTree(dir.resolve("outputs").resolve(d.key()));
        List<String> forged = m.classpath().stream().map(l -> l.replace(d.key(), tmp.toAbsolutePath().toString())).toList();
        String name = forgedKey(plan.get(MONEY), forged);
        Path entry = dir.resolve("outputs").resolve(m.key());
        Path record = entry.resolve(OutputCache.RECORD);
        String text = Files.readString(record).replace(m.key(), name);
        for (int i = 0; i < m.classpath().size(); i++) {
            text = text.replace("classpath " + m.classpath().get(i), "classpath " + forged.get(i));
        }
        Files.writeString(record, text);
        Files.move(entry, dir.resolve("outputs").resolve(name));

        Path ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        Files.copy(worker.resolve("ingot.toml"), ci.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), ci.resolve("ingot.lock"));
        Path ciHome = tmp.resolve("ci-home");
        List<String> warnings = new java.util.ArrayList<>();
        CacheTransport.Imported imported = new CacheTransport(new Workspace(ci, new GitSource(ciHome, new GitRunner(), w -> {})),
                warnings::add).importFrom(dir, true, 0);

        assertEquals(0, imported.outputs(), "money's closure is not in the cache: " + warnings);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not the key of a compiled output") || w.contains("not a class path entry")),
                warnings.toString());
        assertFalse(Files.exists(ciHome.resolve(OutputCache.DIRECTORY).resolve(name)));
    }

    /** The key {@code planned} would have under {@code lines}, computed without checking the lines, as a writer can. */
    private static String forgedKey(Output planned, List<String> lines) {
        List<String> sorted = new java.util.ArrayList<>(lines);
        sorted.sort(CompileClasspath.ORDER);
        return OutputCache.effectiveKey(planned.key(), sorted);
    }

    private static void deleteTree(Path root) throws IOException {
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    @Test
    void pruneRemovesAnOldEntryUnderThePlannedKeyOfAPackageWithMavenArtifacts() throws Exception {
        OutputCache cache = new OutputCache(workerHome, w -> {});
        Output d = plan(workerHome).get(DECIMAL);
        // As Ingot before ING-74 stored it: the planned key, no class path in the record.
        cache.publish(d, JavaCompilation.compile(d, List.of(helper1), List.of()));
        Output kept = cache.store(d, new CompileClasspath().maven("com.acme:helper", "1.0.0", helper1), List.of()).orElseThrow();
        assertTrue(cache.present(d));

        StoreMaintenance.prune(new GitSource(workerHome, new GitRunner(), w -> {}), Instant.now().plusSeconds(3600));

        assertFalse(cache.present(d), "no build reads it any more");
        assertTrue(cache.present(kept), "its tree is still locked");
    }

    /** A jar of {@code com.acme.helper.Helper} whose {@code VERSION} constant is {@code value}. */
    private Path helper(String version, int value) throws IOException {
        Path src = tmp.resolve("helper-src-" + version + "/com/acme/helper/Helper.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.acme.helper; public final class Helper { public static final int VERSION = " + value + "; }\n");
        Path classes = tmp.resolve("helper-classes-" + version);
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString()));
        Path jar = tmp.resolve("helper-" + version + ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("com/acme/helper/Helper.class"));
            out.write(Files.readAllBytes(classes.resolve("com/acme/helper/Helper.class")));
            out.closeEntry();
        }
        return jar;
    }
}
