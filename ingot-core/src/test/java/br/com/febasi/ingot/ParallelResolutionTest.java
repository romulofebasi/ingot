package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.TracingGit;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-28: resolution, fetch and materialization run in parallel, and nothing observable
 * depends on the scheduling: the lock, the model, the warnings and the first error are the
 * ones a sequential run ({@code INGOT_JOBS=1}) produces.
 */
class ParallelResolutionTest {
    private static final int RUNS = 8;
    private static final java.util.concurrent.Executor THREADS = r -> br.com.febasi.ingot.parallel.Threads.start(r);

    @TempDir
    Path tmp;

    private final Map<String, GitFixture> repos = new LinkedHashMap<>();

    private static String path(String name) {
        return "example.com/acme/" + name;
    }

    private String requirement(String name, String version) {
        return "\"" + path(name) + "\" = { version = \"" + version + "\", git = \"" + url(name) + "\" }";
    }

    private String url(String name) {
        return tmp.resolve("repos").resolve(name).toUri().toString();
    }

    /** Commits a release of {@code name} that requires {@code deps} (name and version pairs). */
    private void release(String name, String version, String... deps) {
        GitFixture f = repos.computeIfAbsent(name, n -> GitFixture.create(tmp.resolve("repos").resolve(n)));
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < deps.length; i += 2) {
            lines.add(requirement(deps[i], deps[i + 1]));
        }
        f.manifest(GitFixture.packageManifest(name, lines.toArray(String[]::new)));
        f.file("src/main/java/com/acme/" + name.replace('-', '_') + "/V.java", "class V { String v = \"" + version + "\"; }\n");
        f.commit(name + " " + version);
        f.tag("v" + version);
    }

    /**
     * Four levels, sixteen packages: shared dependencies, a diamond that raises a minimum,
     * two visited versions of one package with different requirements, and a revision.
     */
    private Path graph() throws IOException {
        for (int i = 0; i < 6; i++) {
            release("leaf" + i, "1.0.0");
            release("leaf" + i, "1.2.0");
        }
        release("mid0", "1.0.0", "leaf0", "1.0.0", "leaf1", "1.0.0");
        release("mid1", "1.0.0", "leaf1", "1.2.0", "leaf2", "1.0.0");
        release("mid2", "1.0.0", "leaf3", "1.0.0");
        release("mid2", "1.1.0", "leaf4", "1.0.0");
        release("mid3", "1.0.0", "leaf5", "1.0.0", "leaf0", "1.2.0");
        release("top0", "1.0.0", "mid0", "1.0.0", "mid1", "1.0.0");
        release("top1", "1.0.0", "mid2", "1.0.0", "mid1", "1.0.0");
        release("top2", "1.0.0", "mid2", "1.1.0", "mid3", "1.0.0");
        release("pinned", "1.0.0", "leaf2", "1.2.0");
        String pinned = repos.get("pinned").git("rev-parse", "HEAD").strip();
        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n"
                + requirement("top0", "1.0.0") + "\n" + requirement("top1", "1.0.0") + "\n" + requirement("top2", "1.0.0") + "\n"
                + "\"" + path("pinned") + "\" = { rev = \"" + pinned + "\", git = \"" + url("pinned") + "\" }\n");
        return app;
    }

    /** What a run printed and produced. */
    private record Run(String lock, String model, List<String> warnings) {}

    private Run run(Path app, Path home, GitRunner git, int jobs, boolean refresh) {
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        Workspace w = new Workspace(app, new GitSource(home, git, warnings::add), Parallel.jobs(jobs));
        w.lock(false, true, refresh);
        String model = Json.write(w.model(true, refresh));
        try {
            return new Run(Files.readString(app.resolve(Lockfile.FILE_NAME)), model, List.copyOf(warnings));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void delete(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    @Test
    void lockAndModelAreTheSameAtEveryJobCountAndScheduling() throws IOException {
        Path app = graph();
        Path home = tmp.resolve("home");
        Run sequential = run(app, home, new GitRunner(), 1, false);
        Run refreshed = run(app, home, new GitRunner(), 1, true);
        assertTrue(sequential.lock().contains(path("leaf4")), sequential.lock());
        assertTrue(sequential.lock().contains("version = \"1.2.0\""), sequential.lock());
        assertEquals(List.of(), sequential.warnings());

        TracingGit slow = TracingGit.create(tmp.resolve("bin"), 40);
        int[] jobs = {2, 4, 16};
        for (int i = 0; i < RUNS; i++) {
            delete(home);
            Files.delete(app.resolve(Lockfile.FILE_NAME));
            assertEquals(sequential, run(app, home, slow.runner(), jobs[i % jobs.length], false), "cold run " + i);
            assertEquals(refreshed, run(app, home, slow.runner(), jobs[i % jobs.length], true), "refresh run " + i);
        }
    }

    @Test
    void warningsKeepTheOrderOfASequentialRun() throws IOException {
        Path app = graph();
        Path home = tmp.resolve("home");
        run(app, home, new GitRunner(), 1, false);
        // Several hosts become unreachable: tags come from the mirrors, each with a warning.
        for (String gone : List.of("mid1", "leaf3", "top2", "leaf0", "leaf5")) {
            Files.move(tmp.resolve("repos").resolve(gone), tmp.resolve("repos").resolve(gone + ".away"));
        }
        Run sequential = run(app, home, new GitRunner(), 1, true);
        // One warning per host: an unreachable host is not asked again for the cached commits (ING-29).
        assertEquals(5, sequential.warnings().size(), String.join("\n", sequential.warnings()));
        TracingGit slow = TracingGit.create(tmp.resolve("bin"), 40);
        for (int i = 0; i < RUNS; i++) {
            assertEquals(sequential.warnings(), run(app, home, slow.runner(), 16, true).warnings(), "run " + i);
        }
    }

    @Test
    void theFirstErrorIsTheOneASequentialRunMeetsAndNothingKeepsRunning() throws IOException {
        Path app = graph();
        // top1 now needs three things that fail: two repositories that do not exist, and a tag
        // that does not exist. Listing tags fails for both repositories, in either order in time.
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml")).replace(
                requirement("top1", "1.0.0"), requirement("top1", "1.0.0") + "\n"
                        + requirement("missing-a", "1.0.0") + "\n" + requirement("missing-b", "1.0.0") + "\n"
                        + requirement("leaf0", "9.0.0")));
        Path home = tmp.resolve("home");
        String sequential = assertThrows(IngotException.class, () -> run(app, home, new GitRunner(), 1, false)).getMessage();
        assertTrue(sequential.startsWith("cannot list the tags of " + path("missing-a")), sequential);

        TracingGit slow = TracingGit.create(tmp.resolve("bin"), 60);
        // Processes this JVM already had (a console host on Windows) are not the command's.
        java.util.Set<Long> earlier = ProcessHandle.current().descendants().map(ProcessHandle::pid)
                .collect(java.util.stream.Collectors.toSet());
        for (int i = 0; i < RUNS; i++) {
            delete(home);
            String parallel = assertThrows(IngotException.class, () -> run(app, home, slow.runner(), 16, false)).getMessage();
            assertEquals(sequential, parallel, "run " + i);
            assertEquals(0, ProcessHandle.current().descendants().filter(ProcessHandle::isAlive).filter(h -> !earlier.contains(h.pid()))
                    .count(), "no git process outlives the failed command");
        }
    }

    @Test
    void aMissingTagFoundAfterAnEarlierManifestWinsOverALaterManifestThatFailedFirst() throws IOException {
        Path app = graph();
        // needy 1.0.0 is read first and requires a tag that does not exist; leaf1 1.3.0, read
        // in the same level, is not an Ingot package. A sequential run meets the tag first.
        release("needy", "1.0.0", "leaf3", "1.1.0");
        GitFixture leaf1 = repos.get("leaf1");
        Files.delete(leaf1.directory().resolve("ingot.toml"));
        leaf1.commit("not a package");
        leaf1.tag("v1.3.0");
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n"
                + requirement("needy", "1.0.0") + "\n" + requirement("leaf1", "1.3.0") + "\n");
        Path home = tmp.resolve("home");
        String sequential = assertThrows(IngotException.class, () -> run(app, home, new GitRunner(), 1, false)).getMessage();
        assertEquals("root -> " + path("needy") + "@1.0.0 requires " + path("leaf3")
                + " 1.1.0, but tag v1.1.0 does not exist; available: 1.0.0, 1.2.0", sequential);
        TracingGit slow = TracingGit.create(tmp.resolve("bin"), 40);
        for (int i = 0; i < RUNS; i++) {
            delete(home);
            assertEquals(sequential, assertThrows(IngotException.class, () -> run(app, home, slow.runner(), 16, false)).getMessage());
        }
    }

    @Test
    void noMoreThanTheLimitOfGitProcessesRunAtOnce() throws IOException {
        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        StringBuilder deps = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            release("wide" + i, "1.0.0");
            deps.append(requirement("wide" + i, "1.0.0")).append('\n');
        }
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + deps);
        TracingGit slow = TracingGit.create(tmp.resolve("bin"), 80);
        for (int jobs : new int[] {1, 3}) {
            delete(tmp.resolve("home"));
            slow.reset();
            run(app, tmp.resolve("home"), slow.runner(), jobs, true);
            // The cat-file reader of each mirror stays open, idle between reads, for the whole
            // command (ING-56); it only works for an operation that holds one of the jobs.
            int peak = slow.maxConcurrent(subcommand -> !subcommand.equals("cat-file"));
            assertTrue(peak <= jobs, "jobs " + jobs + ", peak " + peak);
            assertTrue(jobs == 1 || peak >= 2, "jobs " + jobs + " should run git concurrently, peak " + peak);
            assertTrue(slow.maxConcurrent(subcommand -> subcommand.equals("cat-file")) <= 12, "one reader per mirror at most");
        }
    }

    @Test
    void separateSourcesSharingOneHomeAtOnceAgree() throws Exception {
        Path app = graph();
        Run reference = run(app, tmp.resolve("reference-home"), new GitRunner(), 1, false);
        Path home = tmp.resolve("home");
        int n = 6;
        for (boolean refresh : new boolean[] {false, true}) {
            CountDownLatch go = new CountDownLatch(1);
            List<CompletableFuture<Run>> runs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Path copy = tmp.resolve("app" + i);
                Files.createDirectories(copy);
                Files.copy(app.resolve("ingot.toml"), copy.resolve("ingot.toml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                runs.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        go.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    return run(copy, home, new GitRunner(), 4, refresh);
                }, THREADS));
            }
            go.countDown();
            for (CompletableFuture<Run> r : runs) {
                Run got = r.get(120, TimeUnit.SECONDS);
                assertEquals(reference.lock(), got.lock());
                assertEquals(List.of(), got.warnings());
            }
        }
        assertNoLeftovers(home);
        Workspace check = new Workspace(app, new GitSource(home, new GitRunner(), w -> {}).verifying(), Parallel.jobs(1));
        assertEquals(reference.lock(), check.lock(false, false, true).lockfile().render());
    }

    @Test
    void processesSharingOneHomeAtOnceAgree() throws Exception {
        Path app = graph();
        Run reference = run(app, tmp.resolve("reference-home"), new GitRunner(), 1, false);
        Path home = tmp.resolve("home");
        List<Process> processes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Path copy = tmp.resolve("app" + i);
            Files.createDirectories(copy);
            Files.copy(app.resolve("ingot.toml"), copy.resolve("ingot.toml"));
            processes.add(java(SharedHomeMain.class.getName(), copy.toString(), home.toString()).start());
        }
        for (Process p : processes) {
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(p.waitFor(120, TimeUnit.SECONDS));
            assertEquals(0, p.exitValue(), out + err);
            assertEquals(reference.lock(), out);
            assertEquals("", err);
        }
        assertNoLeftovers(home);
    }

    @Test
    void aFetchWaitsWhileAnotherProcessHoldsTheMirrorLock() throws Exception {
        Path app = graph();
        Path home = tmp.resolve("home");
        Run reference = run(app, home, new GitRunner(), 4, false);
        List<String> locks;
        try (Stream<Path> files = Files.list(home.resolve("git"))) {
            locks = files.filter(f -> f.getFileName().toString().endsWith(".git.lock")).map(Path::toString).sorted().toList();
        }
        assertEquals(repos.size(), locks.size(), "one lock file per mirror");
        // Without their mirrors, fetch --refresh must create every one of them under its lock.
        for (String lock : locks) {
            delete(Path.of(lock.substring(0, lock.length() - ".lock".length())));
        }

        List<String> args = new ArrayList<>(List.of(HoldLocksMain.class.getName()));
        args.addAll(locks);
        Process holder = java(args.toArray(String[]::new)).start();
        try {
            BufferedReader ready = new BufferedReader(new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
            assertEquals("locked", ready.readLine());
            // fetch --refresh creates every missing mirror, which needs its lock.
            Workspace w = new Workspace(app, new GitSource(home, new GitRunner(), m -> {}), Parallel.jobs(4));
            CompletableFuture<Integer> refresh = CompletableFuture.supplyAsync(() -> w.fetch(true).size(), THREADS);
            assertThrows(TimeoutException.class, () -> refresh.get(1500, TimeUnit.MILLISECONDS),
                    "a fetch must wait for the lock held by the other process");
            holder.getOutputStream().close();
            assertTrue(holder.waitFor(30, TimeUnit.SECONDS));
            assertEquals(Lockfile.read(app).orElseThrow().entries().size(), refresh.get(60, TimeUnit.SECONDS));
            assertEquals(reference.lock(), Files.readString(app.resolve(Lockfile.FILE_NAME)));
        } catch (ExecutionException e) {
            throw new AssertionError(e.getCause());
        } finally {
            holder.destroyForcibly();
        }
    }

    private static void assertNoLeftovers(Path home) throws IOException {
        for (String dir : List.of("git", "src")) {
            try (Stream<Path> files = Files.list(home.resolve(dir))) {
                List<String> tmp = files.map(f -> f.getFileName().toString()).filter(n -> n.contains(".tmp-")).toList();
                assertEquals(List.of(), tmp, "temporary directories left in " + dir);
            }
        }
    }

    /** A JVM with the test class path running {@code main} with {@code args}. */
    private static ProcessBuilder java(String... mainAndArgs) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ProcessHandle.current().info().command().orElse("java"));
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.addAll(List.of(mainAndArgs));
        return new ProcessBuilder(cmd);
    }
}
