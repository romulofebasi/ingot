package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/** ING-15: {@code ingot fetch --export} on the trusted worker and {@code --import} in the pull-request job. */
class TrustedExportCommandTest {
    @TempDir
    Path tmp;

    private Path worker;
    private Path checkout;
    private CountingGit git;

    private record Run(int code, String out, String err) {}

    private Run run(Path cwd, String home, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Map<String, String> env = Map.of("INGOT_HOME", tmp.resolve(home).toString());
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                env, cwd, git.runner()).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void graph() throws Exception {
        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.file("src/main/java/com/acme/Money.java", "package com.acme; public record Money(long cents) {}\n");
        money.commit("money");
        money.tag("v1.4.0");
        worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        Files.writeString(worker.resolve("ingot.toml"), """
                [package]
                name = "billing"
                transport = "import"

                [dependencies]
                "example.com/acme/money" = { version = "1.4.0", git = "%s" }
                """.formatted(money.url()));
        git = CountingGit.create(tmp.resolve("bin"));
        assertEquals(0, run(worker, "worker-home", "lock").code());
        checkout = tmp.resolve("checkout");
        Files.createDirectories(checkout);
        Files.copy(worker.resolve("ingot.toml"), checkout.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), checkout.resolve("ingot.lock"));
    }

    @Test
    void theWorkerExportsAndTheCheckoutImportsAndBuildsLockedWithoutGit() {
        Run export = run(worker, "worker-home", "fetch", "--export", "../bundle");
        assertEquals(0, export.code(), export.err());
        assertEquals("exported 1 package to " + tmp.resolve("bundle") + "\n", export.out());

        git.reset();
        Run imported = run(checkout, "pr-home", "fetch", "--import", tmp.resolve("bundle").toString());
        assertEquals(0, imported.code(), imported.err());
        assertEquals("imported 1 package into .ingot/import\n", imported.out());

        Run locked = run(checkout, "pr-home", "lock", "--locked");
        assertEquals(0, locked.code(), locked.err());
        assertEquals(List.of(), git.calls(), "the pull-request side runs no git process");
    }

    @Test
    void anImportThatDoesNotMatchTheLockFailsWithExitCodeOne() throws Exception {
        assertEquals(0, run(worker, "worker-home", "fetch", "--export", "../bundle").code());
        Path file = tmp.resolve("bundle/example.com/acme/money@1.4.0/src/main/java/com/acme/Money.java");
        Files.writeString(file, "class Evil {}\n");

        Run imported = run(checkout, "pr-home", "fetch", "--import", "../bundle");

        assertEquals(1, imported.code());
        assertTrue(imported.err().contains("example.com/acme/money@1.4.0/src/main/java/com/acme/Money.java was modified"), imported.err());
        assertFalse(Files.exists(checkout.resolve(".ingot/import")));
    }

    @Test
    void exportAndImportTakeOneDirectoryEach() {
        assertEquals(2, run(worker, "worker-home", "fetch", "--export").code());
        assertEquals(2, run(worker, "worker-home", "fetch", "--import", "a", "--export", "b").code());
        assertEquals(2, run(worker, "worker-home", "fetch", "--import", "a", "--refresh").code());
    }
}
