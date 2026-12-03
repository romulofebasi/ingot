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
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-48 through {@code Main}: {@code ingot why}, {@code ingot why-not} and the pointer from {@code ingot outdated}. */
class WhyCommandTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String DECIMAL = "example.com/acme/decimal";

    @TempDir
    Path tmp;

    private Path app;
    private GitFixture money;
    private GitFixture decimal;
    private CountingGit git;

    private record Run(int code, String out, String err) {}

    private Run run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Main main = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), app, git.runner(), false, Clock.systemUTC());
        int code = main.run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static void release(GitFixture repo, String tag) {
        repo.file("README.md", tag + "\n").commit(tag);
        repo.tag(tag);
    }

    /** money 1.4.0 requires decimal 0.9.1; the root requires decimal 0.9.0 itself. */
    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal");
        decimal.tag("v0.9.0");
        release(decimal, "v0.9.1");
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
                "%s" = { version = "0.9.0", git = "%s" }
                """.formatted(MONEY, money.url(), DECIMAL, decimal.url()));
        git = CountingGit.create(tmp.resolve("bin"));
        assertEquals(0, run("lock").code());
        git.reset();
    }

    private static JsonNode valid(String json, String schemaFile) throws Exception {
        JsonNode doc = new ObjectMapper().readTree(json);
        Path schema = Path.of(System.getProperty("ingot.schemas"), schemaFile);
        assertEquals(Set.of(), JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(Files.readString(schema)).validate(doc));
        return doc;
    }

    @Test
    void whyPrintsTheChainToTheDecisiveRequirementOffline() throws Exception {
        Run text = run("why", DECIMAL);
        assertEquals(0, text.code(), text.err());
        assertTrue(text.out().contains("<- decisive"), text.out());
        assertTrue(text.out().contains("ingot.toml:6"), "the root's own requirement is listed with its line: " + text.out());

        Run json = run("why", DECIMAL, "--json");
        assertEquals(0, json.code(), json.err());
        JsonNode doc = valid(json.out(), "ingot.why-1.schema.json");
        assertEquals("selected", doc.get("status").asText());
        assertEquals("0.9.1", doc.get("version").asText());
        assertEquals(MONEY, doc.get("decisive").get("package").asText());
        assertEquals(2, doc.get("chain").size());
        assertEquals("root", doc.get("chain").get(0).get("by").asText());
        assertEquals(5, doc.get("chain").get(0).get("line").asInt());
        assertEquals("0.9.0", doc.get("others").get(0).get("requirement").asText());
        assertEquals(6, doc.get("others").get(0).get("line").asInt());
        assertEquals(List.of(), git.networkCalls(), "why answers from the lock and the mirrors");
    }

    @Test
    void whyNotClassifiesAndFollowsItsSchema() throws Exception {
        release(decimal, "v1.0.0");
        Run major = run("why-not", DECIMAL, "1.0.0", "--json");
        assertEquals(0, major.code(), major.err());
        JsonNode doc = valid(major.out(), "ingot.why-not-1.schema.json");
        assertEquals("major", doc.get("reason").asText());
        assertEquals("absent", doc.get("tag").get("state").asText(), "the local listings predate the tag; only --refresh reads the host");
        assertEquals(2, doc.get("blocking").size());
        assertEquals(List.of(), git.networkCalls());

        Run refreshed = run("why-not", DECIMAL, "1.0.0", "--json", "--refresh");
        assertEquals(0, refreshed.code(), refreshed.err());
        JsonNode host = valid(refreshed.out(), "ingot.why-not-1.schema.json");
        assertEquals("present", host.get("tag").get("state").asText());
        assertEquals("host", host.get("tag").get("source").asText());

        Run below = run("why-not", DECIMAL, "0.9.0");
        assertEquals(0, below.code(), below.err());
        assertTrue(below.out().contains(MONEY), below.out());
        assertEquals("below", new ObjectMapper().readTree(run("why-not", DECIMAL, "0.9.0", "--json").out()).get("reason").asText());
    }

    @Test
    void exitCodes() {
        assertEquals(Main.FAILED, run("why", "example.com/acme/nothing").code(), "nothing requires it");
        assertEquals(Main.FAILED, run("why-not", "example.com/acme/nothing", "1.0.0").code());
        assertEquals(Main.USAGE, run("why").code());
        assertEquals(Main.USAGE, run("why-not", DECIMAL).code());
        assertEquals(Main.USAGE, run("why-not", DECIMAL, "one").code(), "not a semantic version");
        assertEquals(Main.USAGE, run("why", DECIMAL, "--tree").code());
    }

    @Test
    void outdatedPointsToWhyNotForAHeldBackPackage() {
        release(decimal, "v0.9.2");
        Run r = run("outdated");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().contains("ingot why-not " + DECIMAL + " 0.9.2"), r.out());
    }
}
