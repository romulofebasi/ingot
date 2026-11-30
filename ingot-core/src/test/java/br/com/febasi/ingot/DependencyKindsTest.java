package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.resolve.Classpaths;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-42 (ADR-0017) end to end over real git repositories: kinds of dependencies in
 * {@code ingot.toml} are resolved and locked like any dependency, reach the model, and decide
 * the class paths; older manifests and locks keep their meaning.
 */
class DependencyKindsTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String API = "example.com/acme/api";
    private static final String BINDING = "example.com/acme/binding";
    private static final String PLUGIN = "example.com/acme/plugin";
    private static final String EXTRA = "example.com/acme/extra";
    private static final String SHARED = "example.com/acme/shared";

    @TempDir
    Path tmp;

    private final Map<String, GitFixture> repos = new java.util.HashMap<>();
    private Path app;

    private GitFixture repo(String path, String... deps) {
        GitFixture f = repos.computeIfAbsent(path, p -> GitFixture.create(tmp.resolve(p.substring(p.lastIndexOf('/') + 1))));
        f.manifest(GitFixture.packageManifest(path.substring(path.lastIndexOf('/') + 1), deps));
        return f;
    }

    private String dep(String path, String version, String extra) {
        return "\"" + path + "\" = { version = \"" + version + "\", git = \"" + repos.get(path).url() + "\"" + extra + " }";
    }

    /**
     * lib requires api (compile-only), binding (runtime-only), plugin (optional) and shared
     * 1.5.0 (compile-only); plugin requires extra. The root requires lib and shared 1.0.0.
     */
    @BeforeEach
    void graph() throws Exception {
        for (String p : List.of(API, BINDING, EXTRA)) {
            repo(p).commit(p);
            repos.get(p).tag("v1.0.0");
        }
        GitFixture shared = repo(SHARED);
        shared.commit("1.0.0");
        shared.tag("v1.0.0");
        shared.file("CHANGES", "1.5.0\n");
        shared.commit("1.5.0");
        shared.tag("v1.5.0");
        repo(PLUGIN, dep(EXTRA, "1.0.0", "")).commit("plugin");
        repos.get(PLUGIN).tag("v1.0.0");
        repo(LIB, dep(API, "1.0.0", ", kind = \"compile-only\""), dep(BINDING, "1.0.0", ", kind = \"runtime-only\""),
                dep(PLUGIN, "1.0.0", ", optional = true"), dep(SHARED, "1.5.0", ", kind = \"compile-only\""),
                "\"maven:jakarta.servlet:jakarta.servlet-api\" = { version = \"6.1.0\", kind = \"compile-only\" }").commit("lib");
        repos.get(LIB).tag("v1.0.0");

        app = tmp.resolve("app");
        Files.createDirectories(app);
        writeApp(dep(LIB, "1.0.0", "") + "\n" + dep(SHARED, "1.0.0", "") + "\n");
    }

    private void writeApp(String deps) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + deps);
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), new GitRunner(), w -> {}));
    }

    @Test
    void everyKindIsResolvedAndLockedAndTakesPartInSelection() throws Exception {
        workspace().lock(false, true);

        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(API, BINDING, EXTRA, LIB, PLUGIN, SHARED), lock.entries().stream().map(LockEntry::path).toList(),
                "compile-only, runtime-only and optional dependencies, and what they require, are locked");
        assertEquals("1.5.0", lock.find(SHARED).orElseThrow().version(), "lib's compile-only requirement raises the root's 1.0.0");
        assertFalse(Files.readString(app.resolve("ingot.lock")).contains("kind"), "the lock records no kinds");
    }

    @Test
    void aCompileOnlyOrOptionalDependencyIsNotOnTheConsumersRuntimeClassPath() {
        Workspace.LockResult r = workspace().lock(false, true);
        Classpaths c = new Classpaths(r.resolution());

        assertEquals(List.of(API, EXTRA, PLUGIN, SHARED), c.compile(LIB).packages(), "lib compiles against them");
        assertEquals(List.of("jakarta.servlet:jakarta.servlet-api"), c.compile(LIB).maven().stream().map(m -> m.coordinate()).toList());
        assertEquals(List.of(BINDING, LIB, SHARED), c.rootRuntime().packages(),
                "the root runs with lib, its runtime-only binding and its own shared; api, plugin and extra are absent");
        assertEquals(List.of(LIB, SHARED), c.rootCompile().packages());
        assertEquals(List.of(), c.rootRuntime().maven());
    }

    @Test
    void theModelCarriesTheKindOfEveryEdgeThatIsNotCompile() throws Exception {
        workspace().lock(false, true);
        Map<String, Object> model = workspace().model(true);
        ModelSchemaCheck.assertValid(model);
        JsonNode json = new ObjectMapper().readTree(Json.write(model));

        JsonNode lib = null;
        for (JsonNode p : json.get("packages")) {
            if (p.get("path").asText().equals(LIB)) {
                lib = p;
            }
        }
        assertEquals(List.of(API, BINDING, PLUGIN, SHARED), new ObjectMapper().convertValue(lib.get("dependencies"), List.class));
        JsonNode kinds = lib.get("dependencyKinds");
        assertEquals("compile-only", kinds.get(API).get("kind").asText());
        assertEquals("runtime-only", kinds.get(BINDING).get("kind").asText());
        assertTrue(kinds.get(PLUGIN).get("optional").asBoolean());
        assertNull(kinds.get(PLUGIN).get("kind"), "optional is a compile dependency; compile is not written");
        JsonNode servlet = lib.get("maven").get(0);
        assertEquals("compile-only", servlet.get("kind").asText());
        assertNull(servlet.get("optional"));
        assertNull(json.get("root").get("dependencyKinds"), "without kinds the root is written as before");
        for (JsonNode p : json.get("packages")) {
            if (!p.get("path").asText().equals(LIB)) {
                assertNull(p.get("dependencyKinds"), p.toString());
            }
        }
    }

    @Test
    void kindsAreNotInputsOfResolutionSoChangingOneKeepsTheLock() throws Exception {
        workspace().lock(false, true);
        String before = Files.readString(app.resolve("ingot.lock"));

        writeApp(dep(LIB, "1.0.0", ", kind = \"runtime-only\"") + "\n" + dep(SHARED, "1.0.0", ", kind = \"compile\", optional = true") + "\n");
        Workspace.LockResult r = workspace().lock(true, false);

        assertFalse(r.changed());
        assertTrue(r.offline(), "the lock fast path still answers: kinds do not change the build list");
        assertEquals(before, Files.readString(app.resolve("ingot.lock")));
    }
}
