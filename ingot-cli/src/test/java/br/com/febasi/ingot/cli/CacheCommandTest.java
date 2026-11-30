package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-33: {@code ingot store export} and {@code ingot store import}. */
class CacheCommandTest {
    @TempDir
    Path tmp;

    private Path app;
    private Path ci;

    private record Run(int code, String out, String err) {}

    private Run run(Path cwd, String home, GitRunner git, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
        PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8);
        Map<String, String> env = Map.of("INGOT_HOME", tmp.resolve(home).toString());
        int code = new Main(o, e, env, cwd, git).run(args);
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
        assertEquals(0, run(app, "home", new GitRunner(), "lock").code());
        // What a binary-mode build leaves in the home: the compiled package.
        Workspace.LockResult r = new Workspace(app, new GitSource(tmp.resolve("home"), new GitRunner(), w -> {})).lock(true, false);
        OutputCache outputs = new OutputCache(tmp.resolve("home"), w -> {});
        Map<String, Output> plan = outputs.plan(r.resolution(), r.sources());
        plan.values().forEach(o -> outputs.ensure(o, plan));

        ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        Files.copy(app.resolve("ingot.toml"), ci.resolve("ingot.toml"));
        Files.copy(app.resolve("ingot.lock"), ci.resolve("ingot.lock"));
    }

    @Test
    void exportThenImportIntoACleanHomeWithoutAnyGitHost() throws Exception {
        Run e = run(app, "home", new GitRunner(), "store", "export", "../cache");
        assertEquals(0, e.code(), e.err());
        assertEquals("exported 1 source tree and 1 compiled package to " + tmp.resolve("cache") + " (0 already there)\n", e.out());
        Files.move(tmp.resolve("decimal"), tmp.resolve("decimal-gone"));

        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        Run i = run(ci, "ci-home", git.runner(), "store", "import", "../cache", "--trust-outputs");
        assertEquals(0, i.code(), i.err());
        assertEquals("imported 1 source tree (0 already here) and 1 compiled package (0 already here) from " + tmp.resolve("cache")
                + "\nchecked 1 compiled package by compiling again: identical\n", i.out());

        Run locked = run(ci, "ci-home", git.runner(), "lock", "--locked");
        assertEquals(0, locked.code(), locked.err());
        assertTrue(locked.out().contains("from ingot.lock and the cache"), locked.out());
        assertEquals(List.of(), git.calls());
    }

    @Test
    void compiledPackagesImportedFromACacheArePassedOnOnlyWhenAsked() {
        assertEquals(0, run(app, "home", new GitRunner(), "store", "export", "../cache").code());
        assertEquals(0, run(ci, "ci-home", new GitRunner(), "store", "import", "../cache", "--trust-outputs").code());

        Run e = run(ci, "ci-home", new GitRunner(), "store", "export", "../team");
        assertEquals(0, e.code(), e.err());
        assertTrue(e.out().startsWith("exported 1 source tree and 0 compiled packages"), e.out());
        assertTrue(e.out().contains("left out 1 compiled package that this home imported from a cache: pass --include-imported"),
                e.out());

        Run asked = run(ci, "ci-home", new GitRunner(), "store", "export", "../team", "--include-imported");
        assertEquals(0, asked.code(), asked.err());
        assertTrue(asked.out().startsWith("exported 0 source trees and 1 compiled package"), asked.out());
    }

    @Test
    void withoutTheOptInTheCompiledPackagesAreNamedButNotRead() {
        assertEquals(0, run(app, "home", new GitRunner(), "store", "export", "../cache", "--prune").code());

        Run i = run(ci, "ci-home", new GitRunner(), "store", "import", "../cache");

        assertEquals(0, i.code(), i.err());
        assertTrue(i.out().startsWith("imported 1 source tree (0 already here) and 0 compiled packages"), i.out());
        assertTrue(i.out().contains("pass --trust-outputs when only trusted jobs write it"), i.out());
    }

    @Test
    void aRefusedCacheFailsWithTheReason() throws Exception {
        Files.createDirectories(tmp.resolve("cache"));
        Files.writeString(tmp.resolve("cache/README"), "x\n");

        Run i = run(ci, "ci-home", new GitRunner(), "store", "import", "../cache");

        assertEquals(Main.FAILED, i.code());
        assertTrue(i.err().contains("is not a cache directory"), i.err());
    }

    @Test
    void usageErrors() {
        assertEquals(Main.USAGE, run(app, "home", new GitRunner(), "store", "export").code());
        assertEquals(Main.USAGE, run(app, "home", new GitRunner(), "store", "import", "a", "b").code());
        assertEquals(Main.USAGE, run(app, "home", new GitRunner(), "store", "import", "c", "--check-outputs", "2").code());
        assertEquals(Main.USAGE, run(app, "home", new GitRunner(), "store", "import", "c", "--trust-outputs", "--check-outputs", "x").code());
        assertEquals(Main.USAGE, run(app, "home", new GitRunner(), "store", "export", "c", "--trust-outputs").code());
        Run unknown = run(app, "home", new GitRunner(), "store", "export", "c", "--check-outputs", "1");
        assertEquals(Main.USAGE, unknown.code());
        assertTrue(unknown.err().contains("--check-outputs is an option of store import"), unknown.err());
    }
}
