package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.bundle.Bundle;
import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-33: a cache directory carries the verified source trees and the compiled outputs of a lock
 * from one machine to another. Sources are always checked against {@code ingot.lock}; outputs are
 * imported only on request, bound to keys computed again from the lock, and checked by compiling
 * a sample again.
 */
class CacheTransportTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String DECIMAL_JAVA = "src/main/java/com/acme/decimal/Decimal.java";
    private static final int ALL = 100;

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path worker;
    private Path cache;
    private Path ci;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.compiledManifest("decimal"));
        decimal.file(DECIMAL_JAVA, """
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
        decimal.file("src/main/java/com/acme/decimal/Rounding.java", "package com.acme.decimal; public enum Rounding { HALF_EVEN }\n");
        decimal.commit("rounding");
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

        git = CountingGit.create(tmp.resolve("bin"));
        worker = project("worker", null);
        cache = tmp.resolve("cache");
        build(worker, tmp.resolve("worker-home"));
    }

    /** A project that requires money and, when {@code decimalVersion} is set, a newer decimal. */
    private Path project(String name, String decimalVersion) throws IOException {
        Path dir = tmp.resolve(name);
        Files.createDirectories(dir);
        String deps = "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n";
        if (decimalVersion != null) {
            deps += "\"" + DECIMAL + "\" = { version = \"" + decimalVersion + "\", git = \"" + decimal.url() + "\" }\n";
        }
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n" + deps);
        return dir;
    }

    private Workspace workspace(Path dir, Path home) {
        return new Workspace(dir, new GitSource(home, git.runner(), w -> {}), Parallel.jobs(4), warnings::add);
    }

    /** Locks {@code dir} and compiles every package into {@code home}, as a binary-mode build does. */
    private Map<String, Output> build(Path dir, Path home) {
        Workspace.LockResult r = workspace(dir, home).lock(false, true);
        OutputCache outputs = new OutputCache(home, warnings::add);
        Map<String, Output> plan = outputs.plan(r.resolution(), r.sources());
        plan.values().forEach(o -> outputs.ensure(o, plan));
        return plan;
    }

    private CacheTransport.Exported export(Path dir, Path home, boolean prune) {
        return new CacheTransport(workspace(dir, home), warnings::add).export(cache, "ingot test", prune);
    }

    private Path ciHome() {
        return tmp.resolve("ci-home");
    }

    private CacheTransport.Imported importInto(Path dir, boolean trustOutputs, int checks) {
        return new CacheTransport(workspace(dir, ciHome()), warnings::add).importFrom(cache, trustOutputs, checks);
    }

    /** A clean CI checkout of the worker's manifest and lock; with {@code offline}, the git hosts are gone. */
    private Path checkout(boolean offline) throws IOException {
        ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        Files.copy(worker.resolve("ingot.toml"), ci.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), ci.resolve("ingot.lock"));
        if (offline) {
            Files.move(tmp.resolve("decimal"), tmp.resolve("decimal-gone"));
            Files.move(tmp.resolve("money"), tmp.resolve("money-gone"));
        }
        git.reset();
        return ci;
    }

    private Lockfile lock(Path dir) {
        return Lockfile.read(dir).orElseThrow();
    }

    private LockEntry entry(Path dir, String path) {
        return lock(dir).find(path).orElseThrow();
    }

    /** The directory of one package's sources in the cache: named by the digest of a lock of that package alone. */
    private Path sourceEntry(String path) {
        return cache.resolve("sources").resolve(new Lockfile(List.of(entry(worker, path))).digest().substring("sha256:".length()));
    }

    private Path outputEntry(Map<String, Output> plan, String path) {
        return cache.resolve("outputs").resolve(plan.get(path).key());
    }

    private Map<String, Output> plan(Path dir, Path home) {
        Workspace.LockResult r = workspace(dir, home).lock(true, false);
        return new OutputCache(home, warnings::add).plan(r.resolution(), r.sources());
    }

    private static Path jarIn(Path entry, String name) throws IOException {
        try (Stream<Path> s = Files.walk(entry)) {
            return s.filter(p -> p.getFileName().toString().equals(name)).findFirst().orElseThrow();
        }
    }

    private static void writable(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            s.forEach(p -> p.toFile().setWritable(true));
        }
    }

    private static String sha256(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private static List<String> names(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private IngotException importFails(boolean trustOutputs, int checks) {
        return assertThrows(IngotException.class, () -> importInto(ci, trustOutputs, checks));
    }

    private void nothingCompiledImported() throws IOException {
        assertEquals(List.of(), names(ciHome().resolve(OutputCache.DIRECTORY)).stream().filter(n -> n.length() == 64).toList());
    }

    // Export

    @Test
    void exportWritesEachLockedPackageAsAVerifiedOnePackageBundleAndEachCompiledOutput() throws Exception {
        CacheTransport.Exported e = export(worker, tmp.resolve("worker-home"), false);

        assertEquals(2, e.sources());
        assertEquals(2, e.outputs());
        assertEquals("ingot.cache/1\n", Files.readString(cache.resolve(CacheTransport.MARKER)));
        for (String path : List.of(DECIMAL, MONEY)) {
            Lockfile alone = new Lockfile(List.of(entry(worker, path)));
            Bundle b = Bundle.open(sourceEntry(path), "entry");
            assertEquals(Provenance.CACHE, b.provenance().kind());
            assertEquals(1, b.verify(alone).size());
        }
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        assertEquals(new TreeSet<>(List.of(plan.get(DECIMAL).key(), plan.get(MONEY).key())), new TreeSet<>(names(cache.resolve("outputs"))));
        assertArrayEquals(Files.readAllBytes(jarIn(tmp.resolve("worker-home/build").resolve(plan.get(MONEY).key()), "money-1.4.0.jar")),
                Files.readAllBytes(jarIn(outputEntry(plan, MONEY), "money-1.4.0.jar")));
    }

    @Test
    void exportingAgainKeepsValidEntriesAndPruneDropsEntriesOfOtherLocks() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        CacheTransport.Exported again = export(worker, tmp.resolve("worker-home"), false);
        assertEquals(0, again.sources());
        assertEquals(0, again.outputs());
        assertEquals(4, again.kept());

        Path newer = project("newer", "0.9.1");
        build(newer, tmp.resolve("worker-home"));
        CacheTransport.Exported both = export(newer, tmp.resolve("worker-home"), false);
        assertEquals(1, both.sources(), "decimal 0.9.1; money's sources did not change");
        assertEquals(2, both.outputs(), "money is compiled against another decimal, so it has another key");
        assertEquals(3, names(cache.resolve("sources")).size());
        assertEquals(4, names(cache.resolve("outputs")).size());

        CacheTransport.Exported pruned = export(newer, tmp.resolve("worker-home"), true);
        assertEquals(3, pruned.removed(), "decimal 0.9.0 and the two outputs compiled against it");
        assertEquals(2, names(cache.resolve("sources")).size());
        assertEquals(2, names(cache.resolve("outputs")).size());
    }

    @Test
    void exportReplacesAnEntryThatWasChanged() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Path file = sourceEntry(DECIMAL).resolve(DECIMAL + "@0.9.0").resolve(DECIMAL_JAVA);
        writable(cache);
        Files.writeString(file, "// changed\n");

        CacheTransport.Exported e = export(worker, tmp.resolve("worker-home"), false);

        assertEquals(1, e.sources());
        assertEquals(Files.readString(decimal.directory().resolve(DECIMAL_JAVA)), Files.readString(file));
    }

    @Test
    void exportRefusesADirectoryThatIsNotACacheOrIsALink() throws Exception {
        Files.createDirectories(cache);
        Files.writeString(cache.resolve("notes.txt"), "mine\n");
        IngotException e = assertThrows(IngotException.class, () -> export(worker, tmp.resolve("worker-home"), false));
        assertTrue(e.getMessage().contains("is not a cache directory"), e.getMessage());
        assertEquals("mine\n", Files.readString(cache.resolve("notes.txt")));

        Path real = tmp.resolve("elsewhere");
        Files.createDirectories(real);
        Path link = tmp.resolve("linked");
        Files.createSymbolicLink(link, real);
        IngotException l = assertThrows(IngotException.class,
                () -> new CacheTransport(workspace(worker, tmp.resolve("worker-home")), warnings::add).export(link, "t", false));
        assertTrue(l.getMessage().contains("symbolic link"), l.getMessage());
        assertEquals(List.of(), names(real));
    }

    @Test
    void aPackageWhoseTreeHoldsASymbolicLinkIsLeftToGit() throws Exception {
        decimal.git("checkout", "-q", "v0.9.0");
        Files.createSymbolicLink(decimal.directory().resolve("LINK"), Path.of("ingot.toml"));
        decimal.commit("a link");
        decimal.tag("v0.9.2");
        Path linked = project("linked", "0.9.2");
        workspace(linked, tmp.resolve("worker-home")).lock(false, true);

        CacheTransport.Exported e = new CacheTransport(workspace(linked, tmp.resolve("worker-home")), warnings::add)
                .export(cache, "t", false);

        assertEquals(1, e.sources(), "money only");
        assertTrue(warnings.stream().anyMatch(w -> w.contains(DECIMAL) && w.contains("symbolic link")), warnings.toString());
    }

    // Import: the acceptance

    @Test
    void aCleanHomeWithTheCacheNeedsNoGitHostAndCompilesNothing() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);

        CacheTransport.Imported i = importInto(ci, true, ALL);

        assertEquals(2, i.sources());
        assertEquals(2, i.outputs());
        assertEquals(2, i.checked(), "both packages compiled again on this machine and compared");
        assertEquals(List.of(), git.networkCalls());
        Workspace.LockResult r = workspace(ci, ciHome()).lock(true, false);
        assertTrue(r.offline());
        assertEquals(2, workspace(ci, ciHome()).fetch().size());
        assertEquals(List.of(), git.calls(), "the lock fast path and fetch trust the imported trees: no git at all");
        OutputCache outputs = new OutputCache(ciHome(), warnings::add);
        Map<String, Output> here = outputs.plan(r.resolution(), r.sources());
        for (String path : List.of(DECIMAL, MONEY)) {
            assertEquals(plan.get(path).key(), here.get(path).key(), path);
            assertTrue(outputs.present(here.get(path)), path);
            assertTrue(outputs.verify(here.get(path)), path);
        }
        assertArrayEquals(Files.readAllBytes(jarIn(outputEntry(plan, MONEY), "money-1.4.0.jar")),
                Files.readAllBytes(jarIn(outputs.entry(here.get(MONEY)), "money-1.4.0.jar")));
        assertFalse(Files.exists(ci.resolve(".ingot")), "the cache goes to INGOT_HOME, never into the project");
    }

    @Test
    void importingTwiceWritesNothingNew() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        importInto(ci, true, ALL);

        CacheTransport.Imported again = importInto(ci, true, ALL);

        assertEquals(0, again.sources());
        assertEquals(2, again.present());
        assertEquals(0, again.outputs());
        assertEquals(2, again.presentOutputs());
    }

    @Test
    void withoutTheOptInOnlySourcesAreImported() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);

        CacheTransport.Imported i = importInto(ci, false, ALL);

        assertEquals(2, i.sources());
        assertEquals(0, i.outputs());
        assertTrue(i.outputsOffered());
        nothingCompiledImported();
    }

    @Test
    void aPartialHitImportsWhatTheNewLockStillUsesAndGitServesTheRest() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Path newer = project("newer", "0.9.1");
        workspace(newer, tmp.resolve("other-home")).lock(false, true);
        git.reset();

        CacheTransport.Imported i = new CacheTransport(workspace(newer, ciHome()), warnings::add).importFrom(cache, true, ALL);

        assertEquals(1, i.sources(), "money is unchanged");
        assertEquals(0, i.outputs(), "both outputs were compiled against decimal 0.9.0");
        assertEquals(List.of(), git.networkCalls(money.url()), "money comes from the cache, so its host is not asked");
        assertFalse(git.networkCalls(decimal.url()).isEmpty(), "decimal 0.9.1 is not in the cache");
        assertTrue(workspace(newer, ciHome()).lock(true, false).sources().get(DECIMAL).directory().toString().contains("@0.9.1-"));
    }

    @Test
    void aTreeFromGitIsStillNotTrustedWithoutItsMirror() throws Exception {
        Path home = tmp.resolve("worker-home");
        checkout(true);
        try (Stream<Path> s = Files.walk(home.resolve("git"))) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                // Git marks its objects read-only, which stops a plain delete on Windows; Ingot
                // clears the mark only inside a directory it owns (ING-88).
                HomeFiles.deleteOwned(home, p);
            }
        }

        assertThrows(IngotException.class, () -> workspace(worker, home).lock(true, false));
        assertFalse(git.networkCalls().isEmpty(), "a record written from git needs its mirror; only imported trees go without one");
    }

    // Import: refusals of sources

    @Test
    void aChangedSourceFileIsRefusedAndNothingOfThatPackageIsInstalled() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);
        Files.writeString(sourceEntry(DECIMAL).resolve(DECIMAL + "@0.9.0").resolve(DECIMAL_JAVA), "class Evil {}\n");

        IngotException e = importFails(false, 0);

        assertTrue(e.getMessage().contains(DECIMAL_JAVA + " was modified"), e.getMessage());
        assertFalse(Files.exists(ciHome().resolve(GitSource.SOURCES).resolve(DECIMAL + "@0.9.0-" + entry(ci, DECIMAL).commit().substring(0, 12))));
    }

    @Test
    void aChangedSourceWithItsRecordRewrittenIsRefusedByTheLockedHash() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);
        Path dir = sourceEntry(DECIMAL);
        byte[] evil = "class Evil {}\n".getBytes(StandardCharsets.UTF_8);
        String before = sha256(Files.readAllBytes(dir.resolve(DECIMAL + "@0.9.0").resolve(DECIMAL_JAVA)));
        Files.write(dir.resolve(DECIMAL + "@0.9.0").resolve(DECIMAL_JAVA), evil);
        Path record = dir.resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace(before, sha256(evil)));

        IngotException e = importFails(false, 0);

        assertTrue(e.getMessage().contains("do not add up to its hash"), e.getMessage());
    }

    @Test
    void anEntryOfAnotherPackageUnderThisPackagesNameIsRefused() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);
        Path decimalEntry = sourceEntry(DECIMAL);
        Path moneyEntry = sourceEntry(MONEY);
        try (Stream<Path> s = Files.walk(decimalEntry)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
        Files.move(moneyEntry, decimalEntry);

        IngotException e = importFails(false, 0);

        assertTrue(e.getMessage().contains("does not match " + Lockfile.FILE_NAME), e.getMessage());
    }

    @Test
    void anUnsafePathInARecordIsRefused() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);
        Path record = sourceEntry(DECIMAL).resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace(" " + DECIMAL_JAVA + "\"", " ../../../escape.java\""));

        IngotException e = importFails(false, 0);

        assertTrue(e.getMessage().contains("unsafe file path \"../../../escape.java\""), e.getMessage());
        assertFalse(Files.exists(tmp.resolve("escape.java")));
    }

    @Test
    void aBundleOfAnotherKindIsNotACacheEntry() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);
        Path record = sourceEntry(DECIMAL).resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace("kind = \"cache\"", "kind = \"export\""));

        assertTrue(importFails(false, 0).getMessage().contains("not a cache entry"));
    }

    @Test
    void theStoreWritesAnImportedTreeOnlyWhenItsBytesAddUpToTheLockedHashAndStayInside() throws Exception {
        LockEntry e = entry(worker, DECIMAL);
        git.reset();
        GitSource source = new GitSource(ciHome(), git.runner(), w -> {});
        br.com.febasi.ingot.source.PackageRef ref = new br.com.febasi.ingot.source.PackageRef(e.path(), e.source());
        byte[] manifest = Files.readAllBytes(decimal.directory().resolve("ingot.toml"));

        IngotException wrong = assertThrows(IngotException.class,
                () -> source.install(ref, e.version(), e.commit(), e.hash(), Map.of("ingot.toml", manifest)));
        assertTrue(wrong.getMessage().contains("do not match " + e.hash()), wrong.getMessage());

        Map<String, byte[]> files = new java.util.TreeMap<>();
        files.put("ingot.toml", manifest);
        files.put(DECIMAL_JAVA, Files.readAllBytes(decimal.directory().resolve(DECIMAL_JAVA)));
        br.com.febasi.ingot.hash.ContentHash h = new br.com.febasi.ingot.hash.ContentHash();
        files.put("../escape", new byte[0]);
        files.forEach(h::add);
        IngotException escape = assertThrows(IngotException.class,
                () -> source.install(ref, e.version(), e.commit(), h.value(), files));
        assertTrue(escape.getMessage().contains("unsafe path ../escape"), escape.getMessage());
        assertFalse(Files.exists(ciHome().resolve(GitSource.SOURCES).resolve("example.com/acme/escape")));
        assertEquals(List.of(), git.calls());
    }

    @Test
    void symbolicLinksAreRefusedAnywhere() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);

        Path file = sourceEntry(DECIMAL).resolve(DECIMAL + "@0.9.0").resolve(DECIMAL_JAVA);
        Path saved = tmp.resolve("saved.java");
        Files.move(file, saved);
        Files.createSymbolicLink(file, saved);
        assertTrue(importFails(false, 0).getMessage().contains("symbolic link"));
        Files.delete(file);
        Files.move(saved, file);

        Path moneyEntry = sourceEntry(MONEY);
        Path aside = tmp.resolve("money-entry");
        Files.move(moneyEntry, aside);
        Files.createSymbolicLink(moneyEntry, aside);
        assertTrue(importFails(false, 0).getMessage().contains("symbolic link"));
        Files.delete(moneyEntry);
        Files.move(aside, moneyEntry);

        Path moved = tmp.resolve("cache-real");
        Files.move(cache, moved);
        Files.createSymbolicLink(cache, moved);
        assertTrue(importFails(false, 0).getMessage().contains("symbolic link"));
    }

    @Test
    void aDirectoryThatIsNotACacheIsRefused() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);

        Path sources = cache.resolve("sources");
        Path aside = tmp.resolve("sources-real");
        Files.move(sources, aside);
        Files.createSymbolicLink(sources, aside);
        assertTrue(importFails(false, 0).getMessage().contains("symbolic link"));
        Files.delete(sources);
        Files.move(aside, sources);

        Files.writeString(cache.resolve(CacheTransport.MARKER), "ingot.cache/9\n");
        assertTrue(importFails(false, 0).getMessage().contains("ingot.cache/1"));
        Files.delete(cache.resolve(CacheTransport.MARKER));
        assertTrue(importFails(false, 0).getMessage().contains("is not a cache directory"));
    }

    // Import: refusals of compiled outputs

    @Test
    void aChangedJarIsRefusedEvenWithoutTheCheck() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        writable(cache);
        Files.write(jarIn(outputEntry(plan, MONEY), "money-1.4.0.jar"), new byte[] {'P', 'K', 3, 4});

        IngotException e = importFails(true, 0);

        assertTrue(e.getMessage().contains("money-1.4.0.jar"), e.getMessage());
        assertTrue(e.getMessage().contains("SHA-256"), e.getMessage());
        nothingCompiledImported();
    }

    /** A writer that controls the cache replaces the jar and its digest together: only compiling again can tell. */
    private void poison(Map<String, Output> plan) throws Exception {
        writable(cache);
        Path entry = outputEntry(plan, MONEY);
        Path jar = jarIn(entry, "money-1.4.0.jar");
        byte[] evil = Files.readAllBytes(jarIn(outputEntry(plan, DECIMAL), "decimal-0.9.0.jar"));
        String before = sha256(Files.readAllBytes(jar));
        Files.write(jar, evil);
        Path record = entry.resolve("ingot-output");
        Files.writeString(record, Files.readString(record).replace(before, sha256(evil)));
    }

    @Test
    void aConsistentlyPoisonedJarIsCaughtByCompilingItAgain() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        poison(plan);

        IngotException e = importFails(true, ALL);

        assertTrue(e.getMessage().contains("differs from compiling its sources on this machine"), e.getMessage());
        assertTrue(e.getMessage().contains(MONEY), e.getMessage());
        nothingCompiledImported();
    }

    @Test
    void withTheCheckOffAPoisonedJarIsTrustedSoOnlyATrustedWriterMayFillTheCache() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        poison(plan);

        CacheTransport.Imported i = importInto(ci, true, 0);

        assertEquals(2, i.outputs(), "the trust in outputs is the trust in whoever wrote the cache (docs/cache.md)");
        assertEquals(0, i.checked());
    }

    @Test
    void aPoisonedOutputWhoseDependencyTheWriterLeftOutIsNotImported() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        poison(plan);
        Path decimalOutput = outputEntry(plan, DECIMAL);
        try (Stream<Path> s = Files.walk(decimalOutput)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }

        CacheTransport.Imported i = importInto(ci, true, ALL);

        assertEquals(0, i.outputs(), "money's dependency is neither imported nor in the home, so money is compiled here");
        nothingCompiledImported();
        assertTrue(warnings.stream().anyMatch(w -> w.contains(MONEY) && w.contains(DECIMAL) && w.contains("compiled here")),
                warnings.toString());
    }

    @Test
    void anOutputImportedFromACacheIsWrittenToAnotherCacheOnlyWhenAsked() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        importInto(ci, true, 0);
        Path other = tmp.resolve("other-cache");

        CacheTransport.Exported e = new CacheTransport(workspace(ci, ciHome()), warnings::add).export(other, "t", false, false);
        assertEquals(2, e.sources(), "sources are verified against the lock on every import, so they travel on");
        assertEquals(0, e.outputs());
        assertEquals(2, e.importedLeftOut());
        assertEquals(List.of(), names(other.resolve("outputs")));

        CacheTransport.Exported asked = new CacheTransport(workspace(ci, ciHome()), warnings::add).export(other, "t", false, true);
        assertEquals(2, asked.outputs());
    }

    @Test
    void reExportingIntoTheCacheAnOutputCameFromKeepsIt() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        importInto(ci, true, 0);

        CacheTransport.Exported e = new CacheTransport(workspace(ci, ciHome()), warnings::add).export(cache, "t", true, false);

        assertEquals(0, e.outputs());
        assertEquals(0, e.removed(), "an entry already in this cache is not written anew, so it is kept");
        assertEquals(2, names(cache.resolve("outputs")).size());
    }

    @Test
    void malformedEntriesOfOtherLocksAreSkippedWithAWarning() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        checkout(true);
        writable(cache);
        Files.writeString(cache.resolve("README"), "team cache\n");
        Files.createDirectories(cache.resolve("sources").resolve("not-a-digest"));
        Path junk = cache.resolve("outputs").resolve("f".repeat(64));
        Files.createDirectories(junk);
        Files.writeString(junk.resolve("ingot-output"), "garbage\n");

        CacheTransport.Imported i = importInto(ci, true, ALL);

        assertEquals(2, i.sources());
        assertEquals(2, i.outputs());
        for (String name : List.of("README", "not-a-digest", "f".repeat(64))) {
            assertTrue(warnings.stream().anyMatch(w -> w.contains(name)), name + " " + warnings);
        }
    }

    @Test
    void anOutputStoredUnderAnotherKeyIsRefused() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        writable(cache);
        Path entry = outputEntry(plan, MONEY);
        String other = "0".repeat(64);
        Files.move(entry, entry.resolveSibling(other));

        IngotException e = importFails(true, 0);

        assertTrue(e.getMessage().contains(other), e.getMessage());
        nothingCompiledImported();
    }

    @Test
    void anOutputCompiledForAnotherLockIsNotImported() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Path newer = project("newer", "0.9.1");
        workspace(newer, ciHome()).lock(false, true);

        CacheTransport.Imported i = new CacheTransport(workspace(newer, ciHome()), warnings::add).importFrom(cache, true, ALL);

        assertEquals(0, i.outputs());
        nothingCompiledImported();
    }

    @Test
    void aRecordThatNamesOtherInputsThanItsKeyIsNotUsedForThisLock() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        writable(cache);
        Path record = outputEntry(plan, MONEY).resolve("ingot-output");
        Files.writeString(record, Files.readString(record).replace("\ncompiler ", "\ncompiler Forged "));

        CacheTransport.Imported i = importInto(ci, true, 0);

        assertEquals(1, i.outputs(), "money's key computed with the forged compiler is another key, so it is not imported");
        OutputCache outputs = new OutputCache(ciHome(), warnings::add);
        Workspace.LockResult r = workspace(ci, ciHome()).lock(true, false);
        assertFalse(outputs.present(outputs.plan(r.resolution(), r.sources()).get(MONEY)));
    }

    @Test
    void anUnexpectedFileOrALinkInAnOutputIsRefused() throws Exception {
        export(worker, tmp.resolve("worker-home"), false);
        Map<String, Output> plan = plan(worker, tmp.resolve("worker-home"));
        checkout(true);
        writable(cache);
        Path entry = outputEntry(plan, MONEY);

        Files.writeString(entry.resolve("repo/extra.class"), "x");
        assertTrue(importFails(true, 0).getMessage().contains("extra.class"));
        Files.delete(entry.resolve("repo/extra.class"));

        Path jar = jarIn(entry, "money-1.4.0-sources.jar");
        Path saved = tmp.resolve("saved.jar");
        Files.move(jar, saved);
        Files.createSymbolicLink(jar, saved);
        assertTrue(importFails(true, 0).getMessage().contains("symbolic link"));
        nothingCompiledImported();
    }

    @Test
    void aVendoredProjectTakesItsSourcesFromItsOwnTransport() throws Exception {
        Path vendored = tmp.resolve("vendored");
        Files.createDirectories(vendored);
        Files.writeString(vendored.resolve("ingot.toml"), Files.readString(worker.resolve("ingot.toml"))
                .replace("name = \"billing\"", "name = \"billing\"\ntransport = \"vendor\""));
        workspace(vendored, tmp.resolve("worker-home")).vendor("t");

        CacheTransport.Exported e = new CacheTransport(workspace(vendored, tmp.resolve("worker-home")), warnings::add)
                .export(cache, "t", false);

        assertEquals(0, e.sources());
        assertEquals(2, e.outputs(), "outputs are the same packages, keyed by commit and content hash");
        CacheTransport.Imported i = new CacheTransport(workspace(vendored, ciHome()), warnings::add).importFrom(cache, true, ALL);
        assertEquals(0, i.sources());
        assertEquals(2, i.outputs());
        assertNotEquals(0, i.checked());
        assertEquals(Set.of(), Set.copyOf(names(ciHome().resolve(GitSource.SOURCES))));
    }
}
