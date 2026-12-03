package br.com.febasi.ingot.resolve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-48: {@code ingot why} and {@code ingot why-not} on real git graphs. Assertions read the
 * explanation's JSON structure, the same one the CLI prints.
 */
class ExplanationTest {
    private static final String A = "example.com/acme/a";
    private static final String B = "example.com/acme/b";
    private static final String C = "example.com/acme/c";
    private static final String X = "example.com/acme/x";

    @TempDir
    Path tmp;

    private final Map<String, GitFixture> repos = new HashMap<>();
    private final Map<String, String> commits = new HashMap<>();
    private CountingGit git;
    private Path app;

    @BeforeEach
    void setUp() throws IOException {
        git = CountingGit.create(tmp.resolve("bin"));
        app = tmp.resolve("app");
        Files.createDirectories(app);
    }

    private GitFixture repo(String path) {
        return repos.computeIfAbsent(path, p -> GitFixture.create(tmp.resolve("repos").resolve(p.substring(p.lastIndexOf('/') + 1))));
    }

    private String url(String path) {
        return repo(path).url();
    }

    private String dep(String path, String version) {
        return "\"" + path + "\" = { version = \"" + version + "\", git = \"" + url(path) + "\" }";
    }

    /** Tags {@code path} at {@code version} with a manifest of {@code lines}. */
    private void release(String path, String version, String... lines) {
        GitFixture f = repo(path);
        f.manifest(GitFixture.packageManifest(path.substring(path.lastIndexOf('/') + 1), lines));
        f.file("VERSION", version + "\n");
        commits.put(path + "@" + version, f.commit(path + " " + version));
        f.tag("v" + version);
    }

    private void root(String text) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), text);
    }

    private Workspace workspace(Path dir) {
        return new Workspace(dir, new GitSource(tmp.resolve("home"), git.runner(), w -> {}), Parallel.jobs(4));
    }

    private Explanation explain() {
        workspace(app).lock(false, true);
        git.reset();
        Explanation e = workspace(app).explain(false);
        assertEquals(List.of(), git.networkCalls(), "why reads the lock and the mirrors only");
        return e;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        return (List<Map<String, Object>>) o;
    }

    /** A diamond: a and b both require c; b asks for more and decides. */
    private void diamond() throws IOException {
        release(C, "1.1.0");
        release(C, "1.2.0");
        release(C, "1.3.0");
        release(A, "1.0.0", dep(C, "1.1.0"));
        release(B, "1.0.0", dep(C, "1.2.0"));
        root("[package]\nname = \"app\"\n\n[dependencies]\n" + dep(A, "1.0.0") + "\n" + dep(B, "1.0.0") + "\n");
    }

    @Test
    void theDecisiveRequirementIsTheOneThatNamesTheSelectedVersion() throws IOException {
        diamond();
        Map<String, Object> why = explain().why(C).json();
        assertEquals("ingot.why/1", why.get("schema"));
        assertEquals("selected", why.get("status"));
        assertEquals("1.2.0", why.get("version"));
        assertEquals(commits.get(C + "@1.2.0"), why.get("commit"));
        assertEquals("current", why.get("lock"));

        Map<String, Object> decisive = map(why.get("decisive"));
        assertEquals("package", decisive.get("by"));
        assertEquals(B, decisive.get("package"));
        assertEquals("1.0.0", decisive.get("version"));
        assertEquals(true, decisive.get("selected"));
        assertEquals(B + "@" + commits.get(B + "@1.0.0").substring(0, 12) + "/ingot.toml", decisive.get("file"));
        assertEquals(5, decisive.get("line"), "the line of the key in b's manifest");
        assertEquals("1.2.0", decisive.get("requirement"));
        assertEquals("compile", decisive.get("kind"));
        assertEquals("decisive", decisive.get("effect"));

        List<Map<String, Object>> chain = list(why.get("chain"));
        assertEquals(2, chain.size());
        assertEquals("root", chain.get(0).get("by"));
        assertEquals("ingot.toml", chain.get(0).get("file"));
        assertEquals(6, chain.get(0).get("line"));
        assertEquals(B, chain.get(0).get("requires"));
        assertEquals(decisive, chain.get(1));

        List<Map<String, Object>> others = list(why.get("others"));
        assertEquals(1, others.size());
        assertEquals(A, others.get(0).get("package"));
        assertEquals("1.1.0", others.get(0).get("requirement"));
        assertEquals("satisfied", others.get(0).get("effect"));
    }

    @Test
    void whenSeveralNameTheSelectedVersionTheFirstReadDecides() throws IOException {
        diamond();
        root("[package]\nname = \"app\"\n\n[dependencies]\n" + dep(A, "1.0.0") + "\n" + dep(B, "1.0.0") + "\n" + dep(C, "1.2.0") + "\n");
        Map<String, Object> why = explain().why(C).json();
        assertEquals("root", map(why.get("decisive")).get("by"), "the root's requirement is read before b's, and its chain is shorter");
        assertEquals(1, list(why.get("chain")).size());
        assertEquals(List.of("1.1.0", "1.2.0"), list(why.get("others")).stream().map(r -> r.get("requirement")).toList());
    }

    @Test
    void whyNotClassifiesBelowAboveMajorPreReleaseAndMissingTags() throws IOException {
        diamond();
        release(C, "1.4.0-rc.1");
        release(C, "2.0.0");
        Workspace w = workspace(app);
        w.lock(false, true);
        Explanation e = w.explain(false);
        ResolvedPackage c = e.resolution().find(C).orElseThrow();

        Map<String, Object> below = whyNot(w, e, c, "1.1.0");
        assertEquals("below", below.get("reason"));
        assertEquals("1.2.0", below.get("selected"));
        assertEquals(List.of(B), list(below.get("blocking")).stream().map(r -> r.get("package")).toList(),
                "only the requirements above 1.1.0 block it");
        assertEquals(false, below.get("direct"));

        Map<String, Object> above = whyNot(w, e, c, "1.3.0");
        assertEquals("above", above.get("reason"));
        assertEquals(List.of(), above.get("blocking"));
        assertEquals("present", map(above.get("tag")).get("state"));

        Map<String, Object> major = whyNot(w, e, c, "2.0.0");
        assertEquals("major", major.get("reason"));
        assertEquals(List.of(B, A), list(major.get("blocking")).stream().map(r -> r.get("package")).toList(),
                "every requirement names major 1, the decisive one first");

        assertEquals("prerelease", whyNot(w, e, c, "1.4.0-rc.1").get("reason"));
        assertEquals("selected", whyNot(w, e, c, "1.2.0").get("reason"));

        Map<String, Object> missing = whyNot(w, e, c, "1.9.0");
        assertEquals("no-tag", missing.get("reason"));
        assertEquals("absent", map(missing.get("tag")).get("state"));
        assertEquals("v1.9.0", map(missing.get("tag")).get("name"));

        Map<String, Object> absent = e.whyNot(X, Version.parse("1.0.0"), null).json();
        assertEquals("absent", absent.get("reason"));
        assertNull(absent.get("selected"));
        assertEquals("absent", e.why(X).status().key());
    }

    private static Map<String, Object> whyNot(Workspace w, Explanation e, ResolvedPackage p, String version) {
        Version v = Version.parse(version);
        return e.whyNot(p.path(), v, w.tag(p.ref(), v, false)).json();
    }

    @Test
    void aSupersededVersionStillDecidesAndItsChainSaysSo() throws IOException {
        release(C, "1.1.0");
        release(C, "1.2.0");
        release(A, "1.0.0", dep(C, "1.2.0"));
        release(A, "1.1.0", dep(C, "1.1.0"));
        release(X, "1.0.0", dep(A, "1.1.0"));
        root("[package]\nname = \"app\"\n\n[dependencies]\n" + dep(A, "1.0.0") + "\n" + dep(X, "1.0.0") + "\n");
        Map<String, Object> why = explain().why(C).json();
        assertEquals("1.2.0", why.get("version"));
        List<Map<String, Object>> chain = list(why.get("chain"));
        assertEquals(List.of("root", "package"), chain.stream().map(r -> r.get("by")).toList());
        assertEquals("1.0.0", chain.get(0).get("requirement"));
        assertEquals(A, chain.get(1).get("package"));
        assertEquals("1.0.0", chain.get(1).get("version"));
        assertEquals(false, chain.get(1).get("selected"), "a 1.0.0 was superseded by 1.1.0, but MVS counts its requirements");
        assertEquals("1.1.0", list(why.get("others")).get(0).get("requirement"));
    }

    @Test
    void aRootRevPinOverridesEveryOtherRequirement() throws IOException {
        diamond();
        String pin = commits.get(C + "@1.1.0");
        root("[package]\nname = \"app\"\n\n[dependencies]\n" + dep(A, "1.0.0") + "\n" + dep(B, "1.0.0") + "\n"
                + "\"" + C + "\" = { rev = \"" + pin + "\", git = \"" + url(C) + "\" }\n");
        Workspace w = workspace(app);
        w.lock(false, true);
        Explanation e = w.explain(false);
        Map<String, Object> why = e.why(C).json();
        assertEquals("pinned", why.get("status"));
        assertEquals("rev", why.get("version"));
        assertEquals(pin, why.get("commit"));
        assertEquals("pin", map(why.get("decisive")).get("effect"));
        assertEquals("rev " + pin, map(why.get("decisive")).get("requirement"));
        assertEquals(List.of("overridden", "overridden"), list(why.get("others")).stream().map(r -> r.get("effect")).toList());

        Map<String, Object> whyNot = e.whyNot(C, Version.parse("1.2.0"), null).json();
        assertEquals("pinned", whyNot.get("reason"));
        assertEquals(1, list(whyNot.get("blocking")).size());
        assertEquals(true, whyNot.get("direct"));
    }

    @Test
    void requirementsOfARevPinnedPackageChainThroughThePin() throws IOException {
        release(C, "1.0.0");
        release(A, "1.0.0", dep(C, "1.0.0"));
        String pin = commits.get(A + "@1.0.0");
        root("[package]\nname = \"app\"\n\n[dependencies]\n\"" + A + "\" = { rev = \"" + pin + "\", git = \"" + url(A) + "\" }\n");
        List<Map<String, Object>> chain = list(explain().why(C).json().get("chain"));
        assertEquals(2, chain.size());
        assertEquals("pin", chain.get(0).get("effect"));
        assertEquals("rev", chain.get(1).get("version"));
        assertEquals("decisive", chain.get(1).get("effect"));
    }

    @Test
    void kindsAndDevDependenciesAreReported() throws IOException {
        release(C, "1.0.0");
        release(C, "1.1.0");
        release(A, "1.0.0", "\"" + C + "\" = { version = \"1.0.0\", git = \"" + url(C) + "\", kind = \"runtime-only\" }");
        root("[package]\nname = \"app\"\n\n[dependencies]\n" + dep(A, "1.0.0") + "\n\n[dev-dependencies]\n" + dep(C, "1.1.0") + "\n");
        Map<String, Object> why = explain().why(C).json();
        assertEquals("dev", map(why.get("decisive")).get("kind"));
        assertEquals(8, map(why.get("decisive")).get("line"));
        assertEquals("runtime-only", list(why.get("others")).get(0).get("kind"),
                "every kind takes part in selection (ADR-0017)");
    }

    @Test
    void aProvidedCoordinateIsExplainedByItsProvider() throws IOException {
        repo(A).manifest("[package]\nname = \"a\"\nprovides = [\"maven:com.acme:money\"]\n\n[dependencies]\n");
        commits.put(A + "@1.0.0", repo(A).commit("a"));
        repo(A).tag("v1.0.0");
        root("[package]\nname = \"app\"\n\n[dependencies]\n\"maven:com.acme:money\" = \"1.0\"\n" + dep(A, "1.0.0") + "\n");
        Explanation e = explain();
        Map<String, Object> coordinate = e.why("maven:com.acme:money").json();
        assertEquals("provided", coordinate.get("status"));
        assertEquals(A, coordinate.get("providedBy"));
        assertEquals("1.0.0", coordinate.get("version"));
        Map<String, Object> replaced = list(coordinate.get("others")).get(0);
        assertEquals("replaced", replaced.get("effect"));
        assertEquals(5, replaced.get("line"));
        assertEquals("1.0", replaced.get("requirement"));

        Map<String, Object> provider = e.why(A).json();
        Map<String, Object> replaces = list(provider.get("replaces")).get(0);
        assertEquals("com.acme:money", replaces.get("coordinate"));
        assertEquals(1, list(replaces.get("requirements")).size());

        assertEquals("absent", e.why("maven:com.acme:other").status().key());
    }

    @Test
    void workspaceMembersStateTheRootRequirements() throws IOException {
        release(C, "1.0.0");
        release(C, "1.1.0");
        String mono = "example.com/acme/mono";
        root("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"" + mono + "\"\nmembers = [\"lib\", \"app\"]\n");
        Files.createDirectories(app.resolve("lib"));
        Files.createDirectories(app.resolve("app"));
        Files.writeString(app.resolve("lib/ingot.toml"), GitFixture.packageManifest("lib", dep(C, "1.0.0")));
        Files.writeString(app.resolve("app/ingot.toml"), GitFixture.packageManifest("app",
                "\"" + mono + "/lib\" = { version = \"1.0.0\", path = \"lib\", git = \"" + url(C) + "\" }", dep(C, "1.1.0")));
        Explanation e = explain();
        Map<String, Object> decisive = map(e.why(C).json().get("decisive"));
        assertEquals("member", decisive.get("by"));
        assertEquals(mono + "/app", decisive.get("package"));
        assertEquals("app/ingot.toml", decisive.get("file"));
        assertEquals(6, decisive.get("line"));
        Map<String, Object> other = list(e.why(C).json().get("others")).get(0);
        assertEquals(mono + "/lib", other.get("package"));
        assertEquals("lib/ingot.toml", other.get("file"));

        Map<String, Object> member = e.why(mono + "/lib").json();
        assertEquals("member", member.get("status"));
        assertEquals(List.of(mono + "/app"), list(member.get("others")).stream().map(r -> r.get("package")).toList());
        assertEquals("member", e.whyNot(mono + "/lib", Version.parse("2.0.0"), null).json().get("reason"));
        assertTrue((Boolean) e.whyNot(C, Version.parse("1.2.0"), null).json().get("direct"));
    }

    @Test
    void aManifestEditedAfterTheLockIsReportedAsStale() throws IOException {
        diamond();
        workspace(app).lock(false, true);
        root("[package]\nname = \"app\"\n\n[dependencies]\n" + dep(A, "1.0.0") + "\n" + dep(B, "1.0.0") + "\n" + dep(C, "1.3.0") + "\n");
        Explanation e = workspace(app).explain(false);
        assertEquals("stale", e.why(C).json().get("lock"));
        assertEquals("1.3.0", e.why(C).version(), "the explanation is of the manifests as they are");
    }

    @Test
    void withoutAMirrorItFailsOfflineAndNamesTheWayOut() throws IOException {
        diamond();
        IngotException e = assertThrows(IngotException.class, () -> new Workspace(app,
                new GitSource(tmp.resolve("empty-home"), new GitRunner(), w -> {}), Parallel.jobs(2)).explain(false));
        assertTrue(e.getMessage().contains("--refresh"), e.getMessage());
        assertFalse(e.getMessage().isBlank());
    }
}
