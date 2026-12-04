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

class MainTest {
    @TempDir
    Path tmp;

    private Path app;
    private GitFixture money;
    private GitFixture decimal;

    private record Run(int code, String out, String err) {}

    private Run run(Path cwd, String... args) {
        return run(cwd, null, args);
    }

    private Run run(Path cwd, CountingGit git, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
        PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8);
        Map<String, String> env = Map.of("INGOT_HOME", tmp.resolve("home").toString());
        Main main = git == null ? new Main(o, e, env, cwd) : new Main(o, e, env, cwd, git.runner());
        int code = main.run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal");
        decimal.tag("v0.9.1");
        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"example.com/acme/decimal\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        money.commit("money");
        money.tag("v1.4.0");

        app = tmp.resolve("billing");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "billing"

                [dependencies]
                "example.com/acme/money" = { version = "1.4.0", git = "%s" }
                "maven:com.fasterxml.jackson.core:jackson-databind" = "2.18.2"
                """.formatted(money.url()));
    }

    private String shortCommit(GitFixture repo, String tag) {
        return repo.git("rev-parse", tag).strip().substring(0, 7);
    }

    @Test
    void lockWritesTheLockAndReportsCounts() {
        Run r = run(app, "lock");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().matches("resolved 3 packages \\(2 git, 1 maven\\) in \\d+\\.\\ds\nwrote ingot\\.lock\n"), r.out());
        assertTrue(Files.exists(app.resolve("ingot.lock")));

        Run again = run(app, "lock", "--locked");
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().endsWith("ingot.lock is up to date\n"), again.out());
    }

    @Test
    void aNoOpAnswersFromTheLockAndRefreshAsksTheHosts() {
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        assertEquals(0, run(app, git, "lock").code());
        git.reset();

        Run again = run(app, git, "lock", "--locked");
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().matches("resolved 3 packages \\(2 git, 1 maven\\) in \\d+\\.\\ds from ingot\\.lock and the cache\n"
                + "ingot\\.lock is up to date\n"), again.out());
        assertEquals(0, run(app, git, "fetch").code());
        assertEquals(0, run(app, git, "model").code());
        assertEquals(java.util.List.of(), git.networkCalls(), "calls: " + git.calls());

        Run refresh = run(app, git, "lock", "--locked", "--refresh");
        assertEquals(0, refresh.code(), refresh.err());
        assertTrue(refresh.out().matches("resolved 3 packages \\(2 git, 1 maven\\) in \\d+\\.\\ds\ningot\\.lock is up to date\n"),
                refresh.out());
        assertTrue(git.networkCalls().contains("ls-remote"), "calls: " + git.calls());
        assertEquals(0, run(app, git, "fetch", "--refresh").code());
        assertEquals(0, run(app, git, "model", "--refresh").code());
        assertEquals(2, run(app, git, "resolve", "--refresh").code(), "resolve always asks the hosts and has no --refresh");
    }

    @Test
    void verifyHashesTheCachedTreesAgainAndFailsOnTampering() throws Exception {
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        assertEquals(0, run(app, git, "lock").code());
        git.reset();
        assertEquals(0, run(app, git, "lock", "--locked").code());
        assertEquals(java.util.List.of(), git.calls(), "a warm no-op runs no git process");

        Path tree;
        try (java.util.stream.Stream<Path> dirs = Files.list(tmp.resolve("home/src/example.com/acme"))) {
            tree = dirs.filter(d -> d.getFileName().toString().startsWith("decimal@")).findFirst().orElseThrow();
        }
        Path manifest = tree.resolve("ingot.toml");
        assertTrue(manifest.toFile().setWritable(true));
        Files.writeString(manifest, Files.readString(manifest) + "# tampered\n");

        assertEquals(0, run(app, git, "fetch").code(), "the warm path trusts the record");
        for (String[] args : java.util.List.of(new String[] {"fetch", "--verify"}, new String[] {"lock", "--locked", "--verify"},
                new String[] {"model", "--verify"})) {
            Run r = run(app, git, args);
            assertEquals(1, r.code(), String.join(" ", args) + ": " + r.out());
            assertTrue(r.err().startsWith("error: the cached sources in " + tree + " do not match commit "), r.err());
        }
        assertEquals(java.util.List.of(), git.networkCalls(), "calls: " + git.calls());
        assertTrue(run(app, "--help").out().contains("--verify"));
    }

    @Test
    void treeShowsTheGraph() {
        Run r = run(app, "tree");
        assertEquals(0, r.code(), r.err());
        assertEquals("billing\n"
                + "└── example.com/acme/money 1.4.0 (" + shortCommit(money, "v1.4.0") + ")\n"
                + "    └── example.com/acme/decimal 0.9.1 (" + shortCommit(decimal, "v0.9.1") + ")\n", r.out());
    }

    @Test
    void treeMarksEveryEdgeThatIsNotCompile() throws Exception {
        money.manifest(GitFixture.packageManifest("money",
                "\"example.com/acme/decimal\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\", kind = \"compile-only\" }"));
        money.commit("compile-only decimal");
        money.tag("v1.5.0");
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "billing"

                [dependencies]
                "example.com/acme/money" = { version = "1.5.0", git = "%s", optional = true }
                """.formatted(money.url()));

        Run r = run(app, "tree");
        assertEquals(0, r.code(), r.err());
        assertEquals("billing\n"
                + "└── example.com/acme/money 1.5.0 (" + shortCommit(money, "v1.5.0") + ") [optional]\n"
                + "    └── example.com/acme/decimal 0.9.1 (" + shortCommit(decimal, "v0.9.1") + ") [compile-only]\n", r.out());
    }

    @Test
    void resolvePrintsTheBuildListAndMavenPassthrough() {
        Run r = run(app, "resolve");
        assertEquals(0, r.code(), r.err());
        assertEquals("example.com/acme/decimal 0.9.1 (" + shortCommit(decimal, "v0.9.1") + ")\n"
                + "example.com/acme/money 1.4.0 (" + shortCommit(money, "v1.4.0") + ")\n"
                + "maven:com.fasterxml.jackson.core:jackson-databind:2.18.2\n", r.out());
        assertTrue(Files.notExists(app.resolve("ingot.lock")), "resolve writes nothing");
    }

    @Test
    void fetchAndModelWorkFromTheLock() {
        assertEquals(0, run(app, "lock").code());
        Run fetch = run(app, "fetch");
        assertEquals(0, fetch.code(), fetch.err());
        assertEquals("verified 2 packages\n", fetch.out());

        Run model = run(app, "model");
        assertEquals(0, model.code(), model.err());
        assertTrue(model.out().startsWith("{\n  \"schema\": \"ingot.model/1\",\n"), model.out());
        Run json = run(app, "resolve", "--json");
        assertTrue(json.out().contains("\"directory\": null"), json.out());
    }

    @Test
    void runsInAnotherDirectoryWithDashC() {
        Run r = run(tmp, "-C", "billing", "resolve");
        assertEquals(0, r.code(), r.err());
    }

    @Test
    void failuresExitWithOneAndExplain() throws Exception {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n[dependencies]\n\"example.com/acme/money\" = { version = \"9.0.0\", git = \""
                + money.url() + "\" }\n");
        Run r = run(app, "lock");
        assertEquals(1, r.code());
        assertEquals("error: root requires example.com/acme/money 9.0.0, but tag v9.0.0 does not exist; available: 1.4.0\n", r.err());
    }

    @Test
    void usageErrorsExitWithTwo() {
        assertEquals(2, run(app).code());
        Run unknown = run(app, "deploy");
        assertEquals(2, unknown.code());
        assertEquals("ingot: unknown command \"deploy\"\nRun `ingot --help` for usage.\n", unknown.err());
        assertEquals(2, run(app, "lock", "--force").code());
    }

    @Test
    void acceptSignerNeedsRefreshAndAPathWithASigner() {
        String signer = "example.com/acme/money=ssh:SHA256:" + "A".repeat(43);
        Run noRefresh = run(app, "lock", "--accept-signer", signer);
        assertEquals(2, noRefresh.code());
        assertTrue(noRefresh.err().contains("--accept-signer needs --refresh"), noRefresh.err());
        assertEquals(2, run(app, "lock", "--refresh", "--locked", "--accept-signer", signer).code());
        assertEquals(2, run(app, "lock", "--refresh", "--accept-signer", "example.com/acme/money").code());
        assertEquals(2, run(app, "lock", "--refresh", "--accept-signer").code());
        assertEquals(2, run(app, "lock", "--refresh", "--accept-signer", signer, "--accept-signer", signer).code());
        // Without trust declarations an acknowledgment matches no change: a warning, not an error.
        Run accepted = run(app, "lock", "--refresh", "--accept-signer", signer);
        assertEquals(0, accepted.code(), accepted.err());
        assertTrue(accepted.err().contains("matches no signer change"), accepted.err());
    }

    @Test
    void helpAndVersionSucceed() {
        Run help = run(app, "--help");
        assertEquals(0, help.code());
        assertTrue(help.out().startsWith("ingot: git-native dependencies for the JVM"));
        Run version = run(app, "--version");
        assertEquals(0, version.code());
        assertTrue(version.out().startsWith("ingot "), version.out());
    }

    @Test
    void initWritesAManifestOnceThatParses() throws Exception {
        Path dir = tmp.resolve("My App");
        Files.createDirectories(dir);
        Run r = run(dir, "init", "--yes");
        assertEquals(0, r.code(), r.err());
        String text = Files.readString(dir.resolve("ingot.toml"));
        assertTrue(text.startsWith("#:schema https://"), text);
        assertTrue(text.contains("name = \"my-app\""), text);
        assertEquals(0, run(dir, "resolve").code(), "the generated manifest resolves");
        Run again = run(dir, "init", "--yes");
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().startsWith("nothing to change: "), again.out());
        assertEquals(text, Files.readString(dir.resolve("ingot.toml")), "the manifest is kept");
    }

    @Test
    void aCredentialInAGitUrlIsRefusedWithoutPrintingIt() throws Exception {
        String token = "ingot-synthetic-token-0000"; // synthetic, never a credential
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "billing"

                [dependencies]
                "example.com/acme/money" = { version = "1.4.0", git = "https://user:%s@example.com/acme/money.git" }
                """.formatted(token));
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        Run lock = run(app, git, "lock");
        assertEquals(1, lock.code(), lock.err());
        assertTrue(lock.err().contains("credentials never go in a git URL"), lock.err());
        for (String command : List.of("lock", "model", "tree")) {
            Run r = run(app, git, command);
            assertEquals(1, r.code(), command + ": " + r.err());
            assertFalse(r.out().contains(token) || r.err().contains(token), command + " printed the token");
        }
        assertEquals(List.of(), git.calls());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }
}
