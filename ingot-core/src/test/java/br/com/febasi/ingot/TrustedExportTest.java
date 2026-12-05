package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-15: a trusted worker exports the locked sources ({@code ingot fetch --export}) and a
 * credentialless pull-request checkout imports them ({@code ingot fetch --import}) after
 * checking every package against its own {@code ingot.lock}.
 */
class TrustedExportTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String NESTED = "src/main/java/com/acme/Decimal.java";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path worker;
    private Path checkout;
    private Path bundle;
    private CountingGit git;

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file(NESTED, "package com.acme; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.1");

        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        money.commit("money");
        money.tag("v1.4.0");

        worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        manifest(worker, "1.4.0");
        bundle = tmp.resolve("bundle");
        git = CountingGit.create(tmp.resolve("bin"));
        workspace(worker, tmp.resolve("worker-home")).lock(false, true);
    }

    private void manifest(Path dir, String moneyVersion) throws IOException {
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"billing\"\ntransport = \"import\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"" + moneyVersion + "\", git = \"" + money.url() + "\" }\n");
    }

    private Workspace workspace(Path dir, Path home) {
        return new Workspace(dir, new GitSource(home, git.runner(), w -> {}), Parallel.jobs(4));
    }

    private Workspace pr() {
        return workspace(checkout, tmp.resolve("pr-home"));
    }

    /** The pull-request checkout: the same manifest and lock, an empty cache, and no reachable host. */
    private void checkout() throws IOException {
        checkout = tmp.resolve("checkout");
        Files.createDirectories(checkout);
        Files.copy(worker.resolve("ingot.toml"), checkout.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), checkout.resolve("ingot.lock"));
        delete(tmp.resolve("decimal"));
        delete(tmp.resolve("money"));
        git.reset();
    }

    private Path imported() {
        return checkout.resolve(".ingot/import");
    }

    private static void delete(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    private IngotException importFails() {
        IngotException e = assertThrows(IngotException.class, () -> pr().importBundle(bundle));
        assertFalse(Files.exists(imported()), "nothing is imported from a refused bundle");
        assertEquals(List.of(), git.calls());
        return e;
    }

    @Test
    void exportWritesABundleOfTheLockedSourcesWithItsProvenance() throws Exception {
        assertEquals(2, workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test"));

        Provenance p = Provenance.parse("test", Files.readString(bundle.resolve(Provenance.FILE_NAME)));
        Lockfile lock = Lockfile.read(worker).orElseThrow();
        assertEquals(Provenance.EXPORT, p.kind());
        assertEquals("ingot test", p.tool());
        assertEquals(lock.digest(), p.lock());
        for (Provenance.Entry e : p.packages()) {
            assertTrue(e.copies(lock.find(e.path()).orElseThrow()), e.path());
            assertEquals(e.hash(), ContentHash.ofDirectory(bundle.resolve(e.directory())));
        }
        assertArrayEquals(Files.readAllBytes(decimal.directory().resolve(NESTED)),
                Files.readAllBytes(bundle.resolve(DECIMAL + "@0.9.1").resolve(NESTED)));
    }

    @Test
    void exportNeedsALockAndAnEmptyDirectory() throws Exception {
        Files.createDirectories(bundle);
        Files.writeString(bundle.resolve("keep.txt"), "mine\n");
        IngotException e = assertThrows(IngotException.class,
                () -> workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test"));
        // The real path: on Windows the temporary directory may be named in its short form (RUNNER~1).
        assertTrue(e.getMessage().contains(bundle.toRealPath() + " is not empty"), e.getMessage());
        assertEquals("mine\n", Files.readString(bundle.resolve("keep.txt")));

        Files.delete(worker.resolve("ingot.lock"));
        IngotException noLock = assertThrows(IngotException.class,
                () -> workspace(worker, tmp.resolve("worker-home")).export(tmp.resolve("other"), "ingot test"));
        assertTrue(noLock.getMessage().startsWith("there is no ingot.lock"), noLock.getMessage());
    }

    @Test
    void aCheckoutWithoutCredentialsImportsTheBundleAndBuildsLockedWithoutGit() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();

        assertEquals(2, pr().importBundle(bundle));
        assertEquals(List.of(), git.calls(), "import runs no git process");

        Workspace.LockResult r = pr().lock(true, false);
        assertEquals(imported().resolve(MONEY + "@1.4.0"), r.sources().get(MONEY).directory());
        assertEquals(imported().resolve(DECIMAL + "@0.9.1"), r.sources().get(DECIMAL).directory());
        assertEquals(2, pr().fetch().size());
        assertEquals("ingot.model/1", pr().model(true).get("schema"));
        assertEquals(List.of(), git.calls(), "the locked build contacts no host");
    }

    @Test
    void importRejectsABundleWhoseHashDiffersFromTheLock() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        Path lock = checkout.resolve("ingot.lock");
        String locked = Lockfile.read(checkout).orElseThrow().find(DECIMAL).orElseThrow().hash();
        String other = ContentHash.PREFIX + "0".repeat(64);
        Files.writeString(lock, Files.readString(lock).replace(locked, other));

        IngotException e = importFails();

        assertTrue(e.getMessage().contains("does not match ingot.lock: the bundle has " + DECIMAL + " 0.9.1"), e.getMessage());
        assertTrue(e.getMessage().contains("(" + locked + ") and ingot.lock has 0.9.1"), e.getMessage());
        assertTrue(e.getMessage().contains("(" + other + ")"), e.getMessage());
    }

    @Test
    void importRejectsABundleExportedForAnotherLock() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        money.file("NOTES.md", "1.5\n");
        money.commit("1.5");
        money.tag("v1.5.0");
        checkout = tmp.resolve("checkout");
        Files.createDirectories(checkout);
        manifest(checkout, "1.5.0");
        pr().lock(false, true);
        git.reset();

        IngotException e = importFails();

        assertTrue(e.getMessage().contains("the bundle has " + MONEY + " 1.4.0"), e.getMessage());
        assertTrue(e.getMessage().contains("ingot.lock has 1.5.0"), e.getMessage());
    }

    @Test
    void importRejectsAModifiedFileNamingIt() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        Files.writeString(bundle.resolve(DECIMAL + "@0.9.1").resolve(NESTED), "class Evil {}\n");

        IngotException e = importFails();

        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " was modified"), e.getMessage());
    }

    @Test
    void importRejectsAnExtraFile() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        Files.writeString(bundle.resolve(MONEY + "@1.4.0").resolve("Evil.java"), "class Evil {}\n");

        IngotException e = importFails();

        assertTrue(e.getMessage().contains(MONEY + "@1.4.0/Evil.java is a file that ingot.provenance does not list"),
                e.getMessage());
    }

    @Test
    void importRejectsASymbolicLinkOutOfTheBundle() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        Path secret = tmp.resolve("secret");
        Files.writeString(secret, "secret\n");
        Path file = bundle.resolve(DECIMAL + "@0.9.1").resolve(NESTED);
        Files.delete(file);
        Files.createSymbolicLink(file, secret);

        IngotException e = importFails();

        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " is a symbolic link"), e.getMessage());
    }

    @Test
    void importRejectsARecordWithAPathOutsideTheTree() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        Path record = bundle.resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace(" " + NESTED + "\"", " ../../../escape/Decimal.java\""));

        IngotException e = importFails();

        assertTrue(e.getMessage().contains("unsafe file path \"../../../escape/Decimal.java\""), e.getMessage());
    }

    @Test
    void anImportIsReplacedByTheNextOneAndAStaleOneFailsLockedBuilds() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        pr().importBundle(bundle);
        assertEquals(2, pr().importBundle(bundle));

        Path lock = checkout.resolve("ingot.lock");
        String locked = Lockfile.read(checkout).orElseThrow().find(DECIMAL).orElseThrow().hash();
        Files.writeString(lock, Files.readString(lock).replace(locked, ContentHash.PREFIX + "1".repeat(64)));

        IngotException e = assertThrows(IngotException.class, () -> pr().lock(true, false));
        assertTrue(e.getMessage().startsWith(".ingot/import does not match ingot.lock"), e.getMessage());
        assertTrue(e.getMessage().contains("ingot fetch --import"), e.getMessage());
    }

    @Test
    void anImportedFileEditedAfterTheImportFailsTheBuild() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        checkout();
        pr().importBundle(bundle);
        Files.writeString(imported().resolve(DECIMAL + "@0.9.1").resolve(NESTED), "class Evil {}\n");

        IngotException e = assertThrows(IngotException.class, () -> pr().lock(true, false));

        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " was modified"), e.getMessage());
    }

    @Test
    void aProjectThatVendorsCannotAlsoImport() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        Path toml = worker.resolve("ingot.toml");
        Files.writeString(toml, Files.readString(toml).replace("transport = \"import\"", "transport = \"vendor\""));
        workspace(worker, tmp.resolve("worker-home")).vendor("ingot test");

        IngotException e = assertThrows(IngotException.class,
                () -> workspace(worker, tmp.resolve("worker-home")).importBundle(bundle));
        assertTrue(e.getMessage().contains("vendor/ingot"), e.getMessage());

        Files.createDirectories(worker.resolve(".ingot/import"));
        IngotException both = assertThrows(IngotException.class, () -> workspace(worker, tmp.resolve("worker-home")).lock(true, false));
        assertTrue(both.getMessage().contains("both vendor/ingot and .ingot/import"), both.getMessage());
    }

    @Test
    void theImportCopiesTheBytesTheLockPins() throws Exception {
        workspace(worker, tmp.resolve("worker-home")).export(bundle, "ingot test");
        byte[] expected = Files.readAllBytes(bundle.resolve(DECIMAL + "@0.9.1").resolve(NESTED));
        checkout();

        pr().importBundle(bundle);

        assertArrayEquals(expected, Files.readAllBytes(imported().resolve(DECIMAL + "@0.9.1").resolve(NESTED)));
        assertArrayEquals(Files.readAllBytes(bundle.resolve(Provenance.FILE_NAME)),
                Files.readAllBytes(imported().resolve(Provenance.FILE_NAME)));
        assertEquals("package com.acme; public class Decimal {}\n",
                new String(expected, StandardCharsets.UTF_8));
    }
}
