package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** ING-14: the {@code ingot vendor} command. */
class VendorCommandTest {
    @TempDir
    Path tmp;

    private Path app;
    private CountingGit git;

    private record Run(int code, String out, String err) {}

    private Run run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Map<String, String> env = Map.of("INGOT_HOME", tmp.resolve("home").toString());
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                env, app, git.runner()).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void graph() throws Exception {
        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.file("src/main/java/com/acme/Money.java", "package com.acme; public record Money(long cents) {}\n");
        money.commit("money");
        money.tag("v1.4.0");
        app = tmp.resolve("billing");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "billing"
                transport = "vendor"

                [dependencies]
                "example.com/acme/money" = { version = "1.4.0", git = "%s" }
                """.formatted(money.url()));
        git = CountingGit.create(tmp.resolve("bin"));
    }

    @Test
    void vendorWritesTheTreeAndVerifyChecksItWithoutGit() {
        Run r = run("vendor");
        assertEquals(0, r.code(), r.err());
        assertEquals("wrote ingot.lock\nvendored 1 package into vendor/ingot\n", r.out());
        assertTrue(Files.isRegularFile(app.resolve("vendor/ingot/ingot.provenance")));

        assertEquals("vendor/ingot is up to date\n", run("vendor").out());

        git.reset();
        Run verify = run("vendor", "--verify");
        assertEquals(0, verify.code(), verify.err());
        assertEquals("verified 1 vendored package in vendor/ingot\n", verify.out());
        assertEquals(List.of(), git.calls());
    }

    @Test
    void anEditedVendoredFileFailsVerifyWithExitCodeOneAndNamesTheFile() throws Exception {
        assertEquals(0, run("vendor").code());
        Path file = app.resolve("vendor/ingot/example.com/acme/money@1.4.0/src/main/java/com/acme/Money.java");
        Files.writeString(file, "package com.acme; public record Money(long cents) { /* changed */ }\n");

        Run verify = run("vendor", "--verify");
        assertEquals(1, verify.code());
        assertTrue(verify.err().startsWith("error: vendor/ingot: example.com/acme/money@1.4.0/src/main/java/com/acme/Money.java was modified"),
                verify.err());

        Run locked = run("lock", "--locked");
        assertEquals(1, locked.code());
        assertTrue(locked.err().contains("Money.java was modified"), locked.err());
    }

    @Test
    void anUnknownOptionIsAUsageError() {
        assertEquals(2, run("vendor", "--locked").code());
    }
}
