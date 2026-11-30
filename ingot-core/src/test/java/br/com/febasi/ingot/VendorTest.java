package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-14: {@code ingot vendor}, its provenance record, and builds from the vendored tree. */
class VendorTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String NESTED = "src/main/java/com/acme/Decimal.java";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;
    private Path home;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();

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
        money.file("src/main/java/com/acme/Money.java", "package com.acme; public record Money(long cents) {}\n");
        money.commit("money");
        money.tag("v1.4.0");

        app = tmp.resolve("app");
        Files.createDirectories(app);
        manifest("1.4.0");
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
    }

    private void manifest(String moneyVersion) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\ntransport = \"vendor\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"" + moneyVersion + "\", git = \"" + money.url() + "\" }\n");
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(home, git.runner(), w -> {}), Parallel.jobs(4), warnings::add);
    }

    private Path vendored() {
        return app.resolve("vendor/ingot");
    }

    private Path vendoredFile(String pkg, String version, String file) {
        return vendored().resolve(pkg + "@" + version).resolve(file);
    }

    private Provenance provenance() throws IOException {
        return Provenance.parse("test", Files.readString(vendored().resolve(Provenance.FILE_NAME)));
    }

    /** Removes the hosts and the cache: from here on, only the project directory exists. */
    private void offline() throws IOException {
        delete(tmp.resolve("decimal"));
        delete(tmp.resolve("money"));
        delete(home);
        git.reset();
    }

    private static void delete(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    @Test
    void vendorCopiesEveryLockedPackageWithItsProvenance() throws Exception {
        Workspace.VendorResult r = workspace().vendor("ingot test");

        assertTrue(r.changed());
        assertEquals(2, r.packages());
        Lockfile lock = Lockfile.read(app).orElseThrow();
        Provenance p = provenance();
        assertEquals(Provenance.VENDOR, p.kind());
        assertEquals("ingot test", p.tool());
        assertEquals(lock.digest(), p.lock());
        assertTrue(Instant.parse(p.created()).isAfter(Instant.now().minusSeconds(600)));
        assertEquals(lock.entries().size(), p.packages().size());
        for (LockEntry e : lock.entries()) {
            Provenance.Entry v = p.packages().stream().filter(x -> x.path().equals(e.path())).findFirst().orElseThrow();
            assertTrue(v.copies(e), e.path());
            assertEquals(e.tag(), v.tag());
            assertEquals(e.source(), v.source());
            Path tree = vendored().resolve(v.directory());
            assertEquals(e.hash(), ContentHash.ofDirectory(tree), "the vendored tree hashes to the locked hash");
            for (Provenance.FileDigest f : v.files()) {
                assertEquals(ContentHash.fileDigest(Files.readAllBytes(tree.resolve(f.path()))), f.sha256(), f.path());
            }
        }
        assertArrayEquals(Files.readAllBytes(decimal.directory().resolve(NESTED)),
                Files.readAllBytes(vendoredFile(DECIMAL, "0.9.1", NESTED)));
    }

    @Test
    void vendoringAgainWithoutAChangeLeavesTheTreeAsItIs() throws Exception {
        workspace().vendor("ingot test");
        byte[] before = Files.readAllBytes(vendored().resolve(Provenance.FILE_NAME));

        Workspace.VendorResult again = workspace().vendor("ingot other");

        assertFalse(again.changed());
        assertArrayEquals(before, Files.readAllBytes(vendored().resolve(Provenance.FILE_NAME)));
    }

    @Test
    void verifyChecksTheVendoredTreeWithoutGit() throws Exception {
        workspace().vendor("ingot test");
        offline();

        Map<String, Materialized> trees = workspace().verifyVendored();

        assertEquals(List.of(DECIMAL, MONEY), List.copyOf(trees.keySet()));
        assertEquals(List.of(), git.calls());
    }

    @Test
    void editingAVendoredFileFailsVerificationNamingTheFile() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendoredFile(DECIMAL, "0.9.1", NESTED), "package com.acme; public class Decimal { /* backdoor */ }\n");

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " was modified"), e.getMessage());
    }

    @Test
    void anExtraFileFailsVerificationNamingIt() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendoredFile(MONEY, "1.4.0", "src/main/java/com/acme/Evil.java"), "class Evil {}\n");

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(MONEY + "@1.4.0/src/main/java/com/acme/Evil.java is a file that ingot.provenance does not list"),
                e.getMessage());
    }

    @Test
    void anExtraFileOutsideThePackageTreesFailsVerification() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendored().resolve("example.com/acme/README.md"), "hello\n");

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains("example.com/acme/README.md is a file that ingot.provenance does not list"), e.getMessage());
    }

    @Test
    void aMissingFileFailsVerificationNamingIt() throws Exception {
        workspace().vendor("ingot test");
        Files.delete(vendoredFile(DECIMAL, "0.9.1", NESTED));

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " is missing"), e.getMessage());
    }

    @Test
    void aSymbolicLinkEscapingTheTreeIsRefused() throws Exception {
        workspace().vendor("ingot test");
        Path secret = tmp.resolve("secret.txt");
        Files.writeString(secret, "secret\n");
        Files.createSymbolicLink(vendoredFile(MONEY, "1.4.0", "secret.txt"), secret);

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(MONEY + "@1.4.0/secret.txt is a symbolic link"), e.getMessage());
    }

    @Test
    void aPackageDirectoryReplacedByASymbolicLinkIsRefused() throws Exception {
        workspace().vendor("ingot test");
        Path elsewhere = tmp.resolve("elsewhere");
        Files.move(vendored().resolve(DECIMAL + "@0.9.1"), elsewhere);
        Files.createSymbolicLink(vendored().resolve(DECIMAL + "@0.9.1"), elsewhere);

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1 is a symbolic link"), e.getMessage());
    }

    @Test
    void aVendorDirectoryThatIsASymbolicLinkIsRefused() throws Exception {
        workspace().vendor("ingot test");
        Path elsewhere = tmp.resolve("elsewhere");
        Files.move(vendored(), elsewhere);
        Files.createSymbolicLink(vendored(), elsewhere);

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains("vendor/ingot is a symbolic link"), e.getMessage());
    }

    @Test
    void aProvenanceThatPointsOutsideThePackageTreeIsRefused() throws Exception {
        workspace().vendor("ingot test");
        Path record = vendored().resolve(Provenance.FILE_NAME);
        String text = Files.readString(record);
        String digest = ContentHash.fileDigest("x".getBytes(StandardCharsets.UTF_8));
        Files.writeString(record, text.replaceFirst("files = \\[\n", "files = [\n  \"" + digest + " ../../../../outside.txt\",\n"));

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains("unsafe file path \"../../../../outside.txt\""), e.getMessage());
    }

    @Test
    void aRecordWhoseFilesDoNotAddUpToTheLockedHashIsRefused() throws Exception {
        workspace().vendor("ingot test");
        Path file = vendoredFile(DECIMAL, "0.9.1", NESTED);
        String oldDigest = ContentHash.fileDigest(Files.readAllBytes(file));
        byte[] evil = "package com.acme; public class Decimal { /* backdoor */ }\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, evil);
        Path record = vendored().resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace(oldDigest, ContentHash.fileDigest(evil)));

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains("the files listed for " + DECIMAL + " do not add up to its hash"), e.getMessage());
    }

    @Test
    void aConsistentTreeForAnotherCommitDoesNotMatchTheLock() throws Exception {
        workspace().vendor("ingot test");
        String locked = Lockfile.read(app).orElseThrow().find(MONEY).orElseThrow().commit();
        Path record = vendored().resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace(locked, "0".repeat(40)));

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());
        assertTrue(e.getMessage().startsWith("vendor/ingot does not match ingot.lock: the bundle has " + MONEY), e.getMessage());

        IngotException locked2 = assertThrows(IngotException.class, () -> workspace().lock(true, false));
        assertTrue(locked2.getMessage().startsWith("vendor/ingot does not match ingot.lock"), locked2.getMessage());
    }

    @Test
    void lockedBuildsFromTheVendoredTreeWithoutAHostOrACache() throws Exception {
        workspace().vendor("ingot test");
        offline();

        Workspace.LockResult r = workspace().lock(true, false);

        assertEquals(List.of(), git.calls(), "no git process at all");
        assertEquals(vendored().resolve(DECIMAL + "@0.9.1"), r.sources().get(DECIMAL).directory());
        assertEquals(vendored().resolve(MONEY + "@1.4.0"), r.sources().get(MONEY).directory());
        assertEquals(List.of(DECIMAL, MONEY), r.resolution().packages().stream().map(p -> p.path()).toList());
        assertEquals(2, workspace().fetch().size());
        assertEquals("ingot.model/1", workspace().model(true).get("schema"));
        assertEquals("ingot.model/1", workspace().model(false).get("schema"));
        assertEquals(List.of(), git.calls());
    }

    @Test
    void aManifestChangeThatKeepsTheLockedVersionsReadsNoHostAndBuildsFromTheVendoredTree() throws Exception {
        workspace().vendor("ingot test");
        // The root now also requires decimal directly, at the version the lock already has (ING-40).
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml"))
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");
        git.reset();

        Workspace.LockResult r = workspace().lock(false, false);

        assertEquals(List.of(), git.networkCalls(), "calls: " + git.calls());
        assertEquals(vendored().resolve(DECIMAL + "@0.9.1"), r.sources().get(DECIMAL).directory());
        assertEquals(vendored().resolve(MONEY + "@1.4.0"), r.sources().get(MONEY).directory());
        assertEquals(Lockfile.read(app).orElseThrow().entries(), r.lockfile().entries());
    }

    @Test
    void lockedFailsOnAnEditedVendoredFileNamingIt() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendoredFile(DECIMAL, "0.9.1", NESTED), "package com.acme; class Evil {}\n");

        for (Runnable command : List.<Runnable>of(() -> workspace().lock(true, false), () -> workspace().lock(false, true),
                () -> workspace().fetch(), () -> workspace().model(true))) {
            IngotException e = assertThrows(IngotException.class, command::run);
            assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " was modified"), e.getMessage());
        }
    }

    @Test
    void aStaleVendoredTreeFailsLockedAndIsIgnoredWithAWarningByLock() throws Exception {
        workspace().vendor("ingot test");
        money.file("NOTES.md", "1.5\n");
        money.commit("1.5");
        money.tag("v1.5.0");
        manifest("1.5.0");
        Workspace.LockResult r = workspace().lock(false, true);
        assertTrue(r.changed());
        warnings.clear();

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false));
        assertTrue(e.getMessage().startsWith("vendor/ingot does not match ingot.lock: the bundle has " + MONEY + " 1.4.0"),
                e.getMessage());
        assertThrows(IngotException.class, () -> workspace().fetch());

        Workspace.LockResult unlocked = workspace().lock(false, true);
        assertTrue(unlocked.sources().get(MONEY).directory().startsWith(home), "served by git, not by the stale tree");
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith("vendor/ingot does not match ingot.lock")), warnings.toString());

        assertTrue(workspace().vendor("ingot test").changed());
        assertEquals(2, workspace().verifyVendored().size());
        assertTrue(Files.isDirectory(vendored().resolve(MONEY + "@1.5.0")));
        assertFalse(Files.exists(vendored().resolve(MONEY + "@1.4.0")));
    }

    @Test
    void vendorRepairsAnEditedTreeFromTheVerifiedSources() throws Exception {
        workspace().vendor("ingot test");
        Path file = vendoredFile(DECIMAL, "0.9.1", NESTED);
        byte[] original = Files.readAllBytes(file);
        Files.writeString(file, "package com.acme; class Evil {}\n");

        assertTrue(workspace().vendor("ingot test").changed());

        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(2, workspace().verifyVendored().size());
    }

    @Test
    void aPackageWithASymbolicLinkCannotBeVendored() throws Exception {
        decimal.git("rm", "-q", "--cached", NESTED);
        Files.delete(decimal.directory().resolve(NESTED));
        // A link that stays inside the tree: git trees may keep it, bundles never do.
        Files.createSymbolicLink(decimal.directory().resolve("link"), Path.of("ingot.toml"));
        decimal.commit("link");
        decimal.tag("v0.9.2");
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.2\", git = \"" + decimal.url() + "\" }"));
        money.commit("money 1.4.1");
        money.tag("v1.4.1");
        manifest("1.4.1");

        IngotException e = assertThrows(IngotException.class, () -> workspace().vendor("ingot test"));

        assertTrue(e.getMessage().contains(DECIMAL + " contains the symbolic link link"), e.getMessage());
        assertFalse(Files.exists(vendored()));
    }

    @Test
    void verifyWithoutAVendoredTreeSaysSo() {
        workspace().lock(false, true);

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().startsWith("there is no vendor/ingot in " + app), e.getMessage());
    }

    @Test
    void anEditedAttributesFileFailsVerification() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendored().resolve(".gitattributes"), "* text eol=crlf\n");

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(".gitattributes is changed"), e.getMessage());
    }
}
