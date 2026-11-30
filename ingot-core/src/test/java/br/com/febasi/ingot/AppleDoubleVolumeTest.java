package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-38: on FAT and exFAT, macOS keeps the extended attributes of every file in an AppleDouble
 * file {@code ._<name>} next to it. Verification cannot tell those from files someone added,
 * so Ingot refuses such volumes for {@code INGOT_HOME} and for bundles instead of ignoring the
 * files (docs/store.md, docs/bundle.md). The file system type comes from a probe the test
 * replaces; the AppleDouble files are real files in a temporary directory.
 */
class AppleDoubleVolumeTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String NESTED = "src/main/java/com/acme/Decimal.java";
    private static final String MAC = "Mac OS X";

    @TempDir
    Path temp;

    /** The real path: export resolves its target's parent, and macOS temporary directories are behind /var. */
    private Path tmp;

    private Path app;
    private Path home;
    private CountingGit git;

    @BeforeEach
    void graph() throws Exception {
        tmp = temp.toRealPath();
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file(NESTED, "package com.acme; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.1");

        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        money.commit("money");
        money.tag("v1.4.0");

        app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\ntransport = \"vendor\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
    }

    @AfterEach
    void systemProbe() {
        Volumes.probe = Volumes.SYSTEM;
    }

    /**
     * Pretends to run on {@code os}, with {@code dir} (and everything under it) on a {@code type}
     * volume. Like {@link java.nio.file.FileStore}, it knows no type for a path that does not exist.
     */
    private static void volume(String os, Path dir, String type) {
        Function<Path, String> types = p -> {
            if (!Files.exists(p)) {
                throw new IllegalArgumentException("no file store for " + p);
            }
            return p.toAbsolutePath().normalize().startsWith(dir) ? type : "apfs";
        };
        Volumes.probe = new Volumes.Probe(os, types);
    }

    /** The project reads its packages from git, not from a vendored tree. */
    private void gitTransport() throws IOException {
        Path manifest = app.resolve("ingot.toml");
        Files.writeString(manifest, Files.readString(manifest).replace("transport = \"vendor\"\n", ""));
    }

    private Workspace workspace() {
        return new Workspace(app, source(), Parallel.jobs(2), w -> {});
    }

    private GitSource source() {
        return new GitSource(home, git.runner(), w -> {});
    }

    /** What macOS writes for a file whose only extended attribute is small: a 4 KiB AppleDouble file. */
    private static void appleDouble(Path file) throws IOException {
        byte[] content = new byte[4096];
        byte[] header = {0x00, 0x05, 0x16, 0x07, 0x00, 0x02, 0x00, 0x00};
        System.arraycopy(header, 0, content, 0, header.length);
        byte[] filler = "Mac OS X        ".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(filler, 0, content, header.length, filler.length);
        Files.write(file.resolveSibling("._" + file.getFileName()), content);
    }

    private Path tree(String name) throws IOException {
        try (Stream<Path> dirs = Files.list(home.resolve("src/example.com/acme"))) {
            return dirs.filter(d -> d.getFileName().toString().startsWith(name + "@")).findFirst().orElseThrow();
        }
    }

    private static void assertRefused(IngotException e, Path dir, String type) {
        String m = e.getMessage();
        assertTrue(m.contains(dir.toString()), m);
        assertTrue(m.contains(dir + " is on a volume of type " + type + ","), m);
        assertTrue(m.contains("AppleDouble"), m);
    }

    @Test
    void anIngotHomeOnAFatVolumeIsRefusedBeforeAnyTreeIsWritten() {
        volume(MAC, home, "msdos");

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertRefused(e, home, "msdos");
        assertTrue(e.getMessage().contains("INGOT_HOME"), e.getMessage());
        assertFalse(Files.exists(home.resolve("src")), "no tree is written");
        assertFalse(Files.exists(home.resolve("store")), "no store entry is written");
    }

    @Test
    void verifyOnAHomeMovedToAnExfatVolumeNamesTheVolumeInsteadOfAMismatch() throws Exception {
        gitTransport();
        workspace().lock(false, true);
        appleDouble(tree("decimal").resolve(NESTED));
        volume(MAC, home, "exfat");

        IngotException e = assertThrows(IngotException.class, () -> new Workspace(app, source().verifying()).lock(true, true));

        assertRefused(e, home, "exfat");
    }

    @Test
    void vendoringIntoAProjectOnAFatVolumeIsRefusedAndWritesNothing() {
        volume(MAC, app, "msdos");

        IngotException e = assertThrows(IngotException.class, () -> workspace().vendor("ingot test"));

        assertRefused(e, app.resolve(Workspace.VENDOR_DIRECTORY), "msdos");
        assertFalse(Files.exists(app.resolve(Workspace.VENDOR_DIRECTORY)));
    }

    @Test
    void aVendoredTreeOnAFatVolumeIsRefusedWithTheReason() throws Exception {
        workspace().vendor("ingot test");
        Path vendored = app.resolve(Workspace.VENDOR_DIRECTORY);
        appleDouble(vendored.resolve(DECIMAL + "@0.9.1").resolve(NESTED));
        volume(MAC, app, "msdos");

        IngotException verify = assertThrows(IngotException.class, () -> workspace().verifyVendored());
        IngotException build = assertThrows(IngotException.class, () -> workspace().lock(true, true));

        assertRefused(verify, vendored, "msdos");
        assertRefused(build, vendored, "msdos");
    }

    @Test
    void exportToAFatStickAndImportFromItAreRefused() throws Exception {
        workspace().lock(false, true);
        Path stick = tmp.resolve("stick");
        volume(MAC, stick, "msdos");

        IngotException export = assertThrows(IngotException.class, () -> workspace().export(stick.resolve("bundle"), "ingot test"));
        assertRefused(export, stick.resolve("bundle"), "msdos");
        assertFalse(Files.exists(stick.resolve("bundle")));

        Volumes.probe = Volumes.SYSTEM;
        workspace().export(stick.resolve("bundle"), "ingot test");
        Path manifest = app.resolve("ingot.toml");
        Files.writeString(manifest, Files.readString(manifest).replace("transport = \"vendor\"", "transport = \"import\""));
        volume(MAC, stick, "msdos");
        IngotException imported = assertThrows(IngotException.class, () -> workspace().importBundle(stick.resolve("bundle")));
        assertRefused(imported, stick.resolve("bundle"), "msdos");

        volume(MAC, app, "exfat");
        IngotException into = assertThrows(IngotException.class, () -> workspace().importBundle(stick.resolve("bundle")));
        assertRefused(into, app.resolve(Workspace.IMPORT_DIRECTORY), "exfat");
        assertFalse(Files.exists(app.resolve(Workspace.IMPORT_DIRECTORY)));

        Volumes.probe = Volumes.SYSTEM;
        assertEquals(2, workspace().importBundle(stick.resolve("bundle")), "the same bundle imports where it is not refused");
    }

    /** Probes that must not refuse: APFS on macOS, and FAT where macOS does not write AppleDouble files. */
    private static final List<Volumes.Probe> NOT_REFUSED = List.of(new Volumes.Probe(MAC, d -> "apfs"),
            new Volumes.Probe(MAC, d -> "hfs"), new Volumes.Probe("Linux", d -> "msdos"), new Volumes.Probe("Linux", d -> "vfat"),
            new Volumes.Probe("Windows 11", d -> "exFAT"));

    @Test
    void anAppleDoubleFileInAVendoredTreeIsStillAnUnexpectedFileWhereverItIsNotRefused() throws Exception {
        workspace().vendor("ingot test");
        appleDouble(app.resolve(Workspace.VENDOR_DIRECTORY).resolve(DECIMAL + "@0.9.1").resolve(NESTED));

        for (Volumes.Probe p : NOT_REFUSED) {
            Volumes.probe = p;
            IngotException e = assertThrows(IngotException.class, () -> workspace().verifyVendored(), p.os());
            assertTrue(e.getMessage().contains("._Decimal.java"), e.getMessage());
            assertFalse(e.getMessage().contains("AppleDouble"), e.getMessage());
        }
    }

    @Test
    void anAppleDoubleFileInACachedTreeStillFailsVerifyWhereverItIsNotRefused() throws Exception {
        gitTransport();
        workspace().lock(false, true);
        Path decimal = tree("decimal");
        appleDouble(decimal.resolve(NESTED));

        for (Volumes.Probe p : NOT_REFUSED) {
            Volumes.probe = p;
            IngotException e = assertThrows(IngotException.class, () -> new Workspace(app, source().verifying()).fetch(), p.os());
            assertTrue(e.getMessage().startsWith("the cached sources in " + decimal + " do not match"), e.getMessage());
        }
    }

    @Test
    void otherFileSystemsOnMacAndFatElsewhereKeepWorking() {
        for (Volumes.Probe p : NOT_REFUSED) {
            Volumes.probe = p;
            Workspace.VendorResult r = workspace().vendor("ingot test");
            assertEquals(2, r.packages(), p.os());
            assertEquals(2, workspace().verifyVendored().size(), p.os());
        }
    }
}
