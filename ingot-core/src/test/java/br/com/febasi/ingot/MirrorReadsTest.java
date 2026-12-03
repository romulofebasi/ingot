package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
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

    private static void assertNoGitLeft() {
        List<ProcessHandle> alive = ProcessHandle.current().children().filter(ProcessHandle::isAlive).toList();
        assertEquals(List.of(), alive.stream().map(h -> h.pid() + " " + h.info().commandLine().orElse("?")).toList(),
                "no git process outlives the command");
    }

    @Test
    void aColdLockReadsEachMirrorThroughOneProcess() throws IOException {
        Path app = graph();
        int repositories = repos.size();
        for (int jobs : new int[] {1, 4}) {
            CountingGit git = CountingGit.create(tmp.resolve("bin-" + jobs));
            Files.deleteIfExists(app.resolve(Lockfile.FILE_NAME));
            Workspace w = new Workspace(app, new GitSource(tmp.resolve("home-" + jobs), git.runner(), m -> {}), Parallel.jobs(jobs));
            w.lock(false, true);
            assertEquals(Map.of("cat-file", repositories, "fetch", repositories, "for-each-ref", repositories, "init", repositories),
                    counts(git), "jobs " + jobs + ", calls: " + git.calls());
            assertNoGitLeft();
        }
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
