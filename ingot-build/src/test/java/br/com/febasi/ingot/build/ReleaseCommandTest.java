package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.api.ApiChange;
import br.com.febasi.ingot.api.ApiRule;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * ING-51: {@code ingot api-diff} and {@code ingot release} on real git repositories built by
 * {@link GitFixture}, each version built by the standalone build from its tag. Assertions are on
 * the JSON entries, exit codes, the tags git holds and their messages.
 */
class ReleaseCommandTest {
    @TempDir
    Path tmp;

    private GitFixture repo;
    private Path home;

    /** A command's result. */
    private record Run(int code, String out, String err) {}

    private static final String GREETER = """
            package lib;
            public class Greeter {
                public String greet(String name) { return "hello " + name; }
                public static final int VERSION = 1;
            }
            """;

    @BeforeEach
    void library() {
        home = tmp.resolve("home");
        repo = GitFixture.create(tmp.resolve("lib"));
        repo.git("config", "user.name", "Ingot Test");
        repo.git("config", "user.email", "test@example.invalid");
        repo.git("config", "tag.gpgSign", "false");
        repo.manifest(GitFixture.packageManifest("lib"));
        repo.file("src/main/java/lib/Greeter.java", GREETER);
        repo.file(".gitignore", "build/\n");
        repo.commit("v1.0.0");
        repo.annotatedTag("v1.0.0");
    }

    private Run run(Path dir, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        GitRunner git = new GitRunner();
        ReleaseCommand command = new ReleaseCommand(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), Map.of(), home, dir,
                d -> new Workspace(d, new GitSource(home, git, w -> {}), Parallel.jobs(2)), git);
        int code = command.applyAsInt(List.of(args));
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private Run run(String... args) {
        return run(repo.directory(), args);
    }

    private void greeter(String body) {
        repo.file("src/main/java/lib/Greeter.java", "package lib;\npublic class Greeter {\n" + body + "\n}\n");
    }

    private static JsonNode valid(String json) throws Exception {
        JsonNode doc = new ObjectMapper().readTree(json);
        Path schema = Path.of(System.getProperty("ingot.schemas"), "ingot.api-diff-1.schema.json");
        assertEquals(List.of(), SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(schema)).validate(doc));
        return doc;
    }

    /** The entries as {@code level rule subject}. */
    private static List<String> entries(JsonNode doc) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : doc.get("changes")) {
            String member = c.get("member").isNull() ? "" : "#" + c.get("member").asString();
            out.add(c.get("level").asString() + " " + c.get("rule").asString() + " " + c.get("type").asString() + member);
        }
        return out;
    }

    private String tagMessage(String tag) {
        return repo.git("tag", "-l", "--format=%(contents)", tag);
    }

    private boolean tagExists(String tag) {
        return !repo.git("tag", "-l", tag).isBlank();
    }

    // ingot api-diff -------------------------------------------------------------------------------

    @Test
    void theDiffOfTwoTagsIsExactForEachLevel() throws Exception {
        greeter("""
                    public String greet(String name) { return "hi " + name; }
                    public static final int VERSION = 1;""");
        repo.commit("body only");
        repo.annotatedTag("v1.0.1");
        greeter("""
                    public String greet(String name) { return "hi " + name; }
                    public String wave() { return "o/"; }
                    public static final int VERSION = 1;""");
        repo.commit("add wave");
        repo.annotatedTag("v1.1.0");
        greeter("""
                    public String wave() { return "o/"; }
                    public static final int VERSION = 2;""");
        repo.commit("drop greet");
        repo.annotatedTag("v2.0.0");

        JsonNode patch = valid(run("api-diff", "v1.0.0", "v1.0.1", "--json").out());
        assertEquals("patch", patch.get("required").asString());
        assertEquals(List.of(), entries(patch));

        JsonNode minor = valid(run("api-diff", "v1.0.1", "v1.1.0", "--json").out());
        assertEquals("minor", minor.get("required").asString());
        assertEquals(List.of("minor method-added lib.Greeter#wave()"), entries(minor));
        assertEquals(repo.git("rev-parse", "v1.1.0^{commit}").strip(), minor.get("to").get("commit").asString());

        // A version resolves to the package's tag.
        JsonNode major = valid(run("api-diff", "1.1.0", "2.0.0", "--json").out());
        assertEquals("v1.1.0", major.get("from").get("ref").asString());
        assertEquals("major", major.get("required").asString());
        assertEquals(List.of("major constant-value-changed lib.Greeter#VERSION", "major method-removed lib.Greeter#greet(java.lang.String)"),
                entries(major));
        assertEquals(2, major.get("counts").get("major").asInt());
    }

    @Test
    void theTextDiffNamesEveryEntryAndTheRequiredLevel() {
        greeter("public static final int VERSION = 1;");
        repo.commit("drop greet");
        Run r = run("api-diff", "v1.0.0", "HEAD");
        assertEquals(0, r.code(), r.err());
        List<String> lines = r.out().lines().toList();
        assertTrue(lines.getFirst().startsWith("api-diff v1.0.0 ("), r.out());
        assertTrue(lines.getFirst().endsWith(": major required (1 major, 0 minor)"), r.out());
        assertEquals("  major  method-removed              lib.Greeter#greet(java.lang.String): returned java.lang.String", lines.get(1));
        assertEquals(2, lines.size());
    }

    @Test
    void jarsBuiltElsewhereCanBeCompared() throws Exception {
        assertEquals("patch", valid(run("api-diff", "v1.0.0", "HEAD", "--json").out()).get("required").asString(), "HEAD is v1.0.0");
        StandaloneBuild b = new StandaloneBuild(new Workspace(repo.directory(), new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2)),
                home, Map.of(), new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        Path jar = b.build(StandaloneBuild.Options.DEFAULT).jars().getFirst();
        Path old = Files.copy(jar, tmp.resolve("old.jar"));
        greeter("public static final int VERSION = 1;");
        Path jar2 = b.build(StandaloneBuild.Options.DEFAULT).jars().getFirst();
        // Outside a repository, both sides must be classes.
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        JsonNode doc = valid(run(outside, "api-diff", old.toString(), jar2.toString(), "--json").out());
        assertTrue(doc.get("subdir").isNull());
        assertTrue(doc.get("from").get("commit").isNull());
        assertEquals(List.of("major method-removed lib.Greeter#greet(java.lang.String)"), entries(doc));
    }

    @Test
    void everyRuleIdIsAcceptedByTheSchema() throws Exception {
        List<Object> changes = new ArrayList<>();
        for (ApiRule rule : ApiRule.values()) {
            changes.add(new ApiChange(rule, "lib.T", null, rule.description()).json());
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.api-diff/1");
        doc.put("subdir", "");
        Map<String, Object> side = new LinkedHashMap<>();
        side.put("ref", "v1.0.0");
        side.put("commit", null);
        side.put("types", 1);
        doc.put("from", side);
        doc.put("to", side);
        doc.put("required", "major");
        doc.put("counts", Map.of("major", 1, "minor", 1));
        doc.put("changes", changes);
        valid(Json.write(doc));
    }

    // ingot release --------------------------------------------------------------------------------

    @Test
    void removingAPublicMethodMakesAMinorReleaseFailAndNamesIt() {
        greeter("public static final int VERSION = 1;\npublic void extra() {}");
        repo.commit("drop greet, add extra");
        Run r = run("release", "minor", "--yes");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("refused: a minor release of lib after v1.0.0, but the API diff requires major"
                + " (lib.Greeter#greet(java.lang.String))"), r.err());
        assertFalse(tagExists("v1.1.0"));
        assertFalse(tagExists("v2.0.0"));
    }

    @Test
    void anOverrideIsRecordedInTheTagMessage() {
        greeter("public static final int VERSION = 1;");
        repo.commit("drop greet");
        Run r = run("release", "minor", "--override", "greet was never documented", "--yes");
        assertEquals(0, r.code(), r.err());
        assertTrue(tagExists("v1.1.0"));
        String message = tagMessage("v1.1.0");
        assertTrue(message.contains("Override: released as minor although the API diff requires major.\nReason: greet was never documented"),
                message);
        assertTrue(message.contains("major  method-removed              lib.Greeter#greet(java.lang.String)"), message);
        assertEquals("tag", repo.git("cat-file", "-t", "v1.1.0").strip(), "an annotated tag");
        assertTrue(r.out().contains("push it with: git push origin v1.1.0"), r.out());
    }

    @Test
    void theNextVersionIsComputedAndADryRunCreatesNoTag() {
        greeter("""
                    public String greet(String name) { return "hi " + name; }
                    public String wave() { return "o/"; }
                    public static final int VERSION = 1;""");
        repo.commit("add wave");
        Run dry = run("release");
        assertEquals(0, dry.code(), dry.err());
        assertTrue(dry.out().contains("next version: v1.1.0 (minor)"), dry.out());
        assertTrue(dry.out().contains("dry run: no tag created"), dry.out());
        assertFalse(tagExists("v1.1.0"));

        // A higher level than required is allowed; an override is not, since nothing needs one.
        assertEquals(2, run("release", "major", "--override", "why not").code());
        Run tagged = run("release", "--tag");
        assertEquals(0, tagged.code(), tagged.err());
        assertTrue(tagExists("v1.1.0"));
        assertTrue(tagMessage("v1.1.0").startsWith("lib 1.1.0\n\nAPI diff against v1.0.0"), tagMessage("v1.1.0"));
        assertEquals(1, run("release").code(), "HEAD is released already");

        greeter("""
                    public String greet(String name) { return "hey " + name; }
                    public String wave() { return "o/"; }
                    public static final int VERSION = 1;""");
        repo.commit("body only");
        Run patch = run("release", "--yes");
        assertEquals(0, patch.code(), patch.err());
        assertTrue(patch.out().contains("no API change (patch)"), patch.out());
        assertTrue(tagExists("v1.1.1"));
    }

    @Test
    void aDirtyTreeIsRefused() throws Exception {
        greeter("public static final int VERSION = 1;");
        Run r = run("release", "--yes");
        assertEquals(1, r.code());
        assertTrue(r.err().contains("uncommitted changes (M src/main/java/lib/Greeter.java)"), r.err());
        repo.commit("drop greet");
        Files.writeString(repo.directory().resolve("notes.txt"), "untracked");
        assertEquals(1, run("release", "major").code(), "an untracked file is a change too");
    }

    @Test
    void theFirstReleaseHasNothingToCompare() {
        GitFixture fresh = GitFixture.create(tmp.resolve("fresh"));
        fresh.manifest(GitFixture.packageManifest("fresh"));
        fresh.file("src/main/java/fresh/A.java", "package fresh;\npublic class A {}\n");
        fresh.commit("first");
        Run r = run(fresh.directory(), "release");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().contains("first release of fresh"), r.out());
        assertTrue(r.out().contains("next version: v0.1.0 (minor)"), r.out());
    }

    @Test
    void usageErrors() {
        assertEquals(2, run("release", "huge").code());
        assertEquals(2, run("release", "--override", "x").code(), "an override needs an explicit level");
        assertEquals(2, run("release", "--sign").code(), "a dry run signs nothing");
        assertEquals(2, run("api-diff", "v1.0.0").code());
        assertEquals(2, run("api-diff", "v1.0.0", "HEAD", "--frobnicate").code());
        assertEquals(1, run("api-diff", "v1.0.0", "no-such-ref").code());
    }

    // Subdirectory packages and workspace members (ADR-0016) ---------------------------------------

    @Test
    void aPackageInASubdirectoryUsesItsTagPrefix() {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        mono.git("config", "user.name", "Ingot Test");
        mono.git("config", "user.email", "test@example.invalid");
        mono.manifest("""
                [package]
                name = "mono"

                [workspace]
                repository = "example.com/acme/mono"
                members = ["lib", "app"]
                """);
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib"));
        mono.file("lib/src/main/java/lib/Greeter.java", GREETER);
        mono.file("app/ingot.toml", GitFixture.packageManifest("app", "\"example.com/acme/mono/lib\" = { version = \"1.0.0\", path = \"lib\" }"));
        mono.file("app/src/main/java/app/App.java", "package app;\npublic class App { public String go() { return new lib.Greeter().greet(\"x\"); } }\n");
        mono.commit("both");
        mono.annotatedTag("lib/v1.0.0");
        mono.annotatedTag("app/v1.0.0");
        mono.annotatedTag("v7.0.0");
        mono.file("lib/src/main/java/lib/Greeter.java", GREETER.replace("public static final", "public String wave() { return \"o/\"; }\n    public static final"));
        mono.file("app/src/main/java/app/App.java", "package app;\npublic class App { public String go() { return \"y\"; } }\n");
        mono.commit("lib gains wave, app changes a body");

        Run lib = run(mono.directory(), "release", "--member", "lib");
        assertEquals(0, lib.code(), lib.err());
        assertTrue(lib.out().contains("api-diff lib/v1.0.0 ("), lib.out());
        assertTrue(lib.out().contains("next version: lib/v1.1.0 (minor)"), lib.out());

        Run app = run(mono.directory(), "release", "--member", "app", "--yes");
        assertEquals(0, app.code(), app.err());
        assertTrue(mono.git("tag", "-l", "app/v1.0.1").contains("app/v1.0.1"), app.out());

        Run diff = run(mono.directory(), "api-diff", "--member", "lib", "1.0.0", "HEAD", "--json");
        assertEquals(0, diff.code(), diff.err());
        assertTrue(diff.out().contains("\"subdir\": \"lib\""), diff.out());
        assertTrue(diff.out().contains("\"ref\": \"lib/v1.0.0\""), diff.out());
    }
}
