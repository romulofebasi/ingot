package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** End to end over real git repositories: resolve, lock, verify, fetch and model. */
class WorkspaceTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file("src/main/java/com/acme/Decimal.java", "package com.acme; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.0");
        decimal.file("NOTES.md", "fix\n");
        decimal.commit("fix");
        decimal.tag("v0.9.1");

        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }",
                "\"maven:org.slf4j:slf4j-api\" = \"2.0.16\""));
        money.commit("money");
        money.annotatedTag("v1.4.0");

        app = tmp.resolve("app");
        Files.createDirectories(app);
        writeApp("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }\n");
    }

    private void writeApp(String deps) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\nmodule = \"com.acme.billing\"\n\n[dependencies]\n"
                + deps + "\n[dev-dependencies]\n\"maven:org.junit.jupiter:junit-jupiter\" = \"5.11.4\"\n");
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), new GitRunner(), w -> {}));
    }

    @Test
    void lockRecordsTheBuildListWithCommitsAndHashes() throws Exception {
        Workspace.LockResult r = workspace().lock(false, true);
        assertTrue(r.changed());
        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(DECIMAL, MONEY), lock.entries().stream().map(LockEntry::path).toList());

        LockEntry d = lock.find(DECIMAL).orElseThrow();
        assertEquals("0.9.1", d.version(), "money raises the root's 0.9.0 minimum");
        assertEquals("v0.9.1", d.tag());
        assertEquals(decimal.git("rev-parse", "v0.9.1").strip(), d.commit());
        assertEquals(decimal.url(), d.source());
        assertTrue(d.hash().matches("sha256:[0-9a-f]{64}"), d.hash());

        LockEntry m = lock.find(MONEY).orElseThrow();
        assertEquals(money.git("rev-parse", "v1.4.0^{commit}").strip(), m.commit(), "annotated tags lock their commit");
        assertEquals(List.of(DECIMAL), m.dependencies());
    }

    @Test
    void relockingAnUnchangedResolutionIsByteIdentical() throws Exception {
        workspace().lock(false, true);
        byte[] first = Files.readAllBytes(app.resolve("ingot.lock"));
        Workspace.LockResult again = workspace().lock(false, true);
        assertFalse(again.changed());
        assertEquals(new String(first), Files.readString(app.resolve("ingot.lock")));
        assertEquals(Lockfile.parse("x", new String(first)), Lockfile.read(app).orElseThrow());
    }

    @Test
    void aMovedTagFailsAndNamesBothCommits() throws Exception {
        workspace().lock(false, true);
        String before = decimal.git("rev-parse", "v0.9.1").strip();
        decimal.file("src/main/java/com/acme/Decimal.java", "package com.acme; public class Decimal { /* backdoor */ }\n");
        String after = decimal.commit("sneaky");
        decimal.moveTag("v0.9.1");

        // The lock and the cache would answer on their own; --refresh asks the host (LockFastPathTest).
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true, true));
        assertTrue(e.getMessage().startsWith("tag v0.9.1 of " + DECIMAL + " moved: ingot.lock has commit " + before
                + ", the repository now has " + after + "."), e.getMessage());
        assertEquals(before, Lockfile.read(app).orElseThrow().find(DECIMAL).orElseThrow().commit(), "the lock is untouched");
    }

    @Test
    void lockedModeFailsWhenTheResolutionChanged() throws Exception {
        workspace().lock(false, true);
        writeApp("\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }\n");
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, true));
        assertEquals("ingot.lock is out of date: resolution changes " + DECIMAL + " 0.9.1 to 0.9.0, removes " + MONEY
                + ". Run `ingot lock` and commit the result.", e.getMessage());
    }

    @Test
    void lockedModePassesWhenUpToDateAndRequiresALock() {
        IngotException missing = assertThrows(IngotException.class, () -> workspace().lock(true, false));
        assertTrue(missing.getMessage().startsWith("there is no ingot.lock in "), missing.getMessage());
        workspace().lock(false, true);
        assertFalse(workspace().lock(true, true).changed());
    }

    @Test
    void fetchVerifiesEveryLockedHash() throws Exception {
        workspace().lock(false, true);
        assertEquals(2, workspace().fetch().size());

        Path lock = app.resolve("ingot.lock");
        String text = Files.readString(lock);
        String hash = Lockfile.read(app).orElseThrow().find(MONEY).orElseThrow().hash();
        Files.writeString(lock, text.replace(hash, "sha256:" + "0".repeat(64)));
        IngotException e = assertThrows(IngotException.class, () -> workspace().fetch());
        assertTrue(e.getMessage().startsWith("the content of " + MONEY + " at commit "), e.getMessage());
    }

    @Test
    void modelValidatesAgainstThePublishedSchema() throws Exception {
        workspace().lock(false, true);
        Map<String, Object> model = workspace().model(true);
        String json = Json.write(model);

        Path schemaFile = Path.of(System.getProperty("ingot.schemas"), "ingot.model-1.schema.json");
        JsonSchema schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                .getSchema(Files.readString(schemaFile));
        ObjectMapper mapper = new ObjectMapper();
        JsonNode node = mapper.readTree(json);
        Set<ValidationMessage> errors = schema.validate(node);
        assertEquals(Set.of(), errors, json);

        JsonNode money = node.get("packages").get(1);
        assertEquals(MONEY, money.get("path").asText());
        assertTrue(Files.isDirectory(Path.of(money.get("directory").asText())));
        assertEquals("org.slf4j:slf4j-api", money.get("maven").get(0).get("coordinate").asText());
        assertEquals("test", node.get("root").get("maven").get(0).get("scope").asText());
    }

    @Test
    void modelWithoutFetchHasNoDirectoriesButKeepsLockedHashes() throws Exception {
        workspace().lock(false, true);
        Map<String, Object> model = workspace().model(false);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) ((List<Object>) model.get("packages")).getFirst();
        assertNull(first.get("directory"));
        assertEquals(Lockfile.read(app).orElseThrow().find(DECIMAL).orElseThrow().hash(), first.get("hash"));
    }
}
