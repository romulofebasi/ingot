package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-21 (ADR-0016): a workspace root lists member subdirectories; the members are resolved
 * together into one lock at the root, depend on each other locally, and are published as
 * subdirectory packages with prefixed tags.
 */
class WorkspaceMembersTest {
    private static final String MONO = "example.com/acme/mono";
    private static final String LIB = MONO + "/lib";
    private static final String APP = MONO + "/app";
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String EXT = "example.com/acme/ext";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture ext;
    private GitFixture mono;
    private CountingGit git;

    @BeforeEach
    void repositories() {
        decimal = GitFixture.create(tmp.resolve("repos").resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal");
        decimal.tag("v1.0.0");
        decimal.file("NOTES.md", "1.1\n");
        decimal.commit("decimal 1.1");
        decimal.tag("v1.1.0");

        ext = GitFixture.create(tmp.resolve("repos").resolve("ext"));
        ext.manifest(GitFixture.packageManifest("ext", dep(DECIMAL, "1.0.0", decimal)));
        ext.commit("ext");
        ext.tag("v2.0.0");

        mono = GitFixture.create(tmp.resolve("mono"));
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"" + MONO + "\"\nmembers = [\"lib\", \"app\"]\n");
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib", dep(DECIMAL, "1.1.0", decimal)));
        mono.file("lib/src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public class Lib {}\n");
        git = CountingGit.create(tmp.resolve("git"));
    }

    /** {@code app} requires {@code lib} as a consumer would, by version and subdirectory, and {@code ext} from git. */
    private void appRequiringLib(String libVersion) {
        mono.file("app/ingot.toml", GitFixture.packageManifest("app",
                "\"" + LIB + "\" = { version = \"" + libVersion + "\", path = \"lib\", git = \"" + mono.url() + "\" }",
                dep(EXT, "2.0.0", ext),
                "\"maven:org.slf4j:slf4j-api\" = \"2.0.16\""));
    }

    private static String dep(String path, String version, GitFixture repo) {
        return "\"" + path + "\" = { version = \"" + version + "\", git = \"" + repo.url() + "\" }";
    }

    private Workspace workspace(Path dir) {
        return new Workspace(dir, new GitSource(tmp.resolve("home"), git.runner(), w -> {}), Parallel.jobs(4));
    }

    @Test
    void membersResolveTogetherIntoOneLockAtTheRoot() throws Exception {
        appRequiringLib("9.9.9");
        Workspace w = workspace(mono.directory());
        assertEquals(List.of(LIB, APP), w.members().stream().map(Workspace.Member::path).toList());

        w.lock(false, true);
        Lockfile lock = Lockfile.read(mono.directory()).orElseThrow();
        assertEquals(List.of(DECIMAL, EXT), lock.entries().stream().map(LockEntry::path).toList(),
                "members are local: the lock holds what they require from git, never the members themselves");
        assertEquals("1.1.0", lock.find(DECIMAL).orElseThrow().version(), "lib's 1.1.0 and ext's 1.0.0 are selected together");
        assertFalse(Files.exists(mono.directory().resolve("lib/ingot.lock")));
        assertFalse(Files.exists(mono.directory().resolve("app/ingot.lock")));
        assertEquals(List.of(), git.networkCalls(mono.url()), "a member is never fetched, whatever version its siblings name");

        git.reset();
        assertTrue(workspace(mono.directory()).lock(true, false).offline());
        assertEquals(List.of(), git.networkCalls());

        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib", dep(DECIMAL, "1.0.0", decimal)));
        IngotException stale = assertThrows(IngotException.class, () -> workspace(mono.directory()).lock(true, false));
        assertTrue(stale.getMessage().startsWith("ingot.lock is out of date"), stale.getMessage());
    }

    @Test
    void theModelPresentsMembersAsLocalProjects() throws Exception {
        appRequiringLib("1.0.0");
        Map<String, Object> model = workspace(mono.directory()).model(true);
        ModelSchemaCheck.assertValid(model);
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) model.get("root");
        assertEquals("mono", root.get("name"));
        assertEquals(List.of(), root.get("dependencies"), "the root node is the root manifest as written");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> members = (List<Map<String, Object>>) model.get("members");
        assertEquals(List.of(LIB, APP), members.stream().map(m -> m.get("path")).toList());
        Map<String, Object> app = members.get(1);
        assertEquals("app", app.get("name"));
        assertEquals("app", app.get("subdir"));
        assertEquals(mono.directory().resolve("app").toRealPath().toString(), Path.of((String) app.get("directory")).toRealPath().toString());
        assertEquals(List.of(EXT, LIB), app.get("dependencies"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> packages = (List<Map<String, Object>>) model.get("packages");
        assertEquals(List.of(DECIMAL, EXT), packages.stream().map(p -> p.get("path")).toList());
    }

    @Test
    void aPackageFromGitCannotRequireAMember() throws Exception {
        ext.manifest(GitFixture.packageManifest("ext", "\"" + LIB + "\" = { version = \"1.0.0\", path = \"lib\", git = \""
                + mono.url() + "\" }"));
        ext.commit("ext 2.1");
        ext.tag("v2.1.0");
        mono.file("app/ingot.toml", GitFixture.packageManifest("app", dep(EXT, "2.1.0", ext)));
        IngotException e = assertThrows(IngotException.class, () -> workspace(mono.directory()).lock(false, true));
        assertTrue(e.getMessage().contains(EXT + "@2.1.0 requires " + LIB + ", which is a member of this workspace"), e.getMessage());
    }

    @Test
    void nestedWorkspacesAreRefused() throws Exception {
        appRequiringLib("1.0.0");
        mono.file("lib/ingot.toml", "[package]\nname = \"lib\"\n\n[workspace]\nrepository = \"" + LIB + "\"\nmembers = [\"core\"]\n");
        IngotException e = assertThrows(IngotException.class, () -> workspace(mono.directory()).lock(false, true));
        assertTrue(e.getMessage().contains("nested workspaces are not supported"), e.getMessage());
    }

    @Test
    void aPublishedWorkspaceIsConsumedMemberByMemberWithPrefixedTags() throws Exception {
        appRequiringLib("1.0.0");
        String commit = mono.commit("release");
        mono.tag("lib/v1.0.0").tag("app/v1.0.0");

        Path consumer = tmp.resolve("consumer");
        Files.createDirectories(consumer);
        Files.writeString(consumer.resolve("ingot.toml"), GitFixture.packageManifest("consumer",
                "\"" + APP + "\" = { version = \"1.0.0\", path = \"app\", git = \"" + mono.url() + "\" }"));
        workspace(consumer).lock(false, true);
        Lockfile lock = Lockfile.read(consumer).orElseThrow();
        assertEquals(List.of(DECIMAL, EXT, APP, LIB), lock.entries().stream().map(LockEntry::path).toList());
        assertEquals("app/v1.0.0", lock.find(APP).orElseThrow().tag());
        assertEquals("lib/v1.0.0", lock.find(LIB).orElseThrow().tag());
        assertEquals(commit, lock.find(LIB).orElseThrow().commit());
        assertEquals("lib", lock.find(LIB).orElseThrow().subdir());
    }

    @Test
    void theRootCannotRequireItsOwnMember() throws Exception {
        appRequiringLib("1.0.0");
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"" + MONO + "\"\nmembers = [\"lib\", \"app\"]\n\n"
                + "[dependencies]\n\"" + LIB + "\" = { version = \"1.0.0\", path = \"lib\" }\n");
        IngotException e = assertThrows(IngotException.class, () -> workspace(mono.directory()).lock(false, true));
        assertTrue(e.getMessage().contains("root requires " + LIB + ", which is a member of this workspace"), e.getMessage());
    }

    @Test
    void updateRaisesTheRequirementInEveryMemberThatHasIt() throws Exception {
        mono.file("app/ingot.toml", GitFixture.packageManifest("app", dep(DECIMAL, "1.0.0", decimal)));
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib", dep(DECIMAL, "1.0.0", decimal)));
        workspace(mono.directory()).lock(false, true);

        Workspace.UpdateResult u = workspace(mono.directory()).update(DECIMAL, null);
        assertEquals("1.1.0", u.to().toString());
        assertTrue(Files.readString(mono.directory().resolve("app/ingot.toml")).contains("version = \"1.1.0\""));
        assertTrue(Files.readString(mono.directory().resolve("lib/ingot.toml")).contains("version = \"1.1.0\""));
        assertEquals("1.1.0", Lockfile.read(mono.directory()).orElseThrow().find(DECIMAL).orElseThrow().version());
    }

    @Test
    void theResolutionRootKeepsTheMavenRepositoriesOfTheWorkspaceRoot() {
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"" + MONO + "\"\nmembers = [\"lib\"]\n\n"
                + "[maven-repositories]\ncentral = { url = \"https://repo.example.com/maven/\" }\n");
        Workspace w = workspace(mono.directory());
        assertEquals(List.of("https://repo.example.com/maven/"),
                w.resolutionRoot().mavenRepositories().stream().map(r -> r.url()).toList(),
                "the standalone Maven resolution reads the repositories from the resolution root");
    }
}
