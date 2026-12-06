package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

/** ING-82: {@code ingot fetch --export <dir> --policy <file>} on the pre-merge worker. */
class PreMergeExportCommandTest {
    private static final String HOST = "https://git.example.com/acme/";

    @TempDir
    Path tmp;

    private Path worker;
    private CountingGit git;

    private record Run(int code, String out, String err) {}

    private Run run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Map<String, String> env = Map.of("INGOT_HOME", tmp.resolve("home").toString());
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                env, worker, git.runner()).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void graph() throws Exception {
        GitFixture money = GitFixture.create(tmp.resolve("repos/money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.commit("money");
        money.tag("v1.4.0");
        git = CountingGit.create(tmp.resolve("bin"), List.of("url." + tmp.resolve("repos").toUri() + ".insteadOf=" + HOST));
        worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        Files.writeString(worker.resolve("ingot.toml"), """
                [package]
                name = "billing"

                [dependencies]
                "example.com/acme/money" = { version = "1.4.0", git = "%smoney" }
                """.formatted(HOST));
        assertEquals(0, run("lock").code());
        Files.copy(worker.resolve("ingot.lock"), tmp.resolve("base.lock"));
        git.reset();
    }

    private Path policy(String host, String packages) throws Exception {
        Path file = tmp.resolve("export-policy.toml");
        Files.writeString(file, "packages = \"" + packages + "\"\n\n[[allow]]\nhost = \"" + host + "\"\nprefix = \"acme/\"\n");
        return file;
    }

    @Test
    void anAllowedLockIsExported() throws Exception {
        Run r = run("fetch", "--export", "../bundle", "--policy", policy("git.example.com", "base").toString(), "--base-lock",
                tmp.resolve("base.lock").toString());
        assertEquals(0, r.code(), r.err());
        assertEquals("exported 1 package to " + tmp.resolve("bundle") + "\n", r.out());
    }

    @Test
    void aLockOutsideThePolicyFailsNamingThePackageAndTheRuleWithoutGit() throws Exception {
        Run r = run("fetch", "--export", "../bundle", "--policy", policy("github.com", "any").toString());
        assertNotEquals(0, r.code());
        assertTrue(r.err().contains("example.com/acme/money") && r.err().contains("rule host"), r.err());
        assertEquals(List.of(), git.calls());
        assertFalse(Files.exists(tmp.resolve("bundle")));
    }

    @Test
    void policyOptionsBelongToExportOnly() throws Exception {
        String file = policy("git.example.com", "base").toString();
        assertNotEquals(0, run("fetch", "--import", "../bundle", "--policy", file).code());
        assertNotEquals(0, run("fetch", "--policy", file).code());
        Run baseLock = run("fetch", "--export", "../bundle", "--base-lock", tmp.resolve("base.lock").toString());
        assertNotEquals(0, baseLock.code());
        assertTrue(baseLock.err().contains("--policy"), baseLock.err());
        Run allowNew = run("fetch", "--export", "../bundle", "--allow-new", "example.com/acme/money");
        assertNotEquals(0, allowNew.code());
        assertTrue(allowNew.err().contains("--policy"), allowNew.err());
        assertEquals(List.of(), git.calls());
    }
}
