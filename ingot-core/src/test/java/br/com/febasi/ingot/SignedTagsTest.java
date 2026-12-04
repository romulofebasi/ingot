package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-50 (ADR-0022): tags are verified against the trust policy of the root manifest, the
 * signer is recorded in ingot.lock, and a change of signer is never accepted silently. The
 * repositories, keys and signatures are real: git, ssh-keygen and gpg.
 */
class SignedTagsTest {
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private SigningKeys keys;
    private GitFixture money;
    private Path app;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money {}\n");
        money.commit("money");
        app = tmp.resolve("app");
        Files.createDirectories(app);
        git = CountingGit.create(tmp.resolve("bin"));
    }

    @AfterEach
    void tearDown() {
        if (keys != null) {
            keys.close();
        }
    }

    private void writeApp(String version, String trust) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n\"" + MONEY
                + "\" = { version = \"" + version + "\", git = \"" + money.url() + "\" }\n\n" + trust);
    }

    private static String sshSigner(String name, SigningKeys.SshKey key) {
        return name + " = { ssh = \"" + key.publicLine() + "\" }\n";
    }

    private static String policy(String mode, String signers, String rule) {
        return "[trust]\nmode = \"" + mode + "\"\n\n[trust-signers]\n" + signers + "\n[trust-packages]\n" + rule + "\n";
    }

    private Workspace workspace() {
        return workspace(new GitSource(tmp.resolve("home"), git.runner(), w -> {}));
    }

    private Workspace workspace(GitSource source) {
        return new Workspace(app, source, Parallel.fromEnvironment(Map.of()), warnings::add);
    }

    private LockEntry locked() {
        return Lockfile.read(app).orElseThrow().find(MONEY).orElseThrow();
    }

    @Test
    void aTagSignedByATrustedSshKeyRecordsItsFingerprint() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        keys.signTag(money, "v1.0.0", alice);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"example.com/acme\" = [\"alice\"]"));

        workspace().lock(false, true);

        assertEquals("ssh:" + alice.fingerprint(), locked().signer());
        assertTrue(Files.readString(app.resolve("ingot.lock")).contains("signer = \"ssh:" + alice.fingerprint() + "\""));
    }

    @Test
    void aTagSignedByAnUnknownKeyFailsNamingTheKeyAndTheRule() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        SigningKeys.SshKey mallory = keys.ssh("mallory");
        keys.signTag(money, "v1.0.0", mallory);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"example.com/acme\" = [\"alice\"]"));

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains("ssh:" + mallory.fingerprint()), e.getMessage());
        assertTrue(e.getMessage().contains("the trust rule \"example.com/acme\" (ingot.toml)"), e.getMessage());
        assertTrue(e.getMessage().contains("alice (ssh:" + alice.fingerprint() + ")"), e.getMessage());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void unsignedTagsFailWhenThePolicyRequiresASignature() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        money.tag("v1.0.0");
        money.commit("next");
        money.annotatedTag("v1.1.0");
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]"));
        IngotException lightweight = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(lightweight.getMessage().contains("tag v1.0.0 of " + MONEY + " is not signed"), lightweight.getMessage());

        writeApp("1.1.0", policy("require", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]"));
        IngotException annotated = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(annotated.getMessage().contains("tag v1.1.0 of " + MONEY + " is not signed"), annotated.getMessage());
    }

    @Test
    void reportModeWarnsAndRecordsNoSigner() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        money.annotatedTag("v1.0.0");
        writeApp("1.0.0", policy("report", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]"));

        workspace().lock(false, true);

        assertEquals("", locked().signer());
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith("trust: tag v1.0.0 of " + MONEY + " is not signed")), warnings.toString());
    }

    @Test
    void withoutTrustDeclarationsNothingIsVerifiedAndTheLockIsUnchanged() throws IOException {
        SigningKeys.SshKey mallory = keys.ssh("mallory");
        keys.signTag(money, "v1.0.0", mallory);
        writeApp("1.0.0", "");

        workspace().lock(false, true);

        assertEquals("", locked().signer());
        assertFalse(Files.readString(app.resolve("ingot.lock")).contains("signer"));
        assertFalse(git.calls().contains("verify-tag"), git.calls().toString());
    }

    @Test
    void aPackageWithoutARuleFailsInRequireMode() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        keys.signTag(money, "v1.0.0", alice);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"example.com/other\" = [\"alice\"]"));

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains(MONEY + " 1.0.0 has no trust rule"), e.getMessage());
    }

    @Test
    void anExemptPackageIsNotVerified() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        money.tag("v1.0.0");
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"*\" = [\"alice\"]\n\"" + MONEY + "\" = \"unsigned\""));

        workspace().lock(false, true);

        assertEquals("", locked().signer());
    }

    @Test
    void aSignerChangeIsNeverAcceptedSilently() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        SigningKeys.SshKey bob = keys.ssh("bob");
        keys.signTag(money, "v1.0.0", alice);
        money.file("NOTES.md", "next\n");
        money.commit("next");
        keys.signTag(money, "v1.1.0", bob);
        String trust = policy("require", sshSigner("alice", alice) + sshSigner("bob", bob), "\"" + MONEY + "\" = [\"alice\", \"bob\"]");
        writeApp("1.0.0", trust);
        workspace().lock(false, true);
        String before = Files.readString(app.resolve("ingot.lock"));

        writeApp("1.1.0", trust);
        IngotException silent = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(silent.getMessage().contains("the signer of " + MONEY + " changed"), silent.getMessage());
        assertTrue(silent.getMessage().contains("--accept-signer " + MONEY + "=ssh:" + bob.fingerprint()), silent.getMessage());
        assertEquals(before, Files.readString(app.resolve("ingot.lock")));

        // An acknowledgment without --refresh is refused: the hosts must be read again first.
        assertThrows(IngotException.class,
                () -> workspace().acceptSigners(Map.of(MONEY, "ssh:" + bob.fingerprint())).lock(false, true, false));
        // An acknowledgment of another signer does not accept this change.
        assertThrows(IngotException.class,
                () -> workspace().acceptSigners(Map.of(MONEY, "ssh:" + alice.fingerprint())).lock(false, true, true));

        workspace().acceptSigners(Map.of(MONEY, "ssh:" + bob.fingerprint())).lock(false, true, true);
        assertEquals("ssh:" + bob.fingerprint(), locked().signer());
    }

    @Test
    void turningTheTrustPolicyOffWarnsThatRecordedSignersAreDropped() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        keys.signTag(money, "v1.0.0", alice);
        String trust = policy("require", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]");
        writeApp("1.0.0", trust);
        workspace().lock(false, true);

        writeApp("1.0.0", trust.replace("mode = \"require\"", "mode = \"off\""));
        workspace().lock(false, true);
        assertEquals("", locked().signer());
        assertEquals(1, warnings.stream().filter(w -> w.startsWith("1 recorded signer is dropped from ingot.lock")).count(),
                warnings.toString());

        // Signed again, then the trust tables removed altogether: the same warning.
        writeApp("1.0.0", trust);
        workspace().lock(false, true);
        warnings.clear();
        writeApp("1.0.0", "");
        workspace().lock(false, true);
        assertEquals(1, warnings.stream().filter(w -> w.startsWith("1 recorded signer is dropped")).count(), warnings.toString());
    }

    @Test
    void aSignerChangeFailsALockedBuildAsAnOutOfDateLock() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        SigningKeys.SshKey bob = keys.ssh("bob");
        keys.signTag(money, "v1.0.0", alice);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice) + sshSigner("bob", bob), "\"" + MONEY + "\" = [\"alice\", \"bob\"]"));
        workspace().lock(false, true);
        // The maintainer re-signs the same tag, at the same commit, with another key.
        money.git("tag", "-d", "v1.0.0");
        keys.signTag(money, "v1.0.0", bob);

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false, true));

        assertTrue(e.getMessage().contains("changes the signer of " + MONEY), e.getMessage());
    }

    @Test
    void theFastPathEnforcesTheRecordedSignerWithoutTheNetwork() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        keys.signTag(money, "v1.0.0", alice);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]"));
        workspace().lock(false, true);
        git.reset();

        Workspace.LockResult warm = workspace().lock(true, false);
        assertTrue(warm.offline());
        assertEquals(List.of(), git.calls(), "a verified signature is recorded: no process on the warm path");

        // Without the record, the tag is verified again from the mirror, still offline.
        deleteTree(tmp.resolve("home/signatures"));
        workspace().lock(true, false);
        assertTrue(git.calls().contains("verify-tag"), git.calls().toString());
        assertTrue(git.calls().stream().noneMatch(CountingGit.NETWORK::contains), git.calls().toString());
    }

    @Test
    void aLockThatRecordsAnotherSignerFailsOnTheFastPath() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        SigningKeys.SshKey bob = keys.ssh("bob");
        keys.signTag(money, "v1.0.0", alice);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice) + sshSigner("bob", bob), "\"" + MONEY + "\" = [\"alice\", \"bob\"]"));
        workspace().lock(false, true);
        // A hand edit claims bob signed, with a matching inputs digest.
        Lockfile lock = Lockfile.read(app).orElseThrow();
        List<LockEntry> forged = List.of(locked().withSigner("ssh:" + bob.fingerprint()));
        Lockfile edited = new Lockfile(forged, "").withInputs(workspace().resolutionRoot());
        Files.writeString(app.resolve("ingot.lock"), edited.render());
        assertFalse(lock.equals(edited));

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false));
        assertTrue(e.getMessage().contains("records the signer ssh:" + bob.fingerprint()), e.getMessage());
        IngotException fetch = assertThrows(IngotException.class, () -> workspace().fetch());
        assertTrue(fetch.getMessage().contains("records the signer ssh:" + bob.fingerprint()), fetch.getMessage());
    }

    @Test
    void theMirrorsGitConfigurationCannotWidenTheTrustedKeys() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        SigningKeys.SshKey mallory = keys.ssh("mallory");
        keys.signTag(money, "v1.0.0", mallory);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]"));
        assertThrows(IngotException.class, () -> workspace().lock(false, true));
        // Plant an allowed signers file that trusts mallory in every mirror's configuration.
        Path planted = tmp.resolve("planted_signers");
        Files.writeString(planted, "alice namespaces=\"git\" " + mallory.publicLine() + "\n");
        try (Stream<Path> mirrors = Files.list(tmp.resolve("home/git"))) {
            for (Path m : mirrors.filter(p -> p.toString().endsWith(".git")).toList()) {
                Files.writeString(m.resolve("config"), Files.readString(m.resolve("config"))
                        + "[gpg \"ssh\"]\n\tallowedSignersFile = " + planted.toString().replace('\\', '/') + "\n[gpg]\n\tminTrustLevel = undefined\n");
            }
        }

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains("ssh:" + mallory.fingerprint()), e.getMessage());
    }

    @Test
    void aSignedTagObjectOfAnotherTagNameIsRefused() throws IOException {
        SigningKeys.SshKey alice = keys.ssh("alice");
        keys.signTag(money, "v9.9.9-test", alice);
        String object = money.git("rev-parse", "v9.9.9-test").strip();
        money.git("update-ref", "refs/tags/v1.0.0", object);
        writeApp("1.0.0", policy("require", sshSigner("alice", alice), "\"" + MONEY + "\" = [\"alice\"]"));

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains("tag object of another tag, v9.9.9-test"), e.getMessage());
    }

    @Test
    void anOrganizationPolicyFileIsPinnedByHash() throws Exception {
        SigningKeys.SshKey alice = keys.ssh("alice");
        keys.signTag(money, "v1.0.0", alice);
        String policyText = "trust-version = 1\n\n[trust-signers]\n" + sshSigner("alice", alice) + "\n[trust-packages]\n\"example.com\" = [\"alice\"]\n";
        Files.createDirectories(app.resolve("trust"));
        Files.writeString(app.resolve("trust/acme.toml"), policyText);
        String hash = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(policyText.getBytes(StandardCharsets.UTF_8)));
        writeApp("1.0.0", "[trust]\npolicy = { file = \"trust/acme.toml\", hash = \"" + hash + "\" }\n");

        workspace().lock(false, true);
        assertEquals("ssh:" + alice.fingerprint(), locked().signer());

        Files.writeString(app.resolve("trust/acme.toml"), policyText + "\"example.org\" = [\"alice\"]\n");
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().contains("ingot.toml pins " + hash), e.getMessage());
    }

    @Test
    void theManifestRuleOverridesThePolicyFileRuleWithTheSameKey() throws Exception {
        SigningKeys.SshKey alice = keys.ssh("alice");
        SigningKeys.SshKey bob = keys.ssh("bob");
        keys.signTag(money, "v1.0.0", bob);
        String policyText = "trust-version = 1\n\n[trust-signers]\n" + sshSigner("alice", alice) + "\n[trust-packages]\n\"" + MONEY
                + "\" = [\"alice\"]\n";
        Files.writeString(app.resolve("acme.toml"), policyText);
        String hash = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(policyText.getBytes(StandardCharsets.UTF_8)));
        writeApp("1.0.0", "[trust]\npolicy = { file = \"acme.toml\", hash = \"" + hash + "\" }\n\n[trust-signers]\n"
                + sshSigner("bob", bob) + "\n[trust-packages]\n\"" + MONEY + "\" = [\"bob\"]\n");

        workspace().lock(false, true);

        assertEquals("ssh:" + bob.fingerprint(), locked().signer());
    }

    @Test
    void openPgpSignaturesAreVerifiedAgainstThePolicyKeysOnly() throws IOException {
        assumeTrue(SigningKeys.gpgAvailable(), "gpg is not installed");
        SigningKeys.GpgKey release = keys.gpg("release");
        SigningKeys.GpgKey other = keys.gpg("other");
        keys.signTag(money, "v1.0.0", release);
        money.file("NOTES.md", "next\n");
        money.commit("next");
        keys.signTag(money, "v1.1.0", other);
        Files.writeString(app.resolve("release.asc"), release.armored());
        String trust = policy("require", "release = { openpgp = \"release.asc\", fingerprint = \"" + release.fingerprint() + "\" }\n",
                "\"" + MONEY + "\" = [\"release\"]");
        writeApp("1.0.0", trust);

        workspace().lock(false, true);
        assertEquals("openpgp:" + release.fingerprint(), locked().signer());

        writeApp("1.1.0", trust);
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().contains("openpgp:" + other.fingerprint()), e.getMessage());
    }

    @Test
    void anOpenPgpKeyFileMustHoldTheStatedFingerprint() throws IOException {
        assumeTrue(SigningKeys.gpgAvailable(), "gpg is not installed");
        SigningKeys.GpgKey release = keys.gpg("release");
        SigningKeys.GpgKey other = keys.gpg("other");
        keys.signTag(money, "v1.0.0", other);
        Files.writeString(app.resolve("release.asc"), other.armored());
        writeApp("1.0.0", policy("require", "release = { openpgp = \"release.asc\", fingerprint = \"" + release.fingerprint() + "\" }\n",
                "\"" + MONEY + "\" = [\"release\"]"));

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains("holds the key " + other.fingerprint()), e.getMessage());
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
