package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.source.TagSignature;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import br.com.febasi.ingot.trust.SshKeys;
import br.com.febasi.ingot.trust.TrustPolicy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-65 review: the directory a tag is verified in is private and fresh. An entry another process
 * put there before Ingot wrote its own (a keyring, an allowed signers file, a repository
 * configuration that names a program) makes the verification fail; it is never used.
 */
class TagVerifierIsolationTest {
    @TempDir
    Path tmp;

    private SigningKeys keys;
    private GitFixture repo;
    private String oid;
    private TrustPolicy.Signer alice;
    private SigningKeys.SshKey mallory;

    @BeforeEach
    void signedTag() {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        SigningKeys.SshKey key = keys.ssh("alice");
        mallory = keys.ssh("mallory");
        repo = GitFixture.create(tmp.resolve("repo"));
        repo.commit("first");
        keys.signTag(repo, "v1.0.0", mallory);
        oid = repo.git("rev-parse", "v1.0.0").strip();
        SshKeys.Key parsed = SshKeys.parse(key.publicLine());
        alice = new TrustPolicy.Signer("alice", TrustPolicy.Kind.SSH, "ssh:" + parsed.fingerprint(),
                parsed.line().getBytes(StandardCharsets.US_ASCII), "ingot.toml");
    }

    @AfterEach
    void restore() {
        TagVerifier.beforeWrites = dir -> {};
        if (keys != null) {
            keys.close();
        }
    }

    private TagSignature verify() {
        return TagVerifier.verify(new GitRunner(), tmp.resolve("home/tmp"), repo.directory().resolve(".git"), oid,
                TagVerifier.Kind.SSH, List.of(alice));
    }

    private static Consumer<Path> plant(String name, String content) {
        return dir -> {
            try {
                Path p = dir.resolve(name);
                Files.createDirectories(p.getParent());
                Files.writeString(p, content, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    @Test
    void withoutAPlantedEntryMallorysTagIsNotTrusted() {
        assertEquals(TagSignature.Status.UNTRUSTED, verify().status(), "the control: only alice is allowed");
    }

    @Test
    void aPlantedAllowedSignersFileFailsTheCheckInsteadOfTrustingMallory() {
        TagVerifier.beforeWrites = plant("allowed_signers", "alice namespaces=\"git\" " + mallory.publicLine() + "\n");
        IngotException e = assertThrows(IngotException.class, this::verify);
        assertTrue(e.getMessage().contains("allowed_signers"), e.getMessage());
    }

    @Test
    void aPlantedRepositoryConfigurationOrKeyringFailsTheCheck() {
        for (String planted : List.of("repo/config", "gnupg/pubring.gpg")) {
            TagVerifier.beforeWrites = plant(planted, "[gpg]\n\tprogram = /bin/false\n");
            assertThrows(IngotException.class, this::verify, planted);
        }
    }

    @Test
    void theDirectoryIsInsideTheGivenScratchDirectoryAndRemovedAfterwards() throws Exception {
        Path[] seen = new Path[1];
        TagVerifier.beforeWrites = dir -> seen[0] = dir;
        verify();
        assertEquals(tmp.resolve("home/tmp"), seen[0].getParent(), "never the shared temporary directory");
        try (Stream<Path> left = Files.list(tmp.resolve("home/tmp"))) {
            assertEquals(0, left.count(), "nothing is left behind");
        }
    }
}
