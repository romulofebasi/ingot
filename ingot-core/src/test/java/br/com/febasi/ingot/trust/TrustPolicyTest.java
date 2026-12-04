package br.com.febasi.ingot.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.testing.SigningKeys;
import br.com.febasi.ingot.toml.TomlException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ING-50: trust declarations are read strictly, and the most specific rule applies. */
class TrustPolicyTest {
    /** An Ed25519 public key; the fingerprint in the test below is what ssh-keygen -l printed for it. */
    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF alice@example";

    @TempDir
    Path tmp;

    private static Manifest manifest(String trust) {
        return ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n\n" + trust);
    }

    private TrustPolicy load(String trust) {
        return TrustPolicy.load(manifest(trust).trust(), tmp);
    }

    @Test
    void withoutDeclarationsTheModeIsOff() {
        assertEquals(TrustMode.OFF, load("").mode());
        assertFalse(manifest("").trust().declared());
    }

    @Test
    void declarationsWithoutAModeRequireSignatures() {
        TrustPolicy p = load("[trust-signers]\nalice = { ssh = \"" + KEY + "\" }\n\n[trust-packages]\n\"*\" = [\"alice\"]\n");
        assertEquals(TrustMode.REQUIRE, p.mode());
    }

    @Test
    void aRuleInTableFormMayBindSignaturesToThePackage() {
        String signers = "[trust-signers]\nalice = { ssh = \"" + KEY + "\" }\n\n[trust-packages]\n";
        TrustPolicy p = load(signers + "\"github.com/acme\" = { signers = [\"alice\"], bind = \"message\" }\n\"*\" = { signers = [\"alice\"] }\n");
        assertTrue(p.rule("github.com/acme/money").orElseThrow().bound());
        assertFalse(p.rule("gitlab.com/a/b").orElseThrow().bound());
        assertEquals("alice", p.rule("gitlab.com/a/b").orElseThrow().signers().get(0).name());
        // The table form without bind is the array form: same canonical text, same inputs digest.
        assertEquals(manifest(signers + "\"*\" = [\"alice\"]\n").trust().canonical(),
                manifest(signers + "\"*\" = { signers = [\"alice\"] }\n").trust().canonical());
        assertFalse(manifest(signers + "\"*\" = [\"alice\"]\n").trust().canonical()
                .equals(manifest(signers + "\"*\" = { signers = [\"alice\"], bind = \"message\" }\n").trust().canonical()));
        // An unbound rule reads as Ingot 0.9 wrote it into the inputs digest, so those locks keep their fast path.
        assertTrue(manifest(signers + "\"*\" = { signers = [\"alice\"] }\n").trust().canonical()
                .contains("trust rule \"*\" \"alice\"\n"));
    }

    @Test
    void theMostSpecificRuleApplies() {
        TrustPolicy p = load("""
                [trust]
                mode = "report"

                [trust-signers]
                alice = { ssh = "%s" }

                [trust-packages]
                "*" = "unsigned"
                "github.com" = ["alice"]
                "github.com/acme" = "unsigned"
                "github.com/acme/money" = ["alice"]
                """.formatted(KEY));
        assertFalse(p.rule("github.com/acme/money").orElseThrow().unsigned());
        assertFalse(p.rule("github.com/acme/money/lib").orElseThrow().unsigned());
        assertTrue(p.rule("github.com/acme/other").orElseThrow().unsigned());
        assertEquals("github.com", p.rule("github.com/acmex/other").orElseThrow().match());
        assertEquals("*", p.rule("gitlab.com/a/b").orElseThrow().match());
    }

    @Test
    void anSshSignerIsRecordedByItsKeyFingerprint() {
        TrustPolicy p = load("[trust-signers]\nalice = { ssh = \"" + KEY + "\" }\n\n[trust-packages]\n\"*\" = [\"alice\"]\n");
        TrustPolicy.Signer alice = p.rule("x.org/a/b").orElseThrow().signers().get(0);
        assertEquals("ssh:SHA256:vSNanEI0G8XoLScrvA0UnSIE/EJtykIcwiZ5gUwYZ78", alice.id());
        // The comment never reaches the allowed signers file.
        assertFalse(new String(alice.key(), StandardCharsets.US_ASCII).contains("alice@example"));
    }

    @Test
    void sshFingerprintsMatchSshKeygen() {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        try (SigningKeys keys = SigningKeys.in(tmp.resolve("keys"))) {
            SigningKeys.SshKey k = keys.ssh("alice");
            assertEquals(k.fingerprint(), SshKeys.parse(k.publicLine()).fingerprint());
        }
    }

    @Test
    void openPgpFingerprintsMatchGpg() {
        assumeTrue(SigningKeys.gpgAvailable(), "gpg is not installed");
        try (SigningKeys keys = SigningKeys.in(tmp.resolve("keys"))) {
            SigningKeys.GpgKey k = keys.gpg("release");
            byte[] armored = k.armored().getBytes(StandardCharsets.US_ASCII);
            assertEquals(List.of(k.fingerprint()), OpenPgpKeys.primaryFingerprints(OpenPgpKeys.binary(armored)));
        }
    }

    @Test
    void aRuleNamingAnUnknownSignerFails() {
        IngotException e = assertThrows(IngotException.class, () -> load("[trust-packages]\n\"*\" = [\"nobody\"]\n"));
        assertTrue(e.getMessage().contains("names the signer \"nobody\""), e.getMessage());
    }

    @Test
    void aMissingPolicyFileFails() {
        IngotException e = assertThrows(IngotException.class,
                () -> load("[trust]\npolicy = { file = \"acme.toml\", hash = \"sha256:" + "0".repeat(64) + "\" }\n"));
        assertTrue(e.getMessage().contains("does not exist"), e.getMessage());
    }

    @Test
    void aPolicyFileRuleCannotNameAManifestSigner() throws Exception {
        String text = "trust-version = 1\n\n[trust-packages]\n\"*\" = [\"alice\"]\n";
        Files.writeString(tmp.resolve("p.toml"), text);
        String hash = "sha256:" + TrustPolicy.sha256(text.getBytes(StandardCharsets.UTF_8));
        IngotException e = assertThrows(IngotException.class, () -> load("[trust]\npolicy = { file = \"p.toml\", hash = \"" + hash
                + "\" }\n\n[trust-signers]\nalice = { ssh = \"" + KEY + "\" }\n"));
        assertTrue(e.getMessage().contains("of the same file"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[trust]\nmode = \"enforce\"\n",
        "[trust]\nmode = true\n",
        "[trust]\nstrict = true\n",
        "[trust]\npolicy = \"acme.toml\"\n",
        "[trust]\npolicy = { file = \"../acme.toml\", hash = \"sha256:0000000000000000000000000000000000000000000000000000000000000000\" }\n",
        "[trust]\npolicy = { file = \"/etc/acme.toml\", hash = \"sha256:0000000000000000000000000000000000000000000000000000000000000000\" }\n",
        "[trust]\npolicy = { file = \"acme.toml\", hash = \"sha1:00\" }\n",
        "[trust-signers]\nAlice = { ssh = \"" + KEY + "\" }\n",
        "[trust-signers]\n\"a*\" = { ssh = \"" + KEY + "\" }\n",
        "[trust-signers]\nalice = \"" + KEY + "\"\n",
        "[trust-signers]\nalice = { ssh = \"ssh-dss AAAA\" }\n",
        "[trust-signers]\nalice = { ssh = \"ssh-rsa AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF\" }\n",
        "[trust-signers]\nalice = { ssh = \"" + KEY + "\", openpgp = \"k.asc\", fingerprint = \"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\" }\n",
        "[trust-signers]\nalice = { openpgp = \"k.asc\" }\n",
        "[trust-signers]\nalice = { openpgp = \"k.asc\", fingerprint = \"0123456789ABCDEF\" }\n",
        "[trust-signers]\nalice = { openpgp = \"../k.asc\", fingerprint = \"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\" }\n",
        "[trust-packages]\n\"acme\" = [\"alice\"]\n",
        "[trust-packages]\n\"github.com/acme/\" = [\"alice\"]\n",
        "[trust-packages]\n\"github.com/../x\" = [\"alice\"]\n",
        "[trust-packages]\n\"github.com/acme\" = []\n",
        "[trust-packages]\n\"github.com/acme\" = \"any\"\n",
        "[trust-packages]\n\"github.com/acme\" = [\"alice\", \"alice\"]\n",
        "[trust-packages]\n\"github.com/acme\" = { bind = \"message\" }\n",
        "[trust-packages]\n\"github.com/acme\" = { signers = [], bind = \"message\" }\n",
        "[trust-packages]\n\"github.com/acme\" = { signers = [\"alice\"], bind = \"repository\" }\n",
        "[trust-packages]\n\"github.com/acme\" = { signers = [\"alice\"], bind = true }\n",
        "[trust-packages]\n\"github.com/acme\" = { signers = [\"alice\"], strict = true }\n",
        "[trust-packages]\n\"github.com/acme\" = { signers = \"unsigned\" }\n",
    })
    void malformedDeclarationsFail(String trust) {
        assertThrows(TomlException.class, () -> manifest(trust));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[trust-signers]\n",
        "trust-version = 2\n",
        "trust-version = 1\n[trust]\nmode = \"off\"\n",
    })
    void malformedPolicyFilesFail(String text) {
        assertThrows(TomlException.class, () -> TrustParser.policy("p.toml", text));
    }

    @Test
    void theCanonicalTextChangesWithEveryDeclaration() {
        String base = "[trust-signers]\nalice = { ssh = \"" + KEY + "\" }\n\n[trust-packages]\n\"*\" = [\"alice\"]\n";
        String canonical = manifest(base).trust().canonical();
        assertFalse(canonical.equals(manifest("[trust]\nmode = \"report\"\n\n" + base).trust().canonical()));
        assertFalse(canonical.equals(manifest(base.replace("\"*\"", "\"github.com\"")).trust().canonical()));
        // A comment of the key is not part of it.
        assertEquals(canonical, manifest(base.replace(" alice@example", "")).trust().canonical());
    }
}
