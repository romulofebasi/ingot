package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-65 (ADR-0028 decision 3): a package whose tree holds a name Windows cannot hold is refused
 * on every system with the same message, before anything of the tree is written. The names are
 * committed to the index without a file on disk, so the test runs on Windows too.
 */
class WindowsNamesTest {
    private static final String LIB = "example.com/acme/lib";

    @TempDir
    Path tmp;

    private GitFixture lib;
    private Path app;

    @BeforeEach
    void repository() throws Exception {
        lib = GitFixture.create(tmp.resolve("repos").resolve("lib"));
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.file("src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public class Lib {}\n");
        lib.commit("first");
        lib.tag("v1.0.0");
        app = tmp.resolve("app");
        Files.createDirectories(app);
    }

    /** Commits a blob at {@code path}, a name this machine may not be able to create, and tags it {@code tag}. */
    private void commitName(String path, String tag) throws Exception {
        Path f = tmp.resolve("blob.txt");
        Files.writeString(f, "PWNED\n");
        String blob = lib.git("hash-object", "-w", f.toString()).strip();
        lib.git("read-tree", "v1.0.0");
        // Git for Windows refuses such names in the index unless core.protectNTFS is off.
        lib.git("-c", "core.protectNTFS=false", "update-index", "--add", "--cacheinfo", "100644," + blob + "," + path);
        String tree = lib.git("-c", "core.protectNTFS=false", "write-tree").strip();
        lib.git("tag", tag, lib.git("commit-tree", tree, "-p", "v1.0.0", "-m", tag).strip());
    }

    private IngotException refused(String version) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), GitFixture.packageManifest("app",
                "\"" + LIB + "\" = { version = \"" + version + "\", git = \"" + lib.url() + "\" }"));
        Workspace w = new Workspace(app, new GitSource(tmp.resolve("home"), new GitRunner(), x -> {}), Parallel.jobs(2));
        return assertThrows(IngotException.class, () -> w.lock(false, true));
    }

    private List<Path> written() throws Exception {
        Path home = tmp.resolve("home");
        if (!Files.exists(home)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(home)) {
            return walk.filter(p -> p.getFileName().toString().equals("Lib.java")).toList();
        }
    }

    @Test
    void aReservedDeviceNameIsRefusedBeforeTheTreeIsWritten() throws Exception {
        commitName("src/main/resources/aux.properties", "v1.1.0");
        IngotException e = refused("1.1.0");
        assertTrue(e.getMessage().contains(LIB + " at commit "), e.getMessage());
        assertTrue(e.getMessage().contains("has the path src/main/resources/aux.properties, whose name aux.properties is the"
                + " reserved device name aux, which Windows cannot hold; a tree with it is refused on every system (ADR-0028"),
                e.getMessage());
        assertEquals(List.of(), written(), "nothing of the tree was written");
        assertTrue(Files.notExists(app.resolve("ingot.lock")), "nothing is locked");
    }

    @Test
    void aTrailingDotAndAnAlternateDataStreamAreRefused() throws Exception {
        commitName("docs/notes.", "v1.1.0");
        assertTrue(refused("1.1.0").getMessage().contains("whose name notes. ends in a dot"));
        commitName("docs/a:stream", "v1.2.0");
        assertTrue(refused("1.2.0").getMessage().contains("whose name a:stream has the character :"));
    }
}
