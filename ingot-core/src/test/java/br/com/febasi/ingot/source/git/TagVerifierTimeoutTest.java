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
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-50 review: a verifier that hangs is stopped, and the tag is refused, never accepted. */
class TagVerifierTimeoutTest {
    /** The timeouts tried in turn until the helper had started before it was killed (ING-80). */
    private static final List<Duration> TIMEOUTS = List.of(Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(8));

    @TempDir
    Path tmp;

    @Test
    void aHangingVerifierIsKilledAndTheTagRefused() throws Exception {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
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
                TagSignature s = TagVerifier.verify(new GitRunner(), tmp.resolve("home/tmp"), repo.directory().resolve(".git"), oid, TagVerifier.Kind.SSH,
                        List.of(signer), new TagVerifier.Programs("gpg", hang.toString()), timeout);
                Duration took = Duration.ofNanos(System.nanoTime() - start);

                assertEquals(TagSignature.Status.UNTRUSTED, s.status(), s.toString());
                assertTrue(s.detail().contains("timed out after " + timeout.toSeconds() + " s"), s.detail());
                assertTrue(took.compareTo(timeout.plusSeconds(13)) < 0, "took " + took);
                // The sleeping process the helper starts writes its own pid before it sleeps. No
                // pid means it never ran before the kill (a loaded machine started git or the
                // helper late): nothing was proven, so try again with a longer timeout. A process
                // that escaped the kill keeps running, writes its pid, and fails below.
                Optional<Long> sleeper = pid(pid, Duration.ofSeconds(3));
                if (sleeper.isPresent()) {
                    assertTrue(gone(sleeper.get()), "the sleeping helper still runs");
                    return;
                }
            }
            fail("the verifier helper never started within " + TIMEOUTS.get(TIMEOUTS.size() - 1).toSeconds() + " s, so its kill was never observed");
        }
    }

    /**
     * A verifier that hangs: it starts a second script, which writes its pid and then becomes a
     * {@code sleep}, and waits for it. That sleeper is a grandchild of git, so the test sees git's
     * whole process tree killed, not only its direct child.
     */
    private Path helper(int attempt, Path pid) throws Exception {
        Path written = Path.of(pid + ".tmp");
        Path sleeper = tmp.resolve("sleeper-" + attempt);
        Files.writeString(sleeper, "#!/bin/sh\necho $$ > '" + written + "'\nmv '" + written + "' '" + pid + "'\nexec sleep 30\n",
                StandardCharsets.UTF_8);
        assertTrue(sleeper.toFile().setExecutable(true));
        Path hang = tmp.resolve("hanging-ssh-keygen-" + attempt);
        Files.writeString(hang, "#!/bin/sh\n'" + sleeper + "' &\nwait\n", StandardCharsets.UTF_8);
        assertTrue(hang.toFile().setExecutable(true));
        return hang;
    }

    /** The pid in {@code file} once it exists (it is renamed into place whole), waiting up to {@code grace}. */
    private static Optional<Long> pid(Path file, Duration grace) throws Exception {
        long deadline = System.nanoTime() + grace.toNanos();
        do {
            if (Files.exists(file)) {
                return Optional.of(Long.parseLong(Files.readString(file).strip()));
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return Optional.empty();
    }

    /**
     * Whether {@code pid} has ended within a few seconds. A killed process whose parent was killed
     * too is reaped by the system some time later; until then Linux lists it as a zombie, which
     * runs nothing.
     */
    private static boolean gone(long pid) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true) || zombie(pid)) {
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
}
