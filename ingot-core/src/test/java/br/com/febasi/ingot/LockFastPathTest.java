package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.MavenLock;
import br.com.febasi.ingot.lock.MavenLockEntry;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-27: when ingot.lock and the cache already answer, no git host is contacted. */
class LockFastPathTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;
    private CountingGit git;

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
        writeApp("0.9.0", true);
        git = CountingGit.create(tmp.resolve("bin"));
        workspace().lock(false, true);
        git.reset();
    }

    private void writeApp(String decimalVersion, boolean withMoney) throws IOException {
        String deps = (withMoney ? "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n" : "")
                + "\"" + DECIMAL + "\" = { version = \"" + decimalVersion + "\", git = \"" + decimal.url() + "\" }\n";
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n" + deps);
    }

    /** A new workspace and source per call, as a new process would have. */
    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}));
    }

    @Test
    void theLockRecordsAnInputsDigest() {
        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertTrue(lock.inputs().matches("sha256:[0-9a-f]{64}"), lock.inputs());
        assertEquals(lock.inputs(), Lockfile.inputs(workspace().manifest(), lock.entries()));
    }

    @Test
    void noOpLockLockedFetchAndModelMakeZeroNetworkCalls() {
        Workspace.LockResult lock = workspace().lock(false, true);
        assertTrue(lock.offline());
        assertFalse(lock.changed());
        assertEquals(2, lock.sources().size(), "trees are still materialized and verified");

        assertTrue(workspace().lock(true, true).offline());
        assertEquals(2, workspace().fetch().size());
        Map<String, Object> model = workspace().model(true);
        assertEquals("ingot.model/1", model.get("schema"));
        workspace().model(false);

        assertEquals(List.of(), git.calls(), "verified trees are answered by their records (ING-30)");
    }

    @Test
    void theFastPathGivesTheSameBuildListAndModelAsTheNetwork() {
        Map<String, Object> offline = workspace().model(true);
        Map<String, Object> online = workspace().model(true, true);
        assertEquals(online, offline);
        assertEquals(workspace().lock(true, false, true).resolution().mavenCoordinates(),
                workspace().lock(true, false).resolution().mavenCoordinates());
    }

    @Test
    void changingTheManifestInvalidatesTheFastPath() throws Exception {
        String before = Lockfile.read(app).orElseThrow().inputs();
        // money already requires 0.9.1, so the build list stays the same; the inputs do not.
        writeApp("0.9.1", true);

        Workspace.LockResult r = workspace().lock(false, true);
        assertFalse(r.offline(), "the lock no longer answers alone; resolution runs");
        // Both packages keep their locked versions, so the lock and the mirrors settle them (ING-40).
        assertEquals(List.of(), git.networkCalls(), "calls: " + git.calls());
        assertTrue(r.changed(), "the new digest is written");
        Lockfile after = Lockfile.read(app).orElseThrow();
        assertNotEquals(before, after.inputs());

        git.reset();
        assertTrue(workspace().lock(true, true).offline());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void relockingTheGitPackagesKeepsTheMavenSection() throws Exception {
        // The [[maven]] section is written by ingot-maven-resolver (ING-34); the core neither
        // resolves nor checks it, and must not drop it when it rewrites the git entries.
        MavenLock maven = new MavenLock("sha256:" + "5".repeat(64), List.of(new MavenLockEntry("org.slf4j:slf4j-api", "2.0.16",
                "compile", "sha256:" + "6".repeat(64), List.of())));
        Files.writeString(app.resolve("ingot.lock"), Lockfile.read(app).orElseThrow().withMaven(maven).render());
        writeApp("0.9.1", true);

        assertTrue(workspace().lock(false, true).changed());
        Lockfile after = Lockfile.read(app).orElseThrow();
        assertEquals(maven, after.maven());
        assertEquals(after.inputs(), Lockfile.inputs(workspace().manifest(), after.entries()));
        assertTrue(workspace().lock(true, true).offline(), "the Maven section does not affect the git fast path");
    }

    @Test
    void lockedStillFailsWhenTheManifestChanged() throws Exception {
        writeApp("0.9.0", false);
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, true));
        assertEquals("ingot.lock is out of date: resolution changes " + DECIMAL + " 0.9.1 to 0.9.0, removes " + MONEY
                + ". Run `ingot lock` and commit the result.", e.getMessage());
        // decimal 0.9.0 is below its lock and in the mirror, so no host is read (ING-40).
        assertEquals(List.of(), git.networkCalls(), "calls: " + git.calls());
    }

    @Test
    void lockedPassesWithoutWritingWhenOnlyTheDigestIsStale() throws Exception {
        writeApp("0.9.1", true);
        String text = Files.readString(app.resolve("ingot.lock"));
        Workspace.LockResult r = workspace().lock(true, true);
        assertFalse(r.offline());
        assertFalse(r.changed());
        assertEquals(text, Files.readString(app.resolve("ingot.lock")), "--locked never writes");
    }

    @Test
    void aMissingCachedCommitFallsBackToTheNetwork() throws Exception {
        try (Stream<Path> mirrors = Files.list(tmp.resolve("home/git"))) {
            deleteTree(mirrors.sorted().findFirst().orElseThrow());
        }
        Workspace.LockResult r = workspace().lock(true, true);
        assertFalse(r.offline());
        // The package without a mirror is read from its host by the fetch that recreates the
        // mirror and lists its tags; the other one is settled by the lock (ING-40).
        assertEquals(List.of("fetch"), git.networkCalls(), "calls: " + git.calls());

        git.reset();
        assertTrue(workspace().lock(true, true).offline(), "the refilled cache answers again");
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void fetchReadsOnlyMissingCommitsFromTheNetwork() throws Exception {
        try (Stream<Path> mirrors = Files.list(tmp.resolve("home/git"))) {
            deleteTree(mirrors.sorted().findFirst().orElseThrow());
        }
        assertEquals(2, workspace().fetch().size());
        assertEquals(List.of("fetch"), git.networkCalls(), "one mirror was missing; fetch never lists tags");
    }

    @Test
    void refreshAlwaysGoesToTheNetwork() {
        Workspace.LockResult r = workspace().lock(true, true, true);
        assertFalse(r.offline());
        assertTrue(git.networkCalls().contains("ls-remote"), "calls: " + git.calls());

        git.reset();
        workspace().fetch(true);
        // Every locked commit is cached, so asking the hosts lists their tags and downloads nothing (ING-29).
        assertEquals(List.of("ls-remote", "ls-remote"), git.networkCalls(), "calls: " + git.calls());

        git.reset();
        workspace().model(true, true);
        assertTrue(git.networkCalls().contains("ls-remote"), "calls: " + git.calls());
    }

    @Test
    void aMovedTagIsCaughtWheneverTheNetworkIsConsulted() {
        decimal.file("src/main/java/com/acme/Decimal.java", "package com.acme; public class Decimal { /* backdoor */ }\n");
        decimal.commit("sneaky");
        decimal.moveTag("v0.9.1");

        // The fast path does not ask the host, so it keeps the locked commit and its verified content.
        assertTrue(workspace().lock(true, true).offline());
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, true, true));
        assertTrue(e.getMessage().startsWith("tag v0.9.1 of " + DECIMAL + " moved: "), e.getMessage());
    }

    @Test
    void aMovedTagIsCaughtWhenTheMirrorIsCreatedByTheSameRead() {
        decimal.file("src/main/java/com/acme/Decimal.java", "package com.acme; public class Decimal { /* backdoor */ }\n");
        decimal.commit("sneaky");
        decimal.moveTag("v0.9.1");

        // A new INGOT_HOME (a fresh CI machine) reads the tags while it creates the mirrors (ING-29).
        Workspace cold = new Workspace(app, new GitSource(tmp.resolve("cold-home"), git.runner(), w -> {}));
        IngotException e = assertThrows(IngotException.class, () -> cold.lock(true, true));
        assertTrue(e.getMessage().startsWith("tag v0.9.1 of " + DECIMAL + " moved: "), e.getMessage());
        assertFalse(git.networkCalls().contains("ls-remote"), "the fetch that creates a mirror lists its tags: " + git.calls());
    }

    @Test
    void aTamperedCacheIsCaughtOnTheFastPathWithVerify() throws Exception {
        Path tree;
        try (Stream<Path> dirs = Files.list(tmp.resolve("home/src/example.com/acme"))) {
            tree = dirs.filter(d -> d.getFileName().toString().startsWith("decimal@")).findFirst().orElseThrow();
        }
        Path file = tree.resolve("NOTES.md");
        assertTrue(file.toFile().setWritable(true));
        Files.writeString(file, "tampered\n");

        // The verification record is trusted (ING-30); --verify hashes the tree again.
        assertTrue(workspace().lock(true, true).offline());
        Workspace verifying = new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}).verifying());
        IngotException e = assertThrows(IngotException.class, () -> verifying.lock(true, true));
        assertTrue(e.getMessage().startsWith("the cached sources in " + tree + " do not match commit "), e.getMessage());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void aHandEditedEntryLeavesTheFastPath() throws Exception {
        // The documented way to accept a moved tag: delete the entry and run `ingot lock`.
        Path lockFile = app.resolve("ingot.lock");
        String text = Files.readString(lockFile);
        int start = text.indexOf("[[package]]\npath = \"" + MONEY + "\"");
        Files.writeString(lockFile, text.substring(0, start).stripTrailing() + "\n");

        Workspace.LockResult r = workspace().lock(false, true);
        assertFalse(r.offline());
        assertTrue(r.changed());
        assertEquals(text, Files.readString(lockFile), "the entry is restored by resolving again");
    }

    @Test
    void aLockWithoutInputsIsReadAndUpgradedOnWrite() throws Exception {
        Path lockFile = app.resolve("ingot.lock");
        String current = Files.readString(lockFile);
        String v020 = current.replaceFirst("inputs = \"sha256:[0-9a-f]{64}\"\n", "");
        assertNotEquals(current, v020);
        Files.writeString(lockFile, v020);
        assertEquals("", Lockfile.read(app).orElseThrow().inputs());

        Workspace.LockResult locked = workspace().lock(true, true);
        assertFalse(locked.offline(), "without a digest the lock cannot answer alone");
        assertEquals(v020, Files.readString(lockFile), "--locked accepts it and does not write");

        Workspace.LockResult upgraded = workspace().lock(false, true);
        assertTrue(upgraded.changed());
        assertEquals(current, Files.readString(lockFile));
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                // Git marks its objects read-only, which stops a plain delete on Windows; Ingot
                // clears the mark only inside a directory it owns (ING-88).
                HomeFiles.deleteOwned(root.getParent(), p);
            }
        }
    }
}
