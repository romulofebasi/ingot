package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-56: a command reads each mirror through one {@code git cat-file --batch} process, for
 * its commit checks, manifests and trees alike, and no git process outlives the command.
 */
class MirrorReadsTest {
    @TempDir
    Path tmp;

    private final Map<String, GitFixture> repos = new LinkedHashMap<>();

    private static String path(String name) {
        return "example.com/acme/" + name;
    }

    private String url(String name) {
        return tmp.resolve("repos").resolve(name).toUri().toString();
    }

    private String requirement(String name, String version) {
        return "\"" + path(name) + "\" = { version = \"" + version + "\", git = \"" + url(name) + "\" }";
    }

    /** A release of {@code name} with nested directories, requiring {@code deps} (name and version pairs). */
    private void release(String name, String version, String... deps) {
        GitFixture f = repos.computeIfAbsent(name, n -> GitFixture.create(tmp.resolve("repos").resolve(n)));
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < deps.length; i += 2) {
            lines.add(requirement(deps[i], deps[i + 1]));
        }
        f.manifest(GitFixture.packageManifest(name, lines.toArray(String[]::new)));
        f.file("src/main/java/com/acme/" + name + "/V.java", "class V { String v = \"" + version + "\"; }\n");
        f.file("src/main/resources/" + name + "/deep/er/r.txt", version + "\n");
        f.commit(name + " " + version);
        f.tag("v" + version);
    }

    /**
     * Five repositories over three levels. {@code mid} is required at two versions, so two of
     * its manifests are read, and the leaf at two versions as well.
     */
    private Path graph() throws IOException {
        release("leaf", "1.0.0");
        release("leaf", "1.1.0");
        release("mid", "1.0.0", "leaf", "1.0.0");
        release("mid", "1.1.0", "leaf", "1.1.0");
        release("side", "1.0.0", "leaf", "1.0.0");
        release("top", "1.0.0", "mid", "1.0.0", "side", "1.0.0");
        release("other", "1.0.0", "mid", "1.1.0");
        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + requirement("top", "1.0.0")
                + "\n" + requirement("other", "1.0.0") + "\n");
        return app;
    }

    private static Map<String, Integer> counts(CountingGit git) {
        Map<String, Integer> out = new TreeMap<>();
        git.calls().forEach(c -> out.merge(c, 1, Integer::sum));
        return out;
    }

    /** Children of this JVM that were alive before the test, which it did not start (a console host on Windows). */
    private final java.util.Set<Long> earlier = ProcessHandle.current().children().map(ProcessHandle::pid)
            .collect(java.util.stream.Collectors.toSet());

    private void assertNoGitLeft() {
        List<ProcessHandle> alive = ProcessHandle.current().children().filter(ProcessHandle::isAlive)
                .filter(h -> !earlier.contains(h.pid())).toList();
        assertEquals(List.of(), alive.stream().map(h -> h.pid() + " " + h.info().commandLine().orElse("?")).toList(),
                "no git process outlives the command");
    }

    /**
     * Per repository one fetch, which creates the mirror and reports its tags, and one reader;
     * per home one {@code git init}, for the empty repository new mirrors are copied from.
     */
    @Test
    void aColdLockStartsTwoProcessesPerRepository() throws IOException {
        Path app = graph();
        int repositories = repos.size();
        for (int jobs : new int[] {1, 4}) {
            CountingGit git = CountingGit.create(tmp.resolve("bin-" + jobs));
            Files.deleteIfExists(app.resolve(Lockfile.FILE_NAME));
            Workspace w = new Workspace(app, new GitSource(tmp.resolve("home-" + jobs), git.runner(), m -> {}), Parallel.jobs(jobs));
            w.lock(false, true);
            assertEquals(Map.of("cat-file", repositories, "fetch", repositories, "init", 1), counts(git),
                    "jobs " + jobs + ", calls: " + git.calls());
            assertNoGitLeft();
        }
    }

    @Test
    void aHomeMakesItsEmptyRepositoryOnce() throws IOException {
        Path app = graph();
        Path home = tmp.resolve("home");
        new Workspace(app, new GitSource(home, new GitRunner(), m -> {}), Parallel.jobs(4)).lock(false, true);
        // A new package later: its mirror is copied from the empty repository the home already has.
        release("late", "1.0.0");
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml")) + requirement("late", "1.0.0") + "\n");
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        new Workspace(app, new GitSource(home, git.runner(), m -> {}), Parallel.jobs(4)).lock(false, true);
        assertEquals(0, git.calls().stream().filter("init"::equals).count(), "calls: " + git.calls());
        assertEquals(List.of("fetch"), git.networkCalls(url("late")));
    }

    @Test
    void aWarmLockListsEachHostOnceAndReadsEachMirrorThroughOneProcess() throws IOException {
        Path app = graph();
        Path home = tmp.resolve("home");
        new Workspace(app, new GitSource(home, new GitRunner(), m -> {}), Parallel.jobs(4))
                .lock(false, true);
        Files.delete(app.resolve(Lockfile.FILE_NAME));
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        new Workspace(app, new GitSource(home, git.runner(), m -> {}), Parallel.jobs(4)).lock(false, true);
        assertEquals(Map.of("cat-file", repos.size(), "ls-remote", repos.size()), counts(git), "calls: " + git.calls());
        assertNoGitLeft();
    }

    /** A git older than 2.41, which has no {@code fetch --porcelain}: the mirror is listed instead. */
    private GitRunner gitWithoutPorcelain(Path dir, Path log) throws IOException {
        Files.createDirectories(dir);
        Path script = dir.resolve("old-git");
        Files.writeString(script, "#!/bin/sh\nprintf '%s\\n' \"$1\" >> '" + Shell.path(log) + "'\nfor a in \"$@\"; do\n"
                + "  if [ \"$a\" = --porcelain ]; then echo \"error: unknown option \\`porcelain'\" >&2; exit 129; fi\ndone\n"
                + "exec git \"$@\"\n");
        assertTrue(script.toFile().setExecutable(true));
        return Shell.runner(script);
    }

    @Test
    void aGitWithoutPorcelainFetchGetsTheSameLock() throws IOException {
        Path app = graph();
        repos.get("leaf").annotatedTag("v1.2.0");
        new Workspace(app, new GitSource(tmp.resolve("home"), new GitRunner(), m -> {}), Parallel.jobs(4)).lock(false, true);
        String expected = Files.readString(app.resolve(Lockfile.FILE_NAME));
        Files.delete(app.resolve(Lockfile.FILE_NAME));
        Path log = tmp.resolve("old-git.log");
        GitRunner old = gitWithoutPorcelain(tmp.resolve("old"), log);
        new Workspace(app, new GitSource(tmp.resolve("old-home"), old, m -> {}), Parallel.jobs(1)).lock(false, true);
        assertEquals(expected, Files.readString(app.resolve(Lockfile.FILE_NAME)));
        List<String> calls = Files.readAllLines(log);
        assertEquals(repos.size() + 1, calls.stream().filter("fetch"::equals).count(), "one refused, then one per mirror: " + calls);
        assertEquals(repos.size(), calls.stream().filter("for-each-ref"::equals).count(), "calls: " + calls);
    }

    @Test
    void tagsReadAtCreationArePeeledLikeTheHostListsThem() throws IOException {
        GitFixture repo = GitFixture.create(tmp.resolve("tags"));
        repo.manifest(GitFixture.packageManifest("tags"));
        repo.commit("first");
        repo.tag("v1.0.0").annotatedTag("v1.1.0");
        repo.file("a.txt", "a\n");
        repo.commit("second");
        repo.annotatedTag("v1.2.0");
        PackageRef ref = new PackageRef("example.com/acme/tags", repo.url());
        Map<String, String> expected = new TreeMap<>();
        for (String tag : List.of("v1.0.0", "v1.1.0", "v1.2.0")) {
            expected.put(tag, repo.git("rev-parse", tag + "^{}").strip());
        }
        for (GitRunner git : List.of(new GitRunner(), gitWithoutPorcelain(tmp.resolve("old"), tmp.resolve("old.log")))) {
            Path home = tmp.resolve("home-" + expected.size() + "-" + git.hashCode());
            Map<String, String> listed = new TreeMap<>();
            new GitSource(home, git, m -> {}).versions(ref).forEach(v -> listed.put(v.tag(), v.commit()));
            assertEquals(expected, listed);
        }
    }

    @Test
    void aFailingCommandLeavesNoGitProcess() throws IOException {
        Path app = graph();
        // A required version whose manifest is broken: resolution fails after reading other mirrors.
        GitFixture side = repos.get("side");
        side.manifest("[package]\nname = \"side\"\nversion = \n");
        side.commit("broken");
        side.tag("v1.0.1");
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + requirement("top", "1.0.0")
                + "\n" + requirement("side", "1.0.1") + "\n");
        for (int jobs : new int[] {1, 4}) {
            Workspace w = new Workspace(app, new GitSource(tmp.resolve("home-" + jobs), new GitRunner(),
                    m -> {}), Parallel.jobs(jobs));
            assertThrows(IngotException.class, () -> w.lock(false, true));
            assertNoGitLeft();
        }
    }
}
