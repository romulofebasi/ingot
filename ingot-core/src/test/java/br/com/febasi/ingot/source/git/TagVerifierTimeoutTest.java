package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-50 review: a verifier that hangs is stopped, and the tag is refused, never accepted. */
class TagVerifierTimeoutTest {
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
            Path pid = tmp.resolve("sleeper.pid");
            Path hang = tmp.resolve("hanging-ssh-keygen");
            Files.writeString(hang, "#!/bin/sh\nsleep 30 &\necho $! > '" + pid + "'\nwait\n", StandardCharsets.UTF_8);
            assertTrue(hang.toFile().setExecutable(true));
            SshKeys.Key key = SshKeys.parse(alice.publicLine());
            TrustPolicy.Signer signer = new TrustPolicy.Signer("alice", TrustPolicy.Kind.SSH, "ssh:" + key.fingerprint(),
                    key.line().getBytes(StandardCharsets.US_ASCII), "ingot.toml");

            long start = System.nanoTime();
            TagSignature s = TagVerifier.verify(new GitRunner(), repo.directory().resolve(".git"), oid, TagVerifier.Kind.SSH,
                    List.of(signer), new TagVerifier.Programs("gpg", hang.toString()), Duration.ofSeconds(2));
            Duration took = Duration.ofNanos(System.nanoTime() - start);

            assertEquals(TagSignature.Status.UNTRUSTED, s.status(), s.toString());
            assertTrue(s.detail().contains("timed out after 2 s"), s.detail());
            assertTrue(took.compareTo(Duration.ofSeconds(15)) < 0, "took " + took);
            // The process the verifier started is gone too.
            long sleeper = Long.parseLong(Files.readString(pid).strip());
            assertTrue(gone(sleeper), "the sleeping helper still runs");
        }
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
