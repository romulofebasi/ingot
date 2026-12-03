package br.com.febasi.ingot.lsp;

import static br.com.febasi.ingot.lsp.Protocol.list;
import static br.com.febasi.ingot.lsp.Protocol.map;
import static br.com.febasi.ingot.lsp.Protocol.obj;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Conformance of {@code ingot lsp}: real LSP messages over the framed stream, against git
 * repositories built by {@link GitFixture}.
 */
class LanguageServerTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String LEDGER = "example.com/acme/ledger";

    @TempDir
    Path tmp;

    private Path home;
    private Path app;
    private String uri;
    private GitFixture decimal;
    private GitFixture money;
    private GitFixture ledger;
    private CountingGit git;
    private LspClient client;
    private int version;

    @BeforeEach
    void graph() throws Exception {
        home = tmp.resolve("home");
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal");
        decimal.tag("v0.9.1");

        money = GitFixture.create(tmp.resolve("money"));
        String needsDecimal = "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }";
        money.manifest(GitFixture.packageManifest("money", needsDecimal));
        money.commit("money 1.4.0");
        money.tag("v1.4.0");
        money.file("README.md", "1.5.0\n").commit("money 1.5.0");
        money.annotatedTag("v1.5.0");
        money.file("README.md", "2.0.0\n").commit("money 2.0.0");
        money.tag("v2.0.0");
        money.file("README.md", "2.1.0-rc.1\n").commit("money 2.1.0-rc.1");
        money.tag("v2.1.0-rc.1");
        money.tag("nightly");

        ledger = GitFixture.create(tmp.resolve("ledger"));
        ledger.manifest(GitFixture.packageManifest("ledger",
                "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }"));
        ledger.commit("ledger");
        ledger.tag("v1.0.0");

        app = tmp.resolve("billing");
        Files.createDirectories(app);
        uri = app.resolve("ingot.toml").toUri().toString();
        git = CountingGit.create(tmp.resolve("counting"));
        client = new LspClient(home, git.runner());
        client.initialize();
    }

    @AfterEach
    void stop() {
        client.shutdown();
    }

    /** Line 4 is money, line 5 decimal, line 6 a Maven artifact; extra lines follow. */
    private String manifest(String moneyValue, String... extra) {
        StringBuilder sb = new StringBuilder("""
                [package]
                name = "billing"

                [dependencies]
                "%s" = %s
                "%s" = { version = "0.9.1", git = "%s" }
                "maven:org.slf4j:slf4j-api" = "2.0.16"
                """.formatted(MONEY, moneyValue, DECIMAL, decimal.url()));
        for (String line : extra) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private String moneyVersion(String version) {
        return "{ version = \"" + version + "\", git = \"" + money.url() + "\" }";
    }

    private void save(String text) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), text, StandardCharsets.UTF_8);
    }

    /** Writes ingot.lock for the saved manifest through the core, as `ingot lock` does. */
    private void lock() {
        new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).lock(false, true);
    }

    private List<Map<String, Object>> open(String text) {
        int from = client.mark();
        version = 1;
        client.notify("textDocument/didOpen", obj("textDocument", obj("uri", uri, "languageId", "toml", "version", version, "text", text)));
        return diagnostics(from, version);
    }

    private List<Map<String, Object>> change(String text) {
        int from = client.mark();
        version++;
        client.notify("textDocument/didChange", obj("textDocument", obj("uri", uri, "version", version),
                "contentChanges", List.of(obj("text", text))));
        return diagnostics(from, version);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> diagnostics(int from, int expectedVersion) {
        Map<String, Object> params = client.await(from, "textDocument/publishDiagnostics",
                p -> uri.equals(p.get("uri")) && Long.valueOf(expectedVersion).equals(p.get("version")));
        return (List<Map<String, Object>>) params.get("diagnostics");
    }

    private static Map<String, Object> at(int line, int character) {
        return obj("line", line, "character", character);
    }

    private Map<String, Object> textPosition(int line, int character) {
        return obj("textDocument", obj("uri", uri), "position", at(line, character));
    }

    private static List<String> labels(Object completion) {
        return list(map(completion).get("items")).stream().map(i -> (String) map(i).get("label")).toList();
    }

    private static Map<String, Object> rangeOf(Object o) {
        return map(map(o).get("range"));
    }

    private static Map<String, Object> range(int line, int start, int end) {
        return obj("start", obj("line", (long) line, "character", (long) start), "end", obj("line", (long) line, "character", (long) end));
    }

    /** Codes of the diagnostics about the manifest and the lock, without the freshness ones (ING-41). */
    private static List<Object> codes(List<Map<String, Object>> diagnostics) {
        return lockOnly(diagnostics).stream().map(d -> d.get("code")).toList();
    }

    private static final java.util.Set<String> FRESHNESS = java.util.Set.of("update-available", "tag-moved");

    private static List<Map<String, Object>> lockOnly(List<Map<String, Object>> diagnostics) {
        return diagnostics.stream().filter(d -> !FRESHNESS.contains(d.get("code"))).toList();
    }

    private static List<Map<String, Object>> freshness(List<Map<String, Object>> diagnostics) {
        return diagnostics.stream().filter(d -> FRESHNESS.contains(d.get("code"))).toList();
    }

    private List<Map<String, Object>> codeActions(int line) {
        Object result = client.request("textDocument/codeAction", obj("textDocument", obj("uri", uri),
                "range", obj("start", at(line, 0), "end", at(line, 0)), "context", obj("diagnostics", List.of())));
        return list(result).stream().map(Protocol::map).toList();
    }

    private String commit(GitFixture repo, String tag) {
        return repo.git("rev-parse", tag + "^{commit}").strip();
    }

    // initialize

    @Test
    void initializeAdvertisesEachCapability() {
        LspClient fresh = new LspClient(home, new GitRunner());
        Map<String, Object> caps = map(fresh.initialize().get("capabilities"));
        assertEquals(1L, map(caps.get("textDocumentSync")).get("change"));
        assertEquals(Boolean.TRUE, map(caps.get("textDocumentSync")).get("openClose"));
        assertTrue(list(map(caps.get("completionProvider")).get("triggerCharacters")).contains("\""));
        assertEquals(Boolean.TRUE, caps.get("hoverProvider"));
        assertEquals(List.of("quickfix", "source"), map(caps.get("codeActionProvider")).get("codeActionKinds"));
        assertEquals(List.of(LanguageServer.LOCK_COMMAND), map(caps.get("executeCommandProvider")).get("commands"));
        assertEquals(0, fresh.shutdown());
    }

    @Test
    void requestsBeforeInitializeAreRejected() {
        LspClient fresh = new LspClient(home, new GitRunner());
        Map<String, Object> r = fresh.response("textDocument/hover", textPosition(0, 0));
        assertEquals(-32002L, map(r.get("error")).get("code"));
        assertEquals(1, fresh.exit(), "exit without shutdown ends with 1");
    }

    @Test
    void unknownRequestsAnswerMethodNotFound() {
        Map<String, Object> r = client.response("textDocument/definition", textPosition(0, 0));
        assertEquals(-32601L, map(r.get("error")).get("code"));
    }

    // completion

    @Test
    void completionListsTheSemverTagsOfTheRepositoryNewestFirst() throws Exception {
        String text = manifest("{ version = \"1.\", git = \"" + money.url() + "\" }");
        open(text);
        String line = ManifestText.lines(text)[4];
        int contentStart = line.indexOf("\"1.") + 1;
        Object result = client.request("textDocument/completion", textPosition(4, contentStart + 2));

        assertEquals(List.of("2.1.0-rc.1", "2.0.0", "1.5.0", "1.4.0"), labels(result));
        Map<String, Object> v150 = map(list(map(result).get("items")).get(2));
        assertEquals("v1.5.0 at " + commit(money, "v1.5.0").substring(0, 12), v150.get("detail"));
        Map<String, Object> edit = map(v150.get("textEdit"));
        assertEquals("1.5.0", edit.get("newText"));
        assertEquals(range(4, contentStart, contentStart + 2), rangeOf(edit));
    }

    @Test
    void completionOfATagOffersTagNames() {
        String text = manifest("{ tag = \"v\", git = \"" + money.url() + "\" }");
        open(text);
        int contentStart = ManifestText.lines(text)[4].indexOf("\"v\"") + 1;
        Object result = client.request("textDocument/completion", textPosition(4, contentStart + 1));
        assertEquals(List.of("v2.1.0-rc.1", "v2.0.0", "v1.5.0", "v1.4.0"), labels(result));
    }

    @Test
    void completionWorksWhileTheStringIsStillOpen() {
        String text = manifest("{ git = \"" + money.url() + "\", version = \"1");
        open(text);
        int end = ManifestText.lines(text)[4].length();
        assertEquals(List.of("2.1.0-rc.1", "2.0.0", "1.5.0", "1.4.0"), labels(client.request("textDocument/completion", textPosition(4, end))));
    }

    @Test
    void completionOfAKindOffersTheKindsForPackagesAndMavenArtifactsWithoutTheNetwork() {
        String text = manifest("{ version = \"1.4.0\", git = \"" + money.url() + "\", kind = \"\" }",
                "\"maven:jakarta.servlet:jakarta.servlet-api\" = { version = \"6.1.0\", kind = \"comp\" }");
        open(text);
        git.reset();
        int moneyKind = ManifestText.lines(text)[4].indexOf("kind = \"") + "kind = \"".length();
        Object result = client.request("textDocument/completion", textPosition(4, moneyKind));

        assertEquals(List.of("compile", "compile-only", "runtime-only"), labels(result));
        Map<String, Object> edit = map(map(list(map(result).get("items")).get(1)).get("textEdit"));
        assertEquals("compile-only", edit.get("newText"));
        assertEquals(range(4, moneyKind, moneyKind), rangeOf(edit));

        int servletKind = ManifestText.lines(text)[7].indexOf("kind = \"") + "kind = \"".length();
        Object maven = client.request("textDocument/completion", textPosition(7, servletKind + 4));
        assertEquals(List.of("compile", "compile-only", "runtime-only"), labels(maven));
        assertEquals(range(7, servletKind, servletKind + 4), rangeOf(map(map(list(map(maven).get("items")).get(0)).get("textEdit"))));
        assertEquals(List.of(), git.networkCalls(), "kinds are known without asking the host");
    }

    @Test
    void anInvalidKindIsReportedAtItsValueAndDevDependenciesOfferNoKinds() {
        String text = manifest(moneyVersion("1.4.0"), "\"maven:com.acme:x\" = { version = \"1\", kind = \"provided\" }",
                "", "[dev-dependencies]", "\"maven:org.junit.jupiter:junit-jupiter\" = { version = \"5.11.4\", kind = \"\" }");
        List<Map<String, Object>> diagnostics = open(text);

        Map<String, Object> d = diagnostics.stream().filter(x -> "manifest".equals(x.get("code"))).findFirst().orElseThrow();
        assertTrue(((String) d.get("message")).startsWith("kind must be \"compile\", \"compile-only\" or \"runtime-only\""), d.toString());
        int at = ManifestText.lines(text)[7].indexOf("\"provided\"");
        assertEquals(at, ((Number) map(map(d.get("range")).get("start")).get("character")).intValue(), d.toString());
        assertEquals(7, ((Number) map(map(d.get("range")).get("start")).get("line")).intValue());

        int devKind = ManifestText.lines(text)[10].indexOf("kind = \"") + "kind = \"".length();
        assertEquals(List.of(), labels(client.request("textDocument/completion", textPosition(10, devKind))),
                "[dev-dependencies] accept no kind");
    }

    @Test
    void completionOutsideAVersionOffersNothingAndListsNoTags() {
        open(manifest(moneyVersion("1.4.0")));
        git.reset();
        assertEquals(List.of(), labels(client.request("textDocument/completion", textPosition(4, 3))));
        assertEquals(List.of(), labels(client.request("textDocument/completion", textPosition(6, 33))));
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void completionOfAPackageInASubdirectoryOffersOnlyItsPrefixedTags() {
        money.file("lib/ingot.toml", GitFixture.packageManifest("lib")).commit("lib 3.0.0");
        money.tag("lib/v3.0.0");
        money.file("lib/README.md", "3.1.0\n").commit("lib 3.1.0");
        money.annotatedTag("lib/v3.1.0");
        String lib = "\"" + MONEY + "/lib\" = { version = \"3.\", path = \"lib\", git = \"" + money.url() + "\" }";
        String text = manifest("{ version = \"1.\", git = \"" + money.url() + "\" }", lib);
        open(text);

        int libAt = ManifestText.lines(text)[7].indexOf("\"3.") + 1;
        Object libVersions = client.request("textDocument/completion", textPosition(7, libAt + 2));
        assertEquals(List.of("3.1.0", "3.0.0"), labels(libVersions));
        assertEquals("lib/v3.1.0 at " + commit(money, "lib/v3.1.0").substring(0, 12),
                map(list(map(libVersions).get("items")).get(0)).get("detail"));
        int rootAt = ManifestText.lines(text)[4].indexOf("\"1.") + 1;
        assertEquals(List.of("2.1.0-rc.1", "2.0.0", "1.5.0", "1.4.0"),
                labels(client.request("textDocument/completion", textPosition(4, rootAt + 2))),
                "the repository root lists its own tags, not lib's, though both share one URL");

        String tagged = manifest(moneyVersion("1.4.0"), "\"" + MONEY + "/lib\" = { tag = \"lib/v\", path = \"lib\", git = \"" + money.url() + "\" }");
        change(tagged);
        int tagAt = ManifestText.lines(tagged)[7].indexOf("\"lib/v\"") + 1;
        assertEquals(List.of("lib/v3.1.0", "lib/v3.0.0"), labels(client.request("textDocument/completion", textPosition(7, tagAt + 5))));
    }

    @Test
    void aWorkspaceRootIsCheckedAgainstItsMembersRequirements() throws Exception {
        String root = "[package]\nname = \"billing\"\n\n[workspace]\nrepository = \"example.com/acme/billing\"\nmembers = [\"core\"]\n";
        Files.createDirectories(app.resolve("core"));
        Files.writeString(app.resolve("core/ingot.toml"), GitFixture.packageManifest("core",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        save(root);
        lock();
        assertEquals(List.of(), codes(open(root)), "the lock was written for the root and its members");

        Files.writeString(app.resolve("core/ingot.toml"), GitFixture.packageManifest("core"));
        assertEquals(List.of("lock-stale"), codes(change(root + "\n")), "a member's requirement changed under the lock");

        List<Map<String, Object>> broken = change(root.replace("[\"core\"]", "[\"core\", \"gone\"]"));
        assertTrue(broken.stream().anyMatch(d -> String.valueOf(d.get("message")).contains("workspace member gone is not a directory")),
                broken.toString());
    }

    @Test
    void aMemberIsCheckedAgainstItsWorkspaceRootsLockAndLockedThere() throws Exception {
        // ING-45: a member has no lock of its own; the root's lock is the one that applies.
        GitFixture.create(app);
        save("[package]\nname = \"billing\"\n\n[workspace]\nrepository = \"example.com/acme/billing\"\nmembers = [\"core\"]\n");
        Path core = Files.createDirectories(app.resolve("core"));
        String member = GitFixture.packageManifest("core", "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }");
        Files.writeString(core.resolve("ingot.toml"), member);
        lock();
        uri = core.resolve("ingot.toml").toUri().toString();
        assertEquals(List.of(), codes(open(member)), "the root's lock covers the member");

        String more = member + "\"" + MONEY + "\" = " + moneyVersion("1.4.0") + "\n";
        assertEquals(List.of("lock-missing-entry"), codes(change(more)), "the edited buffer is checked, not the file on disk");
        Files.writeString(core.resolve("ingot.toml"), more);

        Map<String, Object> action = codeActions(3).stream().filter(a -> "source".equals(a.get("kind"))).findFirst()
                .orElseThrow(() -> new AssertionError("no lock action"));
        Map<String, Object> command = map(action.get("command"));
        int from = client.mark();
        assertEquals("wrote ingot.lock", client.request("workspace/executeCommand",
                obj("command", command.get("command"), "arguments", command.get("arguments"))));
        assertTrue(Files.notExists(core.resolve("ingot.lock")), "the member has no lock of its own");
        assertTrue(Files.readString(app.resolve("ingot.lock")).contains(MONEY), "the root's lock gained the member's requirement");
        assertEquals(List.of(), lockOnly(diagnostics(from, version)));
    }

    // no hidden network


    @Test
    void openHoverAndCodeActionsNeverContactAHostAndCompletionListsTagsOnce() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        git.reset();

        open(text);
        client.request("textDocument/hover", textPosition(4, 2));
        codeActions(4);
        assertEquals(List.of(), git.networkCalls(), "opening, hovering and code actions must stay local");

        int inside = ManifestText.lines(text)[4].indexOf("\"1.4.0\"") + 2;
        client.request("textDocument/completion", textPosition(4, inside));
        client.request("textDocument/completion", textPosition(4, inside));
        assertEquals(List.of("ls-remote"), git.networkCalls(), "completion lists the tags once and then reuses them");
    }

    // hover

    @Test
    void hoverShowsTheLockedVersionTheCommitAndWhoRequiresIt() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        open(text);

        Map<String, Object> hover = map(client.request("textDocument/hover", textPosition(5, 10)));
        String value = (String) map(hover.get("contents")).get("value");
        assertTrue(value.contains("| Resolved | 0.9.1 (tag `v0.9.1`) |"), value);
        assertTrue(value.contains("| Commit | `" + commit(decimal, "v0.9.1") + "` |"), value);
        assertTrue(value.contains("| Required by | this manifest, " + MONEY + " 1.4.0 |"), value);
        assertTrue(value.contains("| Selected by | the root requires " + DECIMAL + " 0.9.1 (ingot.toml:6) |"),
                "both name 0.9.1; the root's requirement is read first: " + value);
        assertTrue(value.contains("`ingot why " + DECIMAL + "`"), value);
        assertEquals(range(5, 0, DECIMAL.length() + 2), rangeOf(hover));
    }

    @Test
    void hoverNamesTheRequirementThatSetTheVersion() throws Exception {
        decimal.tag("v0.9.0");
        String text = manifest(moneyVersion("1.4.0")).replace("version = \"0.9.1\", git", "version = \"0.9.0\", git");
        save(text);
        lock();
        open(text);
        String value = (String) map(map(client.request("textDocument/hover", textPosition(5, 10))).get("contents")).get("value");
        assertTrue(value.contains("| Selected by | " + MONEY + " 1.4.0 requires " + DECIMAL + " 0.9.1 (" + MONEY + "@"), value);
        assertEquals(List.of(), git.networkCalls(), "the explanation is read from the mirrors");
    }

    @Test
    void hoverBeforeTheFirstLockSaysToRunLock() {
        open(manifest(moneyVersion("1.4.0")));
        String value = (String) map(map(client.request("textDocument/hover", textPosition(4, 2))).get("contents")).get("value");
        assertTrue(value.contains("Not in ingot.lock yet"), value);
        assertNull(client.request("textDocument/hover", textPosition(1, 2)), "no hover outside the dependency tables");
    }

    // diagnostics

    @Test
    void aSyntaxErrorIsReportedWhereTheCoreParserFindsIt() {
        String text = manifest("{ version = \"1.4.0\" ");
        TomlException expected = null;
        try {
            TomlParser.parse("ingot.toml", text);
        } catch (TomlException e) {
            expected = e;
        }
        List<Map<String, Object>> diagnostics = open(text);
        assertEquals(1, diagnostics.size(), diagnostics.toString());
        Map<String, Object> d = diagnostics.getFirst();
        assertEquals("syntax", d.get("code"));
        assertEquals(1L, d.get("severity"));
        Map<String, Object> start = map(rangeOf(d).get("start"));
        assertEquals((long) expected.position().line() - 1, start.get("line"));
        assertEquals((long) expected.position().column() - 1, start.get("character"));
    }

    @Test
    void aManifestErrorPointsAtTheValue() {
        List<Map<String, Object>> diagnostics = open("[package]\nname = \"billing\"\njava = 25\n");
        assertEquals(1, diagnostics.size(), diagnostics.toString());
        assertEquals("manifest", diagnostics.getFirst().get("code"));
        assertEquals("java must be a string", diagnostics.getFirst().get("message"));
        assertEquals(range(2, 7, 9), rangeOf(diagnostics.getFirst()));
    }

    @Test
    void everyInvalidPackagePathIsReportedOnItsKey() {
        List<Map<String, Object>> diagnostics = open("""
                [package]
                name = "billing"

                [dependencies]
                "acme/money" = "1.0.0"
                "example.com/acme/money.git" = "1.0.0"
                """);
        assertEquals(List.of("package-path", "package-path"), codes(diagnostics), diagnostics.toString());
        assertEquals(range(4, 0, 12), rangeOf(diagnostics.get(0)));
        assertEquals(range(5, 0, 28), rangeOf(diagnostics.get(1)));
        assertTrue(((String) diagnostics.get(1).get("message")).contains("drop the .git suffix"), diagnostics.toString());
    }

    @Test
    void aManifestWithoutALockSuggestsLocking() {
        List<Map<String, Object>> diagnostics = open(manifest(moneyVersion("1.4.0")));
        assertEquals(List.of("lock-missing"), codes(diagnostics));
        assertEquals(3L, diagnostics.getFirst().get("severity"));
        assertEquals(range(3, 0, 14), rangeOf(diagnostics.getFirst()), "on the [dependencies] header");
    }

    @Test
    void lockDriftIsReportedOnTheDependencyThatChanged() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        assertEquals(List.of(), lockOnly(open(text)), "a current lock has nothing to say");

        List<Map<String, Object>> raised = change(manifest(moneyVersion("1.5.0")));
        assertEquals(List.of("lock-stale"), codes(raised), raised.toString());
        assertEquals(4L, map(rangeOf(raised.getFirst()).get("start")).get("line"));
        assertTrue(((String) raised.getFirst().get("message")).contains("ingot.lock has " + MONEY + " 1.4.0"), raised.toString());

        List<Map<String, Object>> added = change(manifest(moneyVersion("1.4.0"),
                "\"" + LEDGER + "\" = { version = \"1.0.0\", git = \"" + ledger.url() + "\" }"));
        assertEquals(List.of("lock-missing-entry"), codes(added), added.toString());
        assertEquals(7L, map(rangeOf(added.getFirst()).get("start")).get("line"));

        assertEquals(List.of(), lockOnly(change(text)), "back to what the lock was written for");
    }

    @Test
    void twoMajorsKnownFromTheCacheAreReportedWithoutNetwork() throws Exception {
        String withLedger = "\"" + LEDGER + "\" = { version = \"1.0.0\", git = \"" + ledger.url() + "\" }";
        String text = manifest(moneyVersion("1.4.0"), withLedger);
        save(text);
        lock();
        git.reset();

        List<Map<String, Object>> diagnostics = open(manifest(moneyVersion("2.0.0"), withLedger));
        Map<String, Object> majors = diagnostics.stream().filter(d -> "two-majors".equals(d.get("code"))).findFirst()
                .orElseThrow(() -> new AssertionError(diagnostics.toString()));
        assertEquals(1L, majors.get("severity"));
        assertEquals(4L, map(rangeOf(majors).get("start")).get("line"), "on the root requirement of " + MONEY);
        assertTrue(((String) majors.get("message")).startsWith("two major versions of " + MONEY), majors.toString());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void otherTomlFilesAreLeftAlone() {
        String other = app.resolve("Cargo.toml").toUri().toString();
        int from = client.mark();
        client.notify("textDocument/didOpen", obj("textDocument", obj("uri", other, "languageId", "toml", "version", 1,
                "text", "[dependencies]\nserde = { version = \"1.\" \n")));
        assertNull(client.request("textDocument/hover", obj("textDocument", obj("uri", other), "position", at(1, 2))));
        assertEquals(List.of(), labels(client.request("textDocument/completion",
                obj("textDocument", obj("uri", other), "position", at(1, 22)))));
        open("[package]\nname = \"billing\"\n");
        Map<String, Object> first = client.await(from, "textDocument/publishDiagnostics", p -> true);
        assertEquals(uri, first.get("uri"), "no diagnostics are published for a file that is not ingot.toml");
    }

    @Test
    void closingADocumentClearsItsDiagnostics() {
        open("[package]\n");
        int from = client.mark();
        client.notify("textDocument/didClose", obj("textDocument", obj("uri", uri)));
        Map<String, Object> cleared = client.await(from, "textDocument/publishDiagnostics", p -> uri.equals(p.get("uri")));
        assertEquals(List.of(), cleared.get("diagnostics"));
    }

    // code actions

    @Test
    void updateMovesToTheLatestCompatibleTagFromTheCache() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        open(text);
        git.reset();

        List<Map<String, Object>> actions = codeActions(4);
        assertEquals(1, actions.size(), actions.toString());
        Map<String, Object> action = actions.getFirst();
        assertEquals("Update " + MONEY + " to 1.5.0", action.get("title"));
        assertEquals("quickfix", action.get("kind"));
        Map<String, Object> edit = map(list(map(map(action.get("edit")).get("changes")).get(uri)).getFirst());
        assertEquals("1.5.0", edit.get("newText"), "same major, no pre-release");
        int contentStart = ManifestText.lines(text)[4].indexOf("\"1.4.0\"") + 1;
        assertEquals(range(4, contentStart, contentStart + 5), rangeOf(edit));
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void updateKeepsTheTagSpelling() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        open(manifest("{ tag = \"v1.4.0\", git = \"" + money.url() + "\" }"));
        Map<String, Object> action = codeActions(4).getFirst();
        Map<String, Object> edit = map(list(map(map(action.get("edit")).get("changes")).get(uri)).getFirst());
        assertEquals("v1.5.0", edit.get("newText"));
    }

    @Test
    void noUpdateIsOfferedAtTheLatestCompatibleTag() throws Exception {
        String text = manifest(moneyVersion("1.5.0"));
        save(text);
        lock();
        open(text);
        assertEquals(List.of(), codeActions(4));
    }

    @Test
    void theLockActionWritesTheLockAndClearsTheDiagnostics() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        assertEquals(List.of("lock-missing"), codes(open(text)));

        Map<String, Object> action = codeActions(3).stream().filter(a -> "source".equals(a.get("kind"))).findFirst()
                .orElseThrow(() -> new AssertionError("no lock action"));
        Map<String, Object> command = map(action.get("command"));
        assertEquals(LanguageServer.LOCK_COMMAND, command.get("command"));

        int from = client.mark();
        Object result = client.request("workspace/executeCommand", obj("command", command.get("command"), "arguments", command.get("arguments")));
        assertEquals("wrote ingot.lock", result);
        assertTrue(Files.exists(app.resolve("ingot.lock")));
        assertEquals(List.of(), lockOnly(diagnostics(from, version)), "the lock now matches the manifest");
        assertFalse(codeActions(3).stream().anyMatch(a -> "source".equals(a.get("kind"))), "nothing left to lock");
    }

    // freshness (ING-41)

    /** A host read outside the editor, as `ingot outdated` makes it; it keeps the freshness records. */
    private void hostRead() {
        new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).outdated();
    }

    private void releaseMoney(String tag) {
        money.file("README.md", tag + "\n").commit("money " + tag);
        money.tag(tag);
    }

    @Test
    void newerReleasesFromTheFreshnessRecordAreShownOnTheRequirementWithoutNetwork() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        releaseMoney("v1.6.0");
        hostRead();
        git.reset();

        List<Map<String, Object>> fresh = freshness(open(text));
        assertEquals(1, fresh.size(), fresh.toString());
        Map<String, Object> d = fresh.getFirst();
        assertEquals("update-available", d.get("code"));
        assertEquals(3L, d.get("severity"), "information, never a warning: a newer release is not a problem");
        int quote = ManifestText.lines(text)[4].indexOf("\"1.4.0\"");
        assertEquals(range(4, quote, quote + 7), rangeOf(d), "on the requirement string");
        String message = (String) d.get("message");
        assertTrue(message.startsWith("1.6.0 and 2.0.0 (new major) are available"), message);

        Map<String, Object> action = codeActions(4).getFirst();
        assertEquals("Update " + MONEY + " to 1.6.0", action.get("title"), "the record knows a release the mirror has not fetched");
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void aTagMovedSinceTheLockIsAWarningOnItsDependency() throws Exception {
        String text = manifest(moneyVersion("1.5.0"));
        save(text);
        lock();
        String locked = commit(decimal, "v0.9.1");
        decimal.file("README.md", "moved\n").commit("moved");
        decimal.moveTag("v0.9.1");
        hostRead();
        git.reset();

        Map<String, Object> moved = freshness(open(text)).stream().filter(d -> "tag-moved".equals(d.get("code"))).findFirst()
                .orElseThrow(() -> new AssertionError("no tag-moved diagnostic"));
        assertEquals(2L, moved.get("severity"));
        assertEquals(5L, map(rangeOf(moved).get("start")).get("line"), "on the dependency whose tag moved");
        String message = (String) moved.get("message");
        assertTrue(message.contains("tag v0.9.1 of " + DECIMAL), message);
        assertTrue(message.contains(locked.substring(0, 12)) && message.contains(commit(decimal, "v0.9.1").substring(0, 12)), message);
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void withoutARecordThereIsNothingToSay() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        try (var files = Files.list(home.resolve("freshness"))) {
            for (Path p : files.toList()) {
                Files.delete(p);
            }
        }
        assertEquals(List.of(), freshness(open(text)));
    }

    @Test
    void aCompletionListingRefreshesTheRecord() throws Exception {
        String text = manifest(moneyVersion("1.4.0"));
        save(text);
        lock();
        open(text);
        releaseMoney("v1.7.0");
        int inside = ManifestText.lines(text)[4].indexOf("\"1.4.0\"") + 2;
        assertTrue(labels(client.request("textDocument/completion", textPosition(4, inside))).contains("1.7.0"));

        List<Map<String, Object>> fresh = freshness(change(text));
        assertTrue(((String) fresh.getFirst().get("message")).startsWith("1.7.0 and 2.0.0 (new major) are available"), fresh.toString());
    }

    // Annotation processors (ING-43, ADR-0020)

    private static final String GEN = "example.com/acme/gen";

    /** A package that declares two processors, required by the manifest on line 7; the manifest is saved and locked. */
    private String processorPackage(String... extra) throws Exception {
        GitFixture gen = GitFixture.create(tmp.resolve("gen"));
        gen.manifest("[package]\nname = \"gen\"\n\n[build]\nannotation-processors = [\"maven:org.projectlombok:lombok:1.18.36\","
                + " \"maven:org.mapstruct:mapstruct-processor:1.6.3\"]\n");
        gen.commit("gen");
        gen.tag("v1.0.0");
        String[] lines = new String[extra.length + 1];
        lines[0] = "\"" + GEN + "\" = { version = \"1.0.0\", git = \"" + gen.url() + "\" }";
        System.arraycopy(extra, 0, lines, 1, extra.length);
        String text = manifest(moneyVersion("1.4.0"), lines);
        save(text);
        lock();
        git.reset();
        return text;
    }

    @Test
    void aDependencyWhoseProcessorsTheRootDoesNotAllowIsReportedFromTheCache() throws Exception {
        String text = processorPackage();

        List<Map<String, Object>> diagnostics = open(text);
        Map<String, Object> d = diagnostics.stream().filter(x -> "processors-not-allowed".equals(x.get("code"))).findFirst()
                .orElseThrow(() -> new AssertionError(diagnostics.toString()));
        assertEquals(1L, d.get("severity"));
        assertEquals(7L, map(rangeOf(d).get("start")).get("line"), "on the requirement of " + GEN);
        String message = (String) d.get("message");
        assertTrue(message.startsWith(GEN + " 1.0.0 declares annotation processors that [allow-processors] does not allow:"
                + " maven:org.projectlombok:lombok:1.18.36, maven:org.mapstruct:mapstruct-processor:1.6.3"), message);
        assertTrue(message.endsWith("[allow-processors]\n\"" + GEN
                + "\" = [\"maven:org.projectlombok:lombok\", \"maven:org.mapstruct:mapstruct-processor\"]"), message);

        List<Map<String, Object>> partly = change(text + "\n[allow-processors]\n\"" + GEN + "\" = [\"maven:org.projectlombok:lombok\"]\n");
        String still = (String) partly.stream().filter(x -> "processors-not-allowed".equals(x.get("code"))).findFirst()
                .orElseThrow().get("message");
        assertFalse(still.contains("lombok:1.18.36"), still);

        List<Map<String, Object>> allowed = change(text + "\n[allow-processors]\n\"" + GEN
                + "\" = [\"maven:org.projectlombok:lombok\", \"maven:org.mapstruct:mapstruct-processor\"]\n");
        assertTrue(allowed.stream().noneMatch(x -> "processors-not-allowed".equals(x.get("code"))), allowed.toString());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void completionOffersTheBuildKeysAndTheConsentLineOfEachPackageWithoutTheNetwork() throws Exception {
        String text = processorPackage("", "[build]", "", "[allow-processors]", "");
        open(text);
        String[] lines = ManifestText.lines(text);
        int build = java.util.Arrays.asList(lines).indexOf("[build]") + 1;
        int allow = java.util.Arrays.asList(lines).indexOf("[allow-processors]") + 1;

        assertEquals(List.of("annotation-processors", "processor-options"),
                labels(client.request("textDocument/completion", textPosition(build, 0))));
        Object consent = client.request("textDocument/completion", textPosition(allow, 0));
        assertEquals(List.of(GEN), labels(consent));
        Map<String, Object> edit = map(map(list(map(consent).get("items")).getFirst()).get("textEdit"));
        assertEquals("\"" + GEN + "\" = [\"maven:org.projectlombok:lombok\", \"maven:org.mapstruct:mapstruct-processor\"]",
                edit.get("newText"));
        assertEquals(List.of(), git.networkCalls());
    }
}
