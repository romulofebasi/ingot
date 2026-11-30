package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-14 security review: a forged lock hash with a matching vendored backdoor, the explicit
 * opt-in, links above the vendored tree, and stray directories.
 */
class VendorSecurityTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String NESTED = "src/main/java/com/acme/Decimal.java";
    private static final String BACKDOOR = "package com.acme; public class Decimal { static { /* backdoor */ } }\n";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;
    private Path home;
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

        app = tmp.resolve("app");
        Files.createDirectories(app);
        manifest("transport = \"vendor\"\n", "version = \"1.4.0\"");
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
    }

    private void manifest(String packageLines, String requirement) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n" + packageLines + "\n[dependencies]\n"
                + "\"" + MONEY + "\" = { " + requirement + ", git = \"" + money.url() + "\" }\n");
    }

    private final List<String> warnings = new java.util.ArrayList<>();

    private Workspace workspace() {
        return new Workspace(app, new GitSource(home, git.runner(), w -> {}), Parallel.jobs(4), warnings::add);
    }

    private Path vendored(String pkg, String version) {
        return app.resolve("vendor/ingot").resolve(pkg + "@" + version);
    }

    /**
     * What a malicious pull request can do without any credential: change a vendored file,
     * and rewrite its digest, the package hash in the record and in ingot.lock, the lock digest
     * in the record and the lock's inputs digest, so that every offline check agrees. The
     * commit and the tag stay real.
     */
    private void forge(String pkg, String version, String file, String content) throws IOException {
        Path f = vendored(pkg, version).resolve(file);
        String oldDigest = ContentHash.fileDigest(Files.readAllBytes(f));
        Files.writeString(f, content);
        String newDigest = ContentHash.fileDigest(content.getBytes(StandardCharsets.UTF_8));
        Path record = app.resolve("vendor/ingot").resolve(Provenance.FILE_NAME);
        String text = Files.readString(record).replace(oldDigest + " " + file, newDigest + " " + file);
        TomlTable entry = ((List<?>) TomlParser.parse("record", text).get("package")).stream().map(TomlTable.class::cast)
                .filter(t -> t.get("path").equals(pkg)).findFirst().orElseThrow();
        ContentHash sum = new ContentHash();
        for (Object line : (List<?>) entry.get("files")) {
            String l = (String) line;
            sum.addDigest(l.substring(65), l.substring(0, 64));
        }
        String forged = sum.value();
        String hash = (String) entry.get("hash");

        Path lockFile = app.resolve("ingot.lock");
        String oldLockDigest = Lockfile.read(app).orElseThrow().digest();
        Files.writeString(lockFile, Files.readString(lockFile).replace(hash, forged));
        Lockfile lock = Lockfile.read(app).orElseThrow().withInputs(ManifestParser.read(app));
        Files.writeString(lockFile, lock.render());
        Files.writeString(record, text.replace(hash, forged).replace(oldLockDigest, lock.digest()));
    }

    @Test
    void aForgedHashWithAMatchingVendoredBackdoorPassesOfflineButFailsRefresh() throws Exception {
        workspace().vendor("ingot test");
        forge(DECIMAL, "0.9.1", NESTED, BACKDOOR);
        assertEquals(2, workspace().verifyVendored().size(), "offline, every check agrees: the documented limit");
        workspace().lock(true, false);

        for (Runnable refresh : List.<Runnable>of(() -> workspace().lock(true, false, true), () -> workspace().fetch(true),
                () -> workspace().model(true, true))) {
            IngotException e = assertThrows(IngotException.class, refresh::run);
            assertTrue(e.getMessage().startsWith("the content of " + DECIMAL + " at commit "), e.getMessage());
            assertTrue(e.getMessage().contains("does not match ingot.lock"), e.getMessage());
        }
    }

    @Test
    void refreshChecksARevisionPinnedPackageAgainstItsHost() throws Exception {
        String commit = money.git("rev-parse", "v1.4.0").strip();
        manifest("transport = \"vendor\"\n", "rev = \"" + commit + "\"");
        workspace().vendor("ingot test");
        forge(MONEY, "rev", "ingot.toml", Files.readString(vendored(MONEY, "rev").resolve("ingot.toml")) + "# backdoor\n");
        workspace().lock(true, false);

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false, true));
        assertTrue(e.getMessage().startsWith("the content of " + MONEY + " at commit " + commit), e.getMessage());
    }

    @Test
    void refreshStillChecksTheVendoredTreeAgainstTheLock() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendored(DECIMAL, "0.9.1").resolve(NESTED), BACKDOOR);

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false, true));
        assertTrue(e.getMessage().contains(DECIMAL + "@0.9.1/" + NESTED + " was modified"), e.getMessage());
    }

    @Test
    void anOptInWithoutTheVendoredTreeFailsLockedBuildsAndWarnsOtherwise() throws Exception {
        workspace().lock(false, true);
        warnings.clear();

        for (Runnable command : List.<Runnable>of(() -> workspace().lock(true, false), () -> workspace().fetch(),
                () -> workspace().model(true))) {
            IngotException e = assertThrows(IngotException.class, command::run);
            assertTrue(e.getMessage().startsWith("ingot.toml says transport = \"vendor\" but vendor/ingot does not exist"),
                    e.getMessage());
        }
        workspace().lock(false, true);
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith("ingot.toml says transport = \"vendor\" but vendor/ingot")),
                warnings.toString());
        assertEquals(2, workspace().lock(true, false, true).sources().size(), "refresh reads git and needs no vendored tree");
    }

    @Test
    void everyRefreshPathAsksTheHostEvenForARevisionInTheVendoredTree() throws Exception {
        money.file("NOTES.md", "unreleased\n");
        String unreleased = money.commit("unreleased");
        manifest("transport = \"vendor\"\n", "rev = \"" + unreleased + "\"");
        workspace().vendor("ingot test");
        // The commit disappears from the host: no branch or tag reaches it any more.
        money.git("reset", "--hard", "-q", "HEAD~1");
        delete(home);

        workspace().lock(true, false);
        for (Runnable refresh : List.<Runnable>of(() -> workspace().resolve(), () -> workspace().model(false, true),
                () -> workspace().lock(true, false, true))) {
            IngotException e = assertThrows(IngotException.class, refresh::run);
            assertTrue(e.getMessage().contains(unreleased), e.getMessage());
        }
    }

    private static void delete(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    @Test
    void vendoringNeedsTheOptInInTheManifest() throws Exception {
        manifest("", "version = \"1.4.0\"");

        IngotException e = assertThrows(IngotException.class, () -> workspace().vendor("ingot test"));

        assertTrue(e.getMessage().contains("transport = \"vendor\""), e.getMessage());
        assertFalse(Files.exists(app.resolve("vendor")));
    }

    @Test
    void aVendoredTreeWithoutTheOptInIsRefused() throws Exception {
        workspace().vendor("ingot test");
        manifest("", "version = \"1.4.0\"");

        for (Runnable command : List.<Runnable>of(() -> workspace().lock(false, true), () -> workspace().lock(true, false),
                () -> workspace().fetch(), () -> workspace().verifyVendored())) {
            IngotException e = assertThrows(IngotException.class, command::run);
            assertTrue(e.getMessage().startsWith("vendor/ingot exists but ingot.toml does not opt in"), e.getMessage());
        }
    }

    @Test
    void aSymbolicLinkAboveTheVendoredTreeIsRefusedAndNothingOutsideIsTouched() throws Exception {
        Path outside = tmp.resolve("outside");
        Files.createDirectories(outside.resolve("ingot"));
        Files.writeString(outside.resolve("ingot/precious.txt"), "keep\n");
        Files.createSymbolicLink(app.resolve("vendor"), outside);

        IngotException e = assertThrows(IngotException.class, () -> workspace().vendor("ingot test"));
        assertTrue(e.getMessage().startsWith("vendor is a symbolic link"), e.getMessage());
        IngotException locked = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(locked.getMessage().startsWith("vendor is a symbolic link"), locked.getMessage());

        assertEquals("keep\n", Files.readString(outside.resolve("ingot/precious.txt")));
        try (Stream<Path> s = Files.list(outside)) {
            assertEquals(List.of(outside.resolve("ingot")), s.toList());
        }
    }

    @Test
    void aSymbolicLinkForTheScratchDirectoryIsRefused() throws Exception {
        Path outside = tmp.resolve("outside");
        Files.createDirectories(outside);
        Files.createSymbolicLink(app.resolve(".ingot"), outside);

        IngotException e = assertThrows(IngotException.class, () -> workspace().vendor("ingot test"));

        assertTrue(e.getMessage().startsWith(".ingot is a symbolic link"), e.getMessage());
        try (Stream<Path> s = Files.list(outside)) {
            assertEquals(List.of(), s.toList());
        }
    }

    @Test
    void anEmptyDirectoryInAPackageTreeIsRefused() throws Exception {
        workspace().vendor("ingot test");
        Files.createDirectories(vendored(MONEY, "1.4.0").resolve("extra"));

        IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored());

        assertTrue(e.getMessage().contains(MONEY + "@1.4.0/extra/ is a directory that ingot.provenance does not list"),
                e.getMessage());
    }

    @Test
    void vendoringLeavesNoTemporaryDirectoryInTheRepository() throws Exception {
        workspace().vendor("ingot test");
        Files.writeString(vendored(DECIMAL, "0.9.1").resolve(NESTED), BACKDOOR);
        workspace().vendor("ingot test");

        try (Stream<Path> s = Files.list(app.resolve("vendor"))) {
            assertEquals(List.of(app.resolve("vendor/ingot")), s.toList());
        }
    }
}
