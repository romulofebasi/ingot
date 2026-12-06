package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.source.TagSignature;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import br.com.febasi.ingot.trust.SshKeys;
import br.com.febasi.ingot.trust.TrustPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-50 review: a verifier that hangs is stopped, and the tag is refused, never accepted. */
class TagVerifierTimeoutTest {
    /**
     * The timeouts tried in turn until the sleeper was seen running before it could be killed
     * (ING-80). Two JVMs start before the sleeper writes its pid; the last one leaves a slow
     * runner time for that, and costs nothing when an earlier one is enough.
     */
    private static final List<Duration> TIMEOUTS = List.of(Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(8),
            Duration.ofSeconds(16));

    @TempDir
    Path tmp;

    @Test
    void aHangingVerifierIsKilledAndTheTagRefused() throws Exception {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        // Not closed with try-with-resources, which would wait for a verifier that never returns.
        ExecutorService runner = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "verifier");
            t.setDaemon(true);
            return t;
        });
        List<ProcessHandle> seen = new ArrayList<>();
        try (SigningKeys keys = SigningKeys.in(tmp.resolve("keys"))) {
            SigningKeys.SshKey alice = keys.ssh("alice");
            GitFixture repo = GitFixture.create(tmp.resolve("repo"));
            repo.commit("first");
            keys.signTag(repo, "v1.0.0", alice);
            String oid = repo.git("rev-parse", "v1.0.0").strip();
            SshKeys.Key key = SshKeys.parse(alice.publicLine());
            TrustPolicy.Signer signer = new TrustPolicy.Signer("alice", TrustPolicy.Kind.SSH, "ssh:" + key.fingerprint(),
                    key.line().getBytes(StandardCharsets.US_ASCII), "ingot.toml");

            for (int attempt = 0; attempt < TIMEOUTS.size(); attempt++) {
                Duration timeout = TIMEOUTS.get(attempt);
                Path pid = tmp.resolve("sleeper-" + attempt + ".pid");
                Path hang = helper(attempt, pid);

                long start = System.nanoTime();
                Future<TagSignature> verifying = runner.submit(() -> TagVerifier.verify(new GitRunner(), tmp.resolve("home/tmp"),
                        repo.directory().resolve(".git"), oid, TagVerifier.Kind.SSH, List.of(signer),
                        new TagVerifier.Programs("gpg", hang.toString()), timeout));
                // The sleeper is looked up while it cannot have been killed yet: the kill comes
                // `timeout` after git started, which is after `start`. Its handle names that
                // process only, and is not alive once it ended even when Windows hands its pid to
                // a new process right away (ING-104).
                Optional<ProcessHandle> sleeper = sleeper(pid, start + timeout.toNanos(), verifying);
                sleeper.ifPresent(seen::add);
                // Bounded, so a verifier that is never stopped fails the test instead of hanging the build.
                TagSignature s = verifying.get(timeout.plusSeconds(60).toMillis(), TimeUnit.MILLISECONDS);
                Duration took = Duration.ofNanos(System.nanoTime() - start);

                assertEquals(TagSignature.Status.UNTRUSTED, s.status(), s.toString());
                assertTrue(s.detail().contains("timed out after " + timeout.toSeconds() + " s"), s.detail());
                assertTrue(took.compareTo(timeout.plusSeconds(13)) < 0, "took " + took);
                // No handle means the sleeper had not started when the kill could come (a loaded
                // machine started git or the helper late): nothing was proven, so try again with a
                // longer timeout.
                if (sleeper.isPresent()) {
                    assertTrue(gone(sleeper.get()), "the sleeping helper still runs: " + sleeper.get().info());
                    return;
                }
            }
            fail("the verifier helper never started within " + TIMEOUTS.get(TIMEOUTS.size() - 1).toSeconds() + " s, so its kill was never observed");
        } finally {
            runner.shutdownNow();
            // A sleeper the kill missed would otherwise outlive the test, on a failure.
            seen.forEach(ProcessHandle::destroyForcibly);
        }
    }

    /**
     * A verifier that hangs: a script that becomes a JVM ({@code exec}), which starts a second JVM,
     * the sleeper, and waits for it. The sleeper is a grandchild of git, so the test sees git's
     * whole process tree killed, not only its direct child. It writes its own pid, which Java
     * reports as the system's pid on every system.
     *
     * <p>The sleeper is not started by the shell (ING-104): a process that Git for Windows' shell
     * starts has, for Windows, a parent that already exited, so no process tree reaches it, and the
     * shell's {@code $$} is its own pid, not Windows'. A JVM starts its children with Windows' own
     * calls, so they stay in git's tree.
     */
    private Path helper(int attempt, Path pid) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path classes = Path.of(Sleeper.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path hang = tmp.resolve("hanging-ssh-keygen-" + attempt);
        Files.writeString(hang, "#!/bin/sh\nexec " + quote(java) + " -cp " + quote(classes) + " " + quote(Sleeper.class.getName()) + " "
                + quote(pid) + "\n", StandardCharsets.UTF_8);
        assertTrue(hang.toFile().setExecutable(true));
        return hang;
    }

    private static String quote(Path p) {
        return quote(p.toString());
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /**
     * The handle on the process whose pid {@code file} holds, taken before {@code deadline} (a
     * {@link System#nanoTime} value) while {@code verifying} runs. Empty when the pid was not there
     * in time. Fails when it was but names no running process: such a pid proves nothing.
     */
    private static Optional<ProcessHandle> sleeper(Path file, long deadline, Future<?> verifying) throws Exception {
        while (!verifying.isDone() && System.nanoTime() < deadline) {
            if (Files.exists(file)) {
                long pid = Long.parseLong(Files.readString(file).strip());
                Optional<ProcessHandle> handle = ProcessHandle.of(pid);
                if (System.nanoTime() >= deadline) {
                    return Optional.empty();
                }
                assertTrue(handle.isPresent(), "the sleeper wrote pid " + pid + ", which names no running process");
                return handle;
            }
            Thread.sleep(10);
        }
        return Optional.empty();
    }

    /**
     * Whether {@code process} has ended within a few seconds. A killed process whose parent was
     * killed too is reaped by the system some time later; until then Linux lists it as a zombie,
     * which runs nothing.
     */
    private static boolean gone(ProcessHandle process) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive() || zombie(process.pid())) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }

    private static boolean zombie(long pid) {
        try {
            String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"));
            int close = stat.lastIndexOf(')');
            return close > 0 && stat.length() > close + 2 && stat.charAt(close + 2) == 'Z';
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /**
     * The JVMs of the hanging verifier. With one argument, the pid file, it starts itself again as
     * the sleeper and waits for it; with two, it is the sleeper: it writes its pid (to a temporary
     * name, renamed into place whole) and sleeps.
     */
    static final class Sleeper {
        private Sleeper() {}

        public static void main(String[] args) throws Exception {
            if (args.length == 1) {
                Path java = Path.of(System.getProperty("java.home"), "bin", "java");
                Process child = new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"), Sleeper.class.getName(),
                        args[0], "sleep").redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                child.waitFor();
                return;
            }
            Path pid = Path.of(args[0]);
            Path written = Path.of(args[0] + ".tmp");
            Files.writeString(written, Long.toString(ProcessHandle.current().pid()), StandardCharsets.US_ASCII);
            Files.move(written, pid, StandardCopyOption.ATOMIC_MOVE);
            Thread.sleep(30_000L);
        }
    }
}
