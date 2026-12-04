package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.SignedTag;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import br.com.febasi.ingot.trust.SshKeys;
import br.com.febasi.ingot.trust.TrustPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-19 (ADR-0027 rule 1): the message of a tag is handed out only when the tag object in the
 * mirror names the commit and the tag, and its signature verifies now against the allowed
 * signers. Real repositories, keys and signatures.
 */
class SignedTagMessageTest {
    private static final String MARKER = "ingot-prebuilt: ";

    @TempDir
    Path tmp;

    private static TrustPolicy.Signer signer(String name, SigningKeys.SshKey k) {
        SshKeys.Key key = SshKeys.parse(k.publicLine());
        return new TrustPolicy.Signer(name, TrustPolicy.Kind.SSH, "ssh:" + key.fingerprint(), key.line().getBytes(StandardCharsets.US_ASCII),
                "ingot.toml");
    }

    private static void sign(GitFixture repo, String tag, String message, SigningKeys.SshKey key) {
        repo.git("-c", "gpg.format=ssh", "-c", "user.signingkey=" + key.privateKey(), "tag", "-s", tag, "-m", message);
    }

    @Test
    void onlyATagVerifiedNowAgainstTheAllowedSignersHandsOutItsMessage() {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        try (SigningKeys keys = SigningKeys.in(tmp.resolve("keys"))) {
            SigningKeys.SshKey alice = keys.ssh("alice");
            SigningKeys.SshKey mallory = keys.ssh("mallory");
            GitFixture repo = GitFixture.create(tmp.resolve("repo"));
            repo.manifest(GitFixture.packageManifest("money"));
            String commit = repo.commit("first");
            sign(repo, "v1.0.0", "money 1.0.0\n\n" + MARKER + "statement", alice);
            sign(repo, "v1.0.1", "money 1.0.1\n\n" + MARKER + "statement", mallory);
            repo.git("tag", "-a", "v1.0.2", "-m", "money 1.0.2\n\n" + MARKER + "statement");
            sign(repo, "v1.0.3", "money 1.0.3\n\nno statement", alice);
            GitSource source = new GitSource(tmp.resolve("home"), new GitRunner(), w -> {});
            PackageRef ref = new PackageRef("example.com/acme/money", repo.url(), "");
            source.versions(ref);
            source.materialize(ref, "1.0.0", commit);
            List<TrustPolicy.Signer> allowed = List.of(signer("alice", alice));

            Optional<SignedTag> good = source.signedTag(ref, "v1.0.0", commit, allowed, MARKER);
            assertEquals("ssh:" + SshKeys.parse(alice.publicLine()).fingerprint(), good.orElseThrow().signer());
            assertTrue(good.get().message().contains(MARKER + "statement"), good.get().message());
            assertFalse(good.get().message().contains("BEGIN SSH SIGNATURE"), good.get().message());

            assertTrue(source.signedTag(ref, "v1.0.1", commit, allowed, MARKER).isEmpty(), "signed by a key the rule does not trust");
            assertTrue(source.signedTag(ref, "v1.0.2", commit, allowed, MARKER).isEmpty(), "not signed");
            assertTrue(source.signedTag(ref, "v1.0.3", commit, allowed, MARKER).isEmpty(), "no statement");
            assertTrue(source.signedTag(ref, "v1.0.0", "0".repeat(40), allowed, MARKER).isEmpty(), "another commit");
            assertTrue(source.signedTag(ref, "v1.0.0", commit, List.of(), MARKER).isEmpty(), "no signer allowed");
        }
    }

    @Test
    void aStatementAppendedAfterTheSignatureIsNeverHandedOut() throws Exception {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        try (SigningKeys keys = SigningKeys.in(tmp.resolve("keys"))) {
            SigningKeys.SshKey alice = keys.ssh("alice");
            GitFixture repo = GitFixture.create(tmp.resolve("repo"));
            repo.manifest(GitFixture.packageManifest("money"));
            String commit = repo.commit("first");
            sign(repo, "v1.0.0", "money 1.0.0\n", alice);
            // Whoever serves the tag appends a statement after the END line and an indented armor
            // line: git still verifies alice's signature over the original payload.
            String original = repo.git("cat-file", "tag", "v1.0.0");
            Path forged = tmp.resolve("forged-tag");
            java.nio.file.Files.writeString(forged, original + MARKER + "example.com/acme/money 1.0.0 attacker\n"
                    + " -----BEGIN SSH SIGNATURE-----\n");
            String oid = repo.git("hash-object", "-t", "tag", "-w", "--literally", forged.toString()).strip();
            repo.git("update-ref", "refs/tags/v1.0.0", oid);
            GitSource source = new GitSource(tmp.resolve("home"), new GitRunner(), w -> {});
            PackageRef ref = new PackageRef("example.com/acme/money", repo.url(), "");
            source.versions(ref);
            source.materialize(ref, "1.0.0", commit);

            assertTrue(source.signedTag(ref, "v1.0.0", commit, List.of(signer("alice", alice)), MARKER).isEmpty());
        }
    }
}
