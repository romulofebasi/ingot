package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.parallel.Batch;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-56: the long-lived {@code git cat-file --batch} reader of a mirror. */
class CatFileTest {
    @TempDir
    Path tmp;

    private GitFixture repo() {
        GitFixture repo = GitFixture.create(tmp.resolve("repo"));
        repo.manifest(GitFixture.packageManifest("money"));
        repo.file("src/Money.java", "class Money {}\n");
        repo.commit("first");
        repo.tag("v1.0.0");
        return repo;
    }

    /**
     * A git that never answers: every command starts a helper and both sleep, so a kill must end
     * the whole process tree. A Java program, so it runs as a native process on every system.
     */
    private GitRunner silent() throws IOException {
        Path program = tmp.resolve("SilentGit.java");
        Path java = Path.of(System.getProperty("java.home"), "bin", Shell.WINDOWS ? "java.exe" : "java");
        Files.writeString(program, """
                public class SilentGit {
                    public static void main(String[] args) throws Exception {
                        if (args.length == 0 || !args[0].equals("helper")) {
                            new ProcessBuilder(%s, %s, "helper").start();
                        }
                        Thread.sleep(60_000);
                    }
                }
                """.formatted(quoted(java.toString()), quoted(program.toString())));
        return new GitRunner(List.of(java.toString(), program.toString()));
    }

    private static String quoted(String s) {
        return "\"" + s.replace("\\", "\\\\") + "\"";
    }

    /** Children of this JVM that were alive before the test, which it did not start (a console host on Windows). */
    private final java.util.Set<Long> earlier = ProcessHandle.current().children().map(ProcessHandle::pid)
            .collect(java.util.stream.Collectors.toSet());

    private List<ProcessHandle> aliveChildren() {
        return ProcessHandle.current().children().filter(ProcessHandle::isAlive).filter(h -> !earlier.contains(h.pid())).toList();
    }

    @Test
    void answersInRequestOrderAndReportsWhatIsMissing() {
        GitFixture repo = repo();
        String commit = repo.git("rev-parse", "HEAD").strip();
        try (CatFile reader = CatFile.start(new GitRunner(), repo.directory())) {
            List<CatFile.GitObject> answers = reader.read(List.of("v1.0.0^{commit}", "HEAD:no/such/file", "HEAD:src/Money.java",
                    "0000000000000000000000000000000000000000"));
            assertEquals(commit, answers.get(0).oid());
            assertEquals("commit", answers.get(0).type());
            assertNull(answers.get(1));
            assertEquals("blob", answers.get(2).type());
            assertArrayEquals("class Money {}\n".getBytes(StandardCharsets.UTF_8), answers.get(2).content());
            assertNull(answers.get(3));
            assertEquals("tree", reader.read("HEAD^{tree}").type(), "the same process answers again");
        }
        assertEquals(List.of(), aliveChildren(), "close ends git");
    }

    @Test
    void aLargeRequestDoesNotStall() {
        GitFixture repo = repo();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            big.append("line ").append(i).append('\n');
        }
        repo.file("big.txt", big.toString());
        repo.commit("big");
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            names.add("HEAD:big.txt");
        }
        try (CatFile reader = CatFile.start(new GitRunner(), repo.directory())) {
            List<CatFile.GitObject> answers = reader.read(names);
            assertEquals(20_000, answers.size());
            assertEquals(big.length(), answers.get(19_999).content().length);
        }
    }

    @Test
    void anInterruptedReadKillsGitAndBreaksTheReader() throws Exception {
        CatFile reader = CatFile.start(silent(), tmp);
        try {
            CompletableFuture<Throwable> failure = new CompletableFuture<>();
            Thread t = br.com.febasi.ingot.parallel.Threads.start(() -> {
                try {
                    reader.read("HEAD");
                    failure.complete(null);
                } catch (Throwable e) {
                    failure.complete(Thread.currentThread().isInterrupted() ? e : new AssertionError("interrupt status lost", e));
                }
            });
            Thread.sleep(200);
            t.interrupt();
            Throwable e = failure.get(10, TimeUnit.SECONDS);
            assertTrue(e instanceof IngotException, String.valueOf(e));
            assertTrue(reader.broken());
            assertEquals(List.of(), aliveChildren(), "git was killed");
            assertThrows(IngotException.class, () -> reader.read("HEAD"), "a broken reader does not answer");
        } finally {
            reader.close();
        }
    }

    @Test
    void closingABatchKillsAReadInFlight() throws Exception {
        CatFile reader = CatFile.start(silent(), tmp);
        try {
            long start = System.nanoTime();
            try (Batch<Object> batch = Parallel.jobs(2).start(List.of(1), i -> "u", i -> reader.read("HEAD"))) {
                Thread.sleep(200);
                assertEquals(1, batch.size());
            }
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "the batch closed without waiting for git");
            assertEquals(List.of(), aliveChildren());
        } finally {
            reader.close();
        }
    }

    @Test
    void closeKillsAGitThatDoesNotExit() throws Exception {
        CatFile reader = CatFile.start(silent(), tmp);
        reader.close();
        assertEquals(List.of(), aliveChildren());
        assertTrue(reader.broken());
    }

    @Test
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    void aSessionKeepsOneReaderPerMirrorAndCloseEndsIt() {
        GitFixture repo = repo();
        String commit = repo.git("rev-parse", "HEAD").strip();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        GitSource source = new GitSource(tmp.resolve("home"), git.runner(), m -> {});
        source.versions(ref);
        git.reset();
        try (PackageSource.Session outer = source.session()) {
            try (PackageSource.Session inner = source.offline().orElseThrow().session()) {
                source.manifest(ref, commit);
                source.offline().orElseThrow().manifest(ref, commit);
            }
            source.materialize(ref, "1.0.0", commit);
            assertTrue(source.cached(ref, commit));
            assertEquals(List.of("cat-file"), git.calls(), "nested sessions and views share one reader");
            assertEquals(1, aliveChildren().size(), "the reader stays open until the last session closes");
        }
        assertEquals(List.of(), aliveChildren());
        git.reset();
        assertTrue(source.cached(ref, commit));
        assertTrue(source.cached(ref, commit));
        assertEquals(List.of("cat-file", "cat-file"), git.calls(), "outside a session each read has its own process");
        assertEquals(List.of(), aliveChildren());
    }

    @Test
    void treesAreReadAsLsTreeListsThem() throws Exception {
        GitFixture repo = GitFixture.create(tmp.resolve("tree"));
        repo.manifest(GitFixture.packageManifest("tree"));
        // Names that sort differently as files and as directories, nesting, an executable, a link.
        repo.file("a.b", "1\n").file("a/b/c.txt", "2\n").file("a-b", "3\n").file("a0", "4\n").file("z/y/x/w.txt", "5\n");
        repo.executable("bin/run.sh", "#!/bin/sh\n");
        Files.createSymbolicLink(repo.directory().resolve("link"), Path.of("a/b/c.txt"));
        String first = repo.commit("tree");
        // A submodule entry, which is not part of the sources.
        repo.git("update-index", "--add", "--cacheinfo", "160000," + first + ",vendor/sub");
        repo.git("commit", "--quiet", "-m", "submodule");
        repo.tag("v1.0.0");
        String commit = repo.git("rev-parse", "HEAD").strip();
        assertTrue(repo.git("ls-tree", "-r", commit).contains("160000 commit"), "the fixture has a submodule entry");

        PackageRef ref = new PackageRef("example.com/acme/tree", repo.url());
        GitSource source = new GitSource(tmp.resolve("home"), new GitRunner(), m -> {});
        Materialized m = source.materialize(ref, "1.0.0", commit);

        List<String> expected = new ArrayList<>();
        for (String entry : repo.git("ls-tree", "-r", "-z", commit).split("\0")) {
            if (!entry.isEmpty() && entry.split(" ")[1].equals("blob")) {
                expected.add(entry.substring(entry.indexOf('\t') + 1));
            }
        }
        List<String> written;
        try (Stream<Path> walk = Files.walk(m.directory())) {
            written = walk.filter(p -> !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .map(p -> m.directory().relativize(p).toString().replace('\\', '/')).sorted().toList();
        }
        assertEquals(expected.stream().sorted().toList(), written);
        assertTrue(Files.isExecutable(m.directory().resolve("bin/run.sh")));
        assertTrue(Files.isSymbolicLink(m.directory().resolve("link")));
        assertEquals(ContentHash.ofDirectory(m.directory()), m.hash());
    }
}
