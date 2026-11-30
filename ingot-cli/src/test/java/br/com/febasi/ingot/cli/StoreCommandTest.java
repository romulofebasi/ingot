package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-31: {@code ingot store status} and {@code ingot store prune}. */
class StoreCommandTest {
    @TempDir
    Path tmp;

    private Path app;

    private record Run(int code, String out, String err) {}

    private Run run(String link, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
        PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8);
        Map<String, String> env = Map.of("INGOT_HOME", tmp.resolve("home").toString(), "INGOT_STORE_LINK", link);
        int code = new Main(o, e, env, app).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void project() throws Exception {
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file("src/main/java/com/acme/Decimal.java", "package com.acme; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.1");
        app = tmp.resolve("billing");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n"
                + "\"example.com/acme/decimal\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");
    }

    @Test
    void statusShowsEntriesTreesAndProjects() {
        assertEquals(0, run("hardlink", "lock").code());
        Run r = run("hardlink", "store", "status");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().contains("store     " + tmp.resolve("home").toAbsolutePath().resolve("store") + "\n"), r.out());
        assertTrue(r.out().contains("link      hardlink (INGOT_STORE_LINK=hardlink)\n"), r.out());
        assertTrue(r.out().matches("(?s).*entries   2 files, \\d+ B\n.*"), r.out());
        assertTrue(r.out().matches("(?s).*trees     1 in src/, \\d+ B .*"), r.out());
        assertTrue(r.out().contains("projects  1 registered\n"), r.out());
    }

    @Test
    void pruneKeepsWhatTheLockUsesAndReportsWhatItRemoved() {
        assertEquals(0, run("clone", "lock").code());
        Run r = run("clone", "store", "prune");
        assertEquals(0, r.code(), r.err());
        assertEquals("removed 0 trees (0 B), 0 store entries (0 B), 0 compiled packages (0 B), 0 verification records, 0 temporary files and 0 stale"
                + " project registrations\n", r.out());
        assertTrue(run("clone", "store", "status").out().contains("entries   2 files"));
        assertEquals(0, run("clone", "lock", "--locked").code());
    }

    @Test
    void usageErrors() {
        assertEquals(Main.USAGE, run("auto", "store").code());
        Run unknown = run("auto", "store", "gc");
        assertEquals(Main.USAGE, unknown.code());
        assertTrue(unknown.err().contains("unknown store subcommand \"gc\""), unknown.err());
        Run bad = run("symlink", "store", "status");
        assertEquals(Main.FAILED, bad.code());
        assertTrue(bad.err().contains("INGOT_STORE_LINK must be auto, clone, hardlink or copy"), bad.err());
    }
}
