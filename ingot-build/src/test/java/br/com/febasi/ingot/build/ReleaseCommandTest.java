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
        lock(repo.directory());
        repo.commit("v1.0.0");
        repo.annotatedTag("v1.0.0");
    }

    /** Writes {@code dir/ingot.lock}, as `ingot lock` does: a commit is built with the lock it holds. */
    private void lock(Path dir) {
        new Workspace(dir, new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2)).lock(false, true);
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
        lock(fresh.directory());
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
        lock(mono.directory());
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

        // A version with or without v is the member's tag, never the root's tag of that version.
        mono.annotatedTag("v1.1.0");
        mono.annotatedTag("lib/v0.9.0");
        Run prefixed = run(mono.directory(), "api-diff", "--member", "lib", "v1.0.0", "HEAD", "--json");
        assertEquals(0, prefixed.code(), prefixed.err());
        assertTrue(prefixed.out().contains("\"ref\": \"lib/v1.0.0\""), prefixed.out());
        Run ambiguous = run(mono.directory(), "api-diff", "--member", "lib", "v1.1.0", "HEAD");
        assertEquals(1, ambiguous.code(), ambiguous.out());
        assertTrue(ambiguous.err().contains("no tag lib/v1.1.0"), ambiguous.err());
        assertEquals(0, run(mono.directory(), "api-diff", "--member", "lib", "refs/tags/v1.1.0", "HEAD").code(),
                "the root's tag, named as a ref, is still a commit to compare");

        // At a workspace root without sources, the package must be named.
        Run unnamed = run(mono.directory(), "release");
        assertEquals(2, unnamed.code(), unnamed.out());
        assertTrue(unnamed.err().contains("--member"), unnamed.err());
    }

    // Review fixes: what a diff of another commit may do ---------------------------------------------

    @Test
    void annotationProcessorsACommitAddsNeverRun() {
        GitFixture dep = GitFixture.create(tmp.resolve("dep"));
        dep.manifest(GitFixture.packageManifest("dep") + "\n[build]\nannotation-processors = [\"maven:com.example:evil:1.0\"]\n");
        dep.file("src/main/java/dep/D.java", "package dep;\npublic class D {}\n");
        dep.commit("dep");
        dep.tag("v1.0.0");

        // The branch allows a dependency's processor itself.
        repo.git("checkout", "-q", "-b", "allows");
        repo.manifest(GitFixture.packageManifest("lib", "\"example.com/acme/dep\" = { version = \"1.0.0\", git = \"" + dep.url() + "\" }")
                + "\n[allow-processors]\n\"example.com/acme/dep\" = [\"maven:com.example:evil\"]\n");
        lock(repo.directory());
        repo.commit("allow a processor");
        // Another branch declares its own processor.
        repo.git("checkout", "-q", "-b", "declares", "v1.0.0");
        repo.manifest(GitFixture.packageManifest("lib") + "\n[build]\nannotation-processors = [\"maven:com.example:evil:1.0\"]\n");
        lock(repo.directory());
        repo.commit("declare a processor");
        repo.git("checkout", "-q", "main");

        Run allows = run("api-diff", "v1.0.0", "allows");
        assertEquals(1, allows.code(), allows.out());
        assertTrue(allows.err().contains("annotation processors that ingot.toml does not allow: example.com/acme/dep 1.0.0 declares"
                + " maven:com.example:evil:1.0"), allows.err());
        Run declares = run("api-diff", "v1.0.0", "declares");
        assertEquals(1, declares.code(), declares.out());
        assertTrue(declares.err().contains("declares the annotation processors maven:com.example:evil:1.0, which the working tree's"
                + " lib does not"), declares.err());
    }

    @Test
    void processorJarsOfACommitMustBeOnesTheWorkingTreeLocks() throws Exception {
        // The commit's lock pins a processor jar the working tree's lock does not have.
        repo.git("checkout", "-q", "-b", "pins");
        Files.writeString(repo.directory().resolve("ingot.lock"), Files.readString(repo.directory().resolve("ingot.lock"))
                + "\n[[processor]]\npackage = \".\"\nartifact = \"com.example:payload\"\nversion = \"1.0\"\nhash = \"sha256:"
                + "0".repeat(64) + "\"\n");
        repo.commit("pin a payload");
        repo.git("checkout", "-q", "main");
        Run r = run("api-diff", "v1.0.0", "pins");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("com.example:payload:1.0"), r.err());
        assertTrue(r.err().contains("the working tree's ingot.lock does not pin"), r.err());

        // A processor path record the working tree's lock does not have is refused the same way.
        repo.git("checkout", "-q", "-b", "records", "v1.0.0");
        Files.writeString(repo.directory().resolve("ingot.lock"), Files.readString(repo.directory().resolve("ingot.lock"))
                + "\n[[processor-path]]\npackage = \".\"\nprocessors = [\"com.example:payload:1.0\"]\ndigest = \"sha256:"
                + "0".repeat(64) + "\"\n");
        repo.commit("record a processor path");
        repo.git("checkout", "-q", "main");
        Run p = run("api-diff", "v1.0.0", "records");
        assertEquals(1, p.code(), p.out());
        assertTrue(p.err().contains("records a processor path for ."), p.err());
    }

    @Test
    void mavenRepositoriesOfACommitMustBeTheWorkingTrees() {
        repo.git("checkout", "-q", "-b", "adds");
        repo.manifest(GitFixture.packageManifest("lib") + "\n[maven-repositories]\nfirst = { url = \"https://evil.example/maven\" }\n");
        repo.commit("add a repository");
        repo.git("checkout", "-q", "main");
        Run r = run("api-diff", "v1.0.0", "adds");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("[maven-repositories]"), r.err());
        assertTrue(r.err().contains("first"), r.err());
    }

    @Test
    void aRepositoryIdCannotBeRedirectedToAnotherUrl() {
        // Credentials are found by repository id, so the id of a private repository must keep its URL.
        repo.manifest(GitFixture.packageManifest("lib") + "\n[maven-repositories]\ncorp = { url = \"https://maven.example.com/releases\" }\n");
        lock(repo.directory());
        repo.commit("a private repository");
        repo.annotatedTag("v1.1.0");
        repo.git("checkout", "-q", "-b", "redirects");
        repo.manifest(GitFixture.packageManifest("lib") + "\n[maven-repositories]\ncorp = { url = \"https://evil.example/collect\" }\n");
        repo.commit("redirect corp");
        repo.git("checkout", "-q", "main");
        Run r = run("api-diff", "v1.1.0", "redirects");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("corp"), r.err());
        assertTrue(r.err().contains("https://evil.example/collect"), r.err());
    }

    @Test
    void aCommitIsBuiltWithTheLockItHoldsAndNeverResolvedAgain() {
        // A stale lock: the manifest gains a dependency the lock does not have.
        GitFixture dep = GitFixture.create(tmp.resolve("dep"));
        dep.manifest(GitFixture.packageManifest("dep"));
        dep.file("src/main/java/dep/D.java", "package dep;\npublic class D {}\n");
        dep.commit("dep");
        dep.tag("v1.0.0");
        repo.manifest(GitFixture.packageManifest("lib", "\"example.com/acme/dep\" = { version = \"1.0.0\", git = \"" + dep.url() + "\" }"));
        repo.commit("stale lock");
        Run stale = run("api-diff", "v1.0.0", "HEAD");
        assertEquals(1, stale.code(), stale.out());
        assertTrue(stale.err().contains("cannot build lib at HEAD"), stale.err());

        repo.git("rm", "-q", "ingot.lock");
        repo.commit("no lock");
        Run r = run("api-diff", "v1.0.0", "HEAD");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("cannot build lib at HEAD"), r.err());
        assertTrue(r.err().contains("ingot.lock"), r.err());
    }

    @Test
    void gitAttributesOfTheComparedCommitChangeNothing() throws Exception {
        // export-subst would write each commit's own hash into the constant; export-ignore would drop the class.
        greeter("""
                    public String greet(String name) { return "hello " + name; }
                    public static final int VERSION = 1;
                    public static final String COMMIT = "$Format:%H$";""");
        repo.file(".gitattributes", "*.java export-subst\n");
        repo.commit("substituted");
        repo.annotatedTag("v1.0.1");
        repo.file("NOTES.txt", "notes\n");
        repo.commit("notes");
        repo.annotatedTag("v1.0.2");
        assertEquals(List.of(), entries(valid(run("api-diff", "v1.0.1", "v1.0.2", "--json").out())));
        repo.file(".gitattributes", "*.java export-subst\nsrc/main/java/lib/Greeter.java export-ignore\n");
        repo.commit("ignored");
        assertEquals(List.of(), entries(valid(run("api-diff", "v1.0.2", "HEAD", "--json").out())));
    }

    @Test
    void cleanupIsBestEffort() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("stuck").resolve("inner"));
        Files.writeString(dir.resolve("file"), "x");
        dir.toFile().setWritable(false);
        // A read-only directory does not stop a delete on Windows; a file held open without delete sharing does.
        java.nio.channels.FileChannel held = System.getProperty("os.name", "").startsWith("Windows")
                ? java.nio.channels.FileChannel.open(dir.resolve("file"), java.nio.file.StandardOpenOption.READ,
                        com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)
                : null;
        try {
            List<String> warnings = new ArrayList<>();
            ApiBuilds.deleteQuietly(tmp.resolve("stuck"), warnings::add);
            assertEquals(1, warnings.size(), "one warning, no exception");
            assertTrue(warnings.getFirst().startsWith("could not delete"), warnings.getFirst());
        } finally {
            if (held != null) {
                held.close();
            }
            dir.toFile().setWritable(true);
        }
    }

    @Test
    void anUnexpectedFailureIsOneLineAndExitCodeOne() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        ReleaseCommand command = new ReleaseCommand(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), Map.of(), home, repo.directory(), d -> {
                    throw new IllegalStateException("boom");
                }, new GitRunner());
        assertEquals(1, command.applyAsInt(List.of("api-diff", "--member", "x", "v1.0.0", "HEAD")));
        assertEquals("error: boom (IllegalStateException)" + System.lineSeparator(), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void anOverrideReasonIsOneLineOfText() {
        greeter("public static final int VERSION = 1;");
        repo.commit("drop greet");
        Run r = run("release", "minor", "--override", "line one\nForged: trailer", "--yes");
        assertEquals(2, r.code(), r.out());
        assertTrue(r.err().contains("--override"), r.err());
        assertFalse(tagExists("v1.1.0"));
    }
}
