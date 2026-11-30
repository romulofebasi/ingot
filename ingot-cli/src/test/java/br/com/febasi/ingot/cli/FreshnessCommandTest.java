package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-41 through {@code Main}: {@code ingot outdated}, {@code ingot update} and the update hint. */
class FreshnessCommandTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String HINT = "ingot: 1 update available; run `ingot outdated`\n";

    @TempDir
    Path tmp;

    private Path app;
    private GitFixture money;
    private GitFixture decimal;
    private CountingGit git;
    private Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

    private record Run(int code, String out, String err) {}

    /** A run as a person at a terminal, outside CI, unless {@code env} says otherwise. */
    private Run run(boolean terminal, Map<String, String> env, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Map<String, String> all = new HashMap<>(env);
        all.put("INGOT_HOME", tmp.resolve("home").toString());
        Main main = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8), all,
                app, git.runner(), terminal, Clock.fixed(now, ZoneOffset.UTC));
        int code = main.run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private Run run(String... args) {
        return run(true, Map.of(), args);
    }

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal");
        decimal.tag("v0.9.1");
        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        money.commit("money");
        money.tag("v1.4.0");
        app = tmp.resolve("billing");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "billing"

                [dependencies]
                "%s" = { version = "1.4.0", git = "%s" }
                """.formatted(MONEY, money.url()));
        git = CountingGit.create(tmp.resolve("bin"));
        assertEquals(0, run(false, Map.of(), "lock").code());
    }

    private void release(GitFixture repo, String tag) {
        repo.file("README.md", tag + "\n").commit(tag);
        repo.tag(tag);
    }

    /** A host read that records a new compatible release of money, as `ingot outdated` makes it. */
    private void recordAnUpdate() {
        release(money, "v1.5.0");
        assertEquals(0, run(false, Map.of(), "outdated").code());
        git.reset();
    }

    // outdated

    @Test
    void outdatedPrintsATableAndASummary() {
        release(money, "v1.5.0");
        release(money, "v2.0.0");
        Run r = run(false, Map.of(), "outdated");
        assertEquals(0, r.code(), r.err());
        List<String> lines = r.out().lines().toList();
        assertTrue(lines.get(0).matches("package\\s+locked\\s+compatible\\s+latest"), r.out());
        assertTrue(lines.get(1).matches(DECIMAL + "\\s+0\\.9\\.1 \\(\\d{4}-\\d\\d-\\d\\d\\)\\s+-\\s+-\\s+indirect"), r.out());
        assertTrue(lines.get(2).matches(MONEY + "\\s+1\\.4\\.0 \\(\\d{4}-\\d\\d-\\d\\d\\)\\s+1\\.5\\.0\\s+2\\.0\\.0"), r.out());
        assertTrue(lines.getLast().matches("2 packages checked in \\d+\\.\\ds: 1 compatible update, 1 new major version"
                + " \\(direct dependencies; `ingot update <path>` applies one\\)"), r.out());
        assertEquals("", r.err(), "outdated is the report itself; it shows no hint");
    }

    @Test
    void outdatedJsonFollowsItsSchema() throws Exception {
        release(money, "v1.5.0");
        Run r = run(true, Map.of(), "outdated", "--format", "json");
        assertEquals(0, r.code(), r.err());
        assertEquals("", r.err());
        JsonNode doc = new ObjectMapper().readTree(r.out());
        Path schema = Path.of(System.getProperty("ingot.schemas"), "ingot.outdated-1.schema.json");
        assertEquals(Set.of(), JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(Files.readString(schema)).validate(doc));
        assertEquals("ingot.outdated/1", doc.get("schema").asText());
        assertEquals(now.toString(), doc.get("checked").asText());
        JsonNode m = doc.get("packages").get(1);
        assertEquals(MONEY, m.get("path").asText());
        assertEquals("1.5.0", m.get("compatible").get("version").asText());
        assertTrue(m.get("latest").isNull());
        assertTrue(m.get("drift").isNull());
        assertEquals(1, doc.get("summary").get("updates").asInt());
        assertEquals(r.out(), run(false, Map.of(), "outdated", "--json").out());
    }

    @Test
    void exitCodesSeparateUpdatesFromDrift() {
        assertEquals(0, run(false, Map.of(), "outdated", "--exit-code").code(), "nothing newer");
        release(money, "v1.5.0");
        assertEquals(0, run(false, Map.of(), "outdated").code(), "updates alone succeed by default");
        assertEquals(Main.UPDATES, run(false, Map.of(), "outdated", "--exit-code").code());

        decimal.file("README.md", "moved\n").commit("moved");
        decimal.moveTag("v0.9.1");
        Run moved = run(false, Map.of(), "outdated", "--exit-code");
        assertEquals(Main.FAILED, moved.code(), "drift fails, with or without --exit-code");
        assertTrue(moved.out().contains("error: tag v0.9.1 of " + DECIMAL + " moved: ingot.lock has commit"), moved.out());
        assertEquals(Main.FAILED, run(false, Map.of(), "outdated", "--format", "json").code());
        assertEquals(Main.USAGE, run(false, Map.of(), "outdated", "--format", "yaml").code());
    }

    // update

    @Test
    void updateRewritesTheRequirementAndTheLock() throws Exception {
        release(money, "v1.5.0");
        Run r = run(false, Map.of(), "update", MONEY);
        assertEquals(0, r.code(), r.err());
        assertEquals("updated " + MONEY + " from 1.4.0 to 1.5.0 in ingot.toml\nwrote ingot.lock\n", r.out());
        assertTrue(Files.readString(app.resolve("ingot.toml")).contains("version = \"1.5.0\""));
        assertEquals(0, run(false, Map.of(), "lock", "--locked").code());

        Run again = run(false, Map.of(), "update", MONEY);
        assertEquals(MONEY + " already requires 1.5.0, the newest compatible release\ningot.lock is up to date\n", again.out());
        assertEquals(Main.USAGE, run(false, Map.of(), "update").code());
        assertEquals(Main.FAILED, run(false, Map.of(), "update", DECIMAL).code());
    }

    // hints

    @Test
    void aWarmCommandShowsOneHintFromTheRecordWithoutContactingAHost() {
        recordAnUpdate();
        Run r = run("lock", "--locked");
        assertEquals(0, r.code(), r.err());
        assertEquals(HINT, r.err());
        assertTrue(r.out().endsWith("ingot.lock is up to date\n"), "stdout is unchanged: " + r.out());
        assertEquals(List.of(), git.networkCalls(), "a hint is never worth a network call");
    }

    @Test
    void theHintIsShownAtMostOncePerDayPerProject() {
        recordAnUpdate();
        assertEquals(HINT, run("lock", "--locked").err());
        assertEquals("", run("fetch").err(), "shown less than a day ago");
        now = now.plus(Duration.ofHours(23));
        assertEquals("", run("lock", "--locked").err());
        now = now.plus(Duration.ofHours(2));
        assertEquals(HINT, run("lock", "--locked").err());
    }

    @Test
    void theHintIsOffInCiWithTheOptOutAndWithoutATerminal() {
        recordAnUpdate();
        assertEquals("", run(true, Map.of("CI", "true"), "lock", "--locked").err());
        assertEquals("", run(true, Map.of("GITHUB_ACTIONS", "true"), "lock", "--locked").err());
        assertEquals("", run(true, Map.of("INGOT_NO_UPDATE_HINTS", "1"), "lock", "--locked").err());
        assertEquals("", run(false, Map.of(), "lock", "--locked").err());
        assertEquals(HINT, run(true, Map.of("CI", "false", "INGOT_NO_UPDATE_HINTS", "0"), "lock", "--locked").err(),
                "an explicit false is not a CI and not an opt-out");
    }

    @Test
    void machineOutputNeverCarriesAHint() {
        recordAnUpdate();
        Run model = run("model", "--no-fetch");
        assertEquals(0, model.code(), model.err());
        assertEquals("", model.err());
        Run json = run("resolve", "--json");
        assertEquals(0, json.code(), json.err());
        assertEquals("", json.err());
        assertEquals(HINT, run("lock", "--locked").err(), "and the hint is still due afterwards");
    }

    @Test
    void aMovedTagSeenByAnotherReadIsHinted() {
        decimal.file("README.md", "moved\n").commit("moved");
        decimal.moveTag("v0.9.1");
        assertEquals(Main.FAILED, run(false, Map.of(), "outdated").code());
        git.reset();
        Run r = run("lock", "--locked");
        assertEquals(0, r.code(), "the warm path still builds the locked, verified commit");
        assertEquals("ingot: 1 locked tag moved on the host; run `ingot outdated`\n", r.err());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void hostsNotReadForTwoWeeksAreHinted() {
        assertEquals("", run("lock", "--locked").err(), "the lock just read both hosts");
        now = now.plus(Duration.ofDays(15));
        assertEquals("ingot: 2 packages were not checked against their hosts for 14 days; run `ingot outdated`\n",
                run("lock", "--locked").err());
    }
}
