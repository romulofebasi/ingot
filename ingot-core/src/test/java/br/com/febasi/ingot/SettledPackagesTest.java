package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-40: after a manifest change, a package the lock already settles is answered from the
 * lock and the local mirror without reading its host; everything else, and every package
 * under {@code --refresh}, is read from its host.
 */
class SettledPackagesTest {
    @TempDir
    Path tmp;

    private final Map<String, GitFixture> repos = new LinkedHashMap<>();
    private final Map<String, String> root = new LinkedHashMap<>();
    private Path app;
    private CountingGit git;

    private static String path(String name) {
        return "example.com/acme/" + name;
    }

    private String url(String name) {
        return tmp.resolve("repos").resolve(name).toUri().toString();
    }

    private String requirement(String name, String version) {
        return "\"" + path(name) + "\" = { version = \"" + version + "\", git = \"" + url(name) + "\" }";
    }

    /** Commits and tags a release of {@code name} that requires {@code deps} (name and version pairs). */
    private String release(String name, String version, String... deps) {
        GitFixture f = repos.computeIfAbsent(name, n -> GitFixture.create(tmp.resolve("repos").resolve(n)));
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < deps.length; i += 2) {
            lines.add(requirement(deps[i], deps[i + 1]));
        }
        f.manifest(GitFixture.packageManifest(name, lines.toArray(String[]::new)));
        f.file("src/main/java/com/acme/" + name + "/V.java", "class V { String v = \"" + version + "\"; }\n");
        String commit = f.commit(name + " " + version);
        f.tag("v" + version);
        return commit;
    }

    private void writeRoot() throws IOException {
        StringBuilder deps = new StringBuilder();
        root.forEach((name, req) -> deps.append(req.startsWith("rev:")
                ? "\"" + path(name) + "\" = { rev = \"" + req.substring(4) + "\", git = \"" + url(name) + "\" }"
                : requirement(name, req)).append('\n'));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + deps);
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}), Parallel.jobs(4));
    }

    /** The lock a full online resolution writes, from a cache that has never seen the project. */
    private List<LockEntry> fullResolution() {
        Workspace cold = new Workspace(app, new GitSource(tmp.resolve("full-home-" + System.nanoTime()), new GitRunner(), w -> {}),
                Parallel.jobs(4));
        return cold.lock(false, false, true).lockfile().entries();
    }

    /**
     * app -> a 1.0.0, b 1.0.0; a 1.0.0 -> c 1.0.0; b 1.0.0 -> c 1.1.0. Later releases exist
     * upstream before the first lock: a 1.1.0 (adds d), b 1.1.0 (raises c above the lock), c 1.2.0.
     */
    @BeforeEach
    void graph() throws IOException {
        release("c", "1.0.0");
        release("c", "1.1.0");
        release("c", "1.2.0");
        release("d", "1.0.0");
        release("e", "1.0.0");
        release("a", "1.0.0", "c", "1.0.0");
        release("a", "1.1.0", "c", "1.0.0", "d", "1.0.0");
        release("b", "1.0.0", "c", "1.1.0");
        release("b", "1.1.0", "c", "1.2.0");
        app = tmp.resolve("app");
        Files.createDirectories(app);
        root.put("a", "1.0.0");
        root.put("b", "1.0.0");
        writeRoot();
        git = CountingGit.create(tmp.resolve("bin"));
        workspace().lock(false, true);
        git.reset();
    }

    @Test
    void addingAPackageReadsOnlyThatPackageFromItsHost() throws IOException {
        root.put("e", "1.0.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertTrue(r.changed());
        assertFalse(git.networkCalls(url("e")).isEmpty(), git.calls().toString());
        assertEquals(git.networkCalls(url("e")), git.networkCalls(), "only e is new: " + git.calls());
        assertEquals(fullResolution(), r.lockfile().entries());
    }

    @Test
    void removingAPackageReadsNoHostAtAll() throws IOException {
        // c falls back to 1.0.0, a version below the lock that the mirror already holds.
        root.remove("b");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertEquals(List.of(), git.networkCalls(), git.calls().toString());
        assertEquals("1.0.0", r.lockfile().find(path("c")).orElseThrow().version());
        assertEquals(fullResolution(), r.lockfile().entries());
    }

    @Test
    void raisingARequirementReadsThatPackageAndThePackagesItNewlyReaches() throws IOException {
        root.put("a", "1.1.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertFalse(git.networkCalls(url("a")).isEmpty(), "a is raised above its lock: " + git.calls());
        assertFalse(git.networkCalls(url("d")).isEmpty(), "d is newly reached: " + git.calls());
        assertEquals(List.of(), git.networkCalls(url("b")));
        assertEquals(List.of(), git.networkCalls(url("c")), "c 1.0.0 is below its lock: " + git.calls());
        assertEquals(fullResolution(), r.lockfile().entries());
    }

    @Test
    void aTransitiveRequirementAboveTheLockIsReadFromItsHost() throws IOException {
        root.put("b", "1.1.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertFalse(git.networkCalls(url("b")).isEmpty(), git.calls().toString());
        assertFalse(git.networkCalls(url("c")).isEmpty(), "b 1.1.0 requires c 1.2.0, above the lock: " + git.calls());
        assertEquals(List.of(), git.networkCalls(url("a")));
        assertEquals("1.2.0", r.lockfile().find(path("c")).orElseThrow().version());
        assertEquals(fullResolution(), r.lockfile().entries());
    }

    @Test
    void aLowerVersionTaggedAfterTheMirrorWasWrittenIsReadFromItsHost() throws IOException {
        // A maintenance release below the locked 1.1.0, published after the mirror was written.
        GitFixture c = repos.get("c");
        c.git("checkout", "--quiet", "-b", "maintenance", "v1.0.0");
        c.file("NOTES.md", "backport\n");
        c.commit("backport");
        c.tag("v1.0.5");
        root.put("c", "1.0.5");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertTrue(git.networkCalls(url("c")).contains("ls-remote"), "the mirror lacks v1.0.5: " + git.calls());
        assertEquals("1.1.0", r.lockfile().find(path("c")).orElseThrow().version());
        assertEquals(fullResolution(), r.lockfile().entries());
    }

    @Test
    void aRepositoryReadFromItsHostIsNotAnsweredFromItsMirrorLaterInTheSameCommand() throws IOException {
        // c 1.0.0 now names a commit that also requires d. The root asks for c 1.2.0 first
        // (above the lock, so c is read from its host); a and b then require c 1.0.0 and 1.1.0
        // one level later. They must come from the same host read, not from the older mirror.
        GitFixture c = repos.get("c");
        c.manifest(GitFixture.packageManifest("c", requirement("d", "1.0.0")));
        c.commit("c 1.0.0 again");
        c.moveTag("v1.0.0");
        root.put("c", "1.2.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertTrue(r.lockfile().find(path("d")).isPresent(), r.lockfile().render());
        assertEquals(fullResolution(), r.lockfile().entries());
    }

    @Test
    void lockedFailsWithTheSameMessageWithoutReadingSettledHosts() throws IOException {
        root.remove("b");
        writeRoot();
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, true));
        assertEquals("ingot.lock is out of date: resolution changes " + path("c") + " 1.1.0 to 1.0.0, removes " + path("b")
                + ". Run `ingot lock` and commit the result.", e.getMessage());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void refreshReadsEveryPackageFromItsHost() throws IOException {
        root.put("e", "1.0.0");
        writeRoot();
        workspace().lock(false, true, true);
        for (String name : List.of("a", "b", "c", "e")) {
            assertTrue(git.networkCalls(url(name)).contains("ls-remote") || git.networkCalls(url(name)).contains("fetch"),
                    name + " was not read: " + git.calls());
        }
        assertTrue(git.networkCalls(url("c")).contains("ls-remote"), git.calls().toString());
    }

    @Test
    void aMovedTagOnAnUntouchedPackageIsLeftToRefresh() throws IOException {
        String locked = Lockfile.read(app).orElseThrow().find(path("c")).orElseThrow().commit();
        GitFixture c = repos.get("c");
        c.file("src/main/java/com/acme/c/V.java", "class V { /* backdoor */ }\n");
        c.commit("sneaky");
        c.moveTag("v1.1.0");

        root.put("e", "1.0.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertEquals(locked, r.lockfile().find(path("c")).orElseThrow().commit(), "the locked commit and its hash are kept");
        assertEquals(List.of(), git.networkCalls(url("c")));

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false, true));
        assertTrue(e.getMessage().startsWith("tag v1.1.0 of " + path("c") + " moved: "), e.getMessage());
    }

    @Test
    void aLockEntryTheMirrorDoesNotConfirmIsReadFromItsHost() throws IOException {
        // A hand-edited entry: c 1.1.0 now names the commit of c 1.0.0, with a matching hash.
        Lockfile lock = Lockfile.read(app).orElseThrow();
        String older = repos.get("c").git("rev-parse", "v1.0.0^{commit}").strip();
        LockEntry real = lock.find(path("c")).orElseThrow();
        Path lockFile = app.resolve(Lockfile.FILE_NAME);
        Files.writeString(lockFile, Files.readString(lockFile).replace(real.commit(), older));

        root.put("e", "1.0.0");
        writeRoot();
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().startsWith("tag v1.1.0 of " + path("c") + " moved: "), e.getMessage());
        assertTrue(git.networkCalls(url("c")).contains("ls-remote"), git.calls().toString());
    }

    @Test
    void anUntouchedRevisionIsAnsweredLocallyAndAChangedOneIsRead() throws IOException {
        String first = repos.get("e").git("rev-parse", "HEAD").strip();
        root.put("e", "rev:" + first);
        writeRoot();
        workspace().lock(false, true);
        git.reset();

        root.put("d", "1.0.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertEquals(List.of(), git.networkCalls(url("e")), git.calls().toString());
        assertEquals(fullResolution(), r.lockfile().entries());

        GitFixture e = repos.get("e");
        e.file("NOTES.md", "next\n");
        String second = e.commit("next");
        root.put("e", "rev:" + second);
        writeRoot();
        git.reset();
        r = workspace().lock(false, true);
        assertFalse(git.networkCalls(url("e")).isEmpty(), "a new revision is read from its host: " + git.calls());
        assertEquals(second, r.lockfile().find(path("e")).orElseThrow().commit());
    }

    @Test
    void aRevisionTheMirrorCannotReachIsReadFromItsHost() throws IOException {
        String commit = repos.get("e").git("rev-parse", "HEAD").strip();
        root.put("e", "rev:" + commit);
        writeRoot();
        workspace().lock(false, true);
        // Drop every ref of the mirror that reaches the commit: it is still cached, but no
        // branch or tag the host advertised reaches it any more (ING-29).
        Path home = tmp.resolve("home");
        GitSource probe = new GitSource(home, new GitRunner(), w -> {});
        assertTrue(probe.cached(new PackageRef(path("e"), url("e")), commit));
        Path mirror;
        try (Stream<Path> dirs = Files.list(home.resolve("git"))) {
            mirror = dirs.filter(Files::isDirectory)
                    .filter(m -> new GitRunner().run(m, List.of("cat-file", "-e", commit + "^{commit}")).exitCode() == 0)
                    .filter(m -> new GitRunner().run(m, List.of("for-each-ref", "--contains", commit)).out().contains("refs/"))
                    .findFirst().orElseThrow();
        }
        GitRunner.Result refs = new GitRunner().run(mirror, List.of("for-each-ref", "--format=%(refname)", "--contains", commit));
        for (String ref : refs.out().strip().split("\n")) {
            new GitRunner().check(mirror, List.of("update-ref", "-d", ref));
        }
        git.reset();

        root.put("d", "1.0.0");
        writeRoot();
        Workspace.LockResult r = workspace().lock(false, true);
        assertFalse(git.networkCalls(url("e")).isEmpty(), "reachability is checked against the host: " + git.calls());
        assertEquals(commit, r.lockfile().find(path("e")).orElseThrow().commit());
    }
}
