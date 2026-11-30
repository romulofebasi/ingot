package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-33 with ING-38: cache directories and the homes they fill obey the refusal of FAT and exFAT
 * volumes on macOS, where AppleDouble files would sit next to every file. The volume type comes
 * from a probe the test replaces.
 */
class CacheVolumeTest {
    @TempDir
    Path temp;

    private Path tmp;
    private Path app;

    @BeforeEach
    void project() throws Exception {
        tmp = temp.toRealPath();
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file("src/main/java/com/acme/Decimal.java", "package com.acme; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.1");
        app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n"
                + "\"example.com/acme/decimal\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");
        workspace(tmp.resolve("home")).lock(false, true);
    }

    @AfterEach
    void systemProbe() {
        Volumes.probe = Volumes.SYSTEM;
    }

    /** Pretends to run on macOS with {@code dir}, and everything under it, on a {@code type} volume. */
    private static void volume(Path dir, String type) {
        Function<Path, String> types = p -> p.toAbsolutePath().normalize().startsWith(dir) ? type : "apfs";
        Volumes.probe = new Volumes.Probe("Mac OS X", types);
    }

    private Workspace workspace(Path home) {
        return new Workspace(app, new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2), w -> {});
    }

    @Test
    void exportRefusesACacheDirectoryOnAnAppleDoubleVolumeBeforeWritingIt() throws Exception {
        Path cache = tmp.resolve("stick/cache");
        // The mount point of the volume exists; the cache directory does not yet.
        Files.createDirectories(tmp.resolve("stick"));
        volume(tmp.resolve("stick"), "msdos");

        IngotException e = assertThrows(IngotException.class,
                () -> new CacheTransport(workspace(tmp.resolve("home")), w -> {}).export(cache, "t", false));

        assertTrue(e.getMessage().contains("the cache directory"), e.getMessage());
        assertTrue(e.getMessage().contains("msdos"), e.getMessage());
        assertFalse(Files.exists(cache));
    }

    @Test
    void importRefusesACacheDirectoryOnAnAppleDoubleVolume() {
        Path cache = tmp.resolve("stick/cache");
        new CacheTransport(workspace(tmp.resolve("home")), w -> {}).export(cache, "t", false);
        volume(tmp.resolve("stick"), "exfat");

        IngotException e = assertThrows(IngotException.class,
                () -> new CacheTransport(workspace(tmp.resolve("ci-home")), w -> {}).importFrom(cache, true, 1));

        assertTrue(e.getMessage().contains("the cache directory"), e.getMessage());
        assertFalse(Files.exists(tmp.resolve("ci-home/src")));
    }

    @Test
    void importOfCompiledPackagesAloneRefusesAHomeOnAnAppleDoubleVolume() throws Exception {
        // A vendored project takes no sources from the cache, so only compiled packages would be written.
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml"))
                .replace("name = \"billing\"", "name = \"billing\"\ntransport = \"vendor\""));
        workspace(tmp.resolve("home")).vendor("t");
        Path cache = tmp.resolve("cache");
        new CacheTransport(workspace(tmp.resolve("home")), w -> {}).export(cache, "t", false);
        Files.createDirectories(tmp.resolve("stick"));
        volume(tmp.resolve("stick"), "exfat");

        IngotException e = assertThrows(IngotException.class,
                () -> new CacheTransport(workspace(tmp.resolve("stick/ci-home")), w -> {}).importFrom(cache, true, 0));

        assertTrue(e.getMessage().contains("the Ingot home (INGOT_HOME)"), e.getMessage());
        assertFalse(Files.exists(tmp.resolve("stick/ci-home/build")));
    }

    @Test
    void importRefusesAHomeOnAnAppleDoubleVolume() throws Exception {
        Path cache = tmp.resolve("cache");
        new CacheTransport(workspace(tmp.resolve("home")), w -> {}).export(cache, "t", false);
        Files.createDirectories(tmp.resolve("stick"));
        volume(tmp.resolve("stick"), "exfat");

        IngotException e = assertThrows(IngotException.class,
                () -> new CacheTransport(workspace(tmp.resolve("stick/ci-home")), w -> {}).importFrom(cache, false, 0));

        assertTrue(e.getMessage().contains("the Ingot home (INGOT_HOME)"), e.getMessage());
        assertFalse(Files.exists(tmp.resolve("stick/ci-home/src")));
    }
}
