package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-60: with {@code bind = "message"}, a trusted signature counts only for the package its
 * signed tag message names ({@code ingot-package: <path>}), so the tag a key signed for one
 * package is never accepted for a sibling under the same rule. Real repositories and keys.
 */
class SignatureBindingTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String PAYMENTS = "example.com/acme/payments";

    @TempDir
    Path tmp;

    private SigningKeys keys;
    private SigningKeys.SshKey alice;
    private GitFixture money;
    private Path app;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        alice = keys.ssh("alice");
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

    private void writeApp(String path, String url, String version, String extra, String rule) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n\"" + path + "\" = { version = \""
                + version + "\", git = \"" + url + "\"" + extra + " }\n\n[trust]\nmode = \"require\"\n\n[trust-signers]\nalice = { ssh = \""
                + alice.publicLine() + "\" }\n\n[trust-packages]\n" + rule + "\n");
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}), Parallel.fromEnvironment(Map.of()),
                warnings::add);
    }

    private LockEntry locked(String path) {
        return Lockfile.read(app).orElseThrow().find(path).orElseThrow();
    }

    private static final String BOUND = "\"example.com/acme\" = { signers = [\"alice\"], bind = \"message\" }";
    private static final String UNBOUND = "\"example.com/acme\" = [\"alice\"]";

    @Test
    void aSiblingsSignedTagIsAcceptedWithoutBindingAndRefusedWithIt() throws IOException {
        keys.signTag(money, "v1.0.0", alice, "money 1.0.0\n\ningot-package: " + MONEY + "\n");
        // Whoever controls payments serves the tag object and commit alice signed for money.
        GitFixture payments = GitFixture.create(tmp.resolve("payments"));
        payments.git("fetch", "--quiet", money.url(), "refs/tags/v1.0.0:refs/tags/v1.0.0");

        writeApp(PAYMENTS, payments.url(), "1.0.0", "", UNBOUND);
        workspace().lock(false, true);
        assertEquals("ssh:" + alice.fingerprint(), locked(PAYMENTS).signer(), "the limit ING-60 closes, documented in docs/trust.md");

        Files.delete(app.resolve("ingot.lock"));
        writeApp(PAYMENTS, payments.url(), "1.0.0", "", BOUND);
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().contains("tag v1.0.0 of " + PAYMENTS), e.getMessage());
        assertTrue(e.getMessage().contains("ingot-package: " + PAYMENTS), e.getMessage());
        assertTrue(e.getMessage().contains("the trust rule \"example.com/acme\" (ingot.toml)"), e.getMessage());
    }

    @Test
    void aCorrectlySignedTagWithoutTheLineFailsNamingThePackageTheTagAndTheRule() throws IOException {
        keys.signTag(money, "v1.0.0", alice);
        // Locked without the binding first: the signature record written then must not satisfy it.
        writeApp(MONEY, money.url(), "1.0.0", "", UNBOUND);
        workspace().lock(false, true);

        writeApp(MONEY, money.url(), "1.0.0", "", BOUND);
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains("tag v1.0.0 of " + MONEY), e.getMessage());
        assertTrue(e.getMessage().contains("does not name the package"), e.getMessage());
        assertTrue(e.getMessage().contains("the trust rule \"example.com/acme\" (ingot.toml)"), e.getMessage());
        assertTrue(e.getMessage().contains("ingot-package: " + MONEY), e.getMessage());
    }

    @Test
    void addingBindVerifiesAgainAndChangesNothingButTheInputsWhenTheLineIsThere() throws IOException {
        keys.signTag(money, "v1.0.0", alice, "money 1.0.0\n\ningot-package: " + MONEY + "\n");
        writeApp(MONEY, money.url(), "1.0.0", "", UNBOUND);
        workspace().lock(false, true);
        Lockfile before = Lockfile.read(app).orElseThrow();
        git.reset();

        writeApp(MONEY, money.url(), "1.0.0", "", BOUND);
        workspace().lock(false, true);

        Lockfile after = Lockfile.read(app).orElseThrow();
        assertEquals(before.entries(), after.entries(), "same signer, no signer change to acknowledge");
        assertTrue(!before.inputs().equals(after.inputs()), "the rule is part of the inputs");
        assertTrue(git.calls().contains("verify-tag"), "a record made without the binding does not count: " + git.calls());
    }

    @Test
    void theTableFormWithoutBindKeepsTheInputsDigestAndTheFastPath() throws IOException {
        keys.signTag(money, "v1.0.0", alice);
        writeApp(MONEY, money.url(), "1.0.0", "", UNBOUND);
        workspace().lock(false, true);
        git.reset();

        writeApp(MONEY, money.url(), "1.0.0", "", "\"example.com/acme\" = { signers = [\"alice\"] }");
        Workspace.LockResult r = workspace().lock(true, false);

        assertTrue(r.offline(), "the lock still answers");
        assertEquals(List.of(), git.calls());
        assertEquals(Lockfile.read(app).orElseThrow().inputs(),
                Lockfile.inputs(ManifestParser.read(app), Lockfile.read(app).orElseThrow().entries()));
    }

    @Test
    void theBoundLockKeepsItsFastPath() throws IOException {
        keys.signTag(money, "v1.0.0", alice, "money 1.0.0\n\ningot-package: " + MONEY + "\n");
        writeApp(MONEY, money.url(), "1.0.0", "", BOUND);
        workspace().lock(false, true);
        git.reset();

        Workspace.LockResult r = workspace().lock(true, false);

        assertTrue(r.offline());
        assertEquals(List.of(), git.calls(), "the record of the bound check answers");
    }

    @Test
    void aMonorepoPackageNamesItsSubdirectoryPackagePath() throws IOException {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        mono.file("ledger/ingot.toml", GitFixture.packageManifest("ledger"));
        mono.commit("ledger");
        keys.signTag(mono, "ledger/v0.3.0", alice, "ledger 0.3.0\n\ningot-package: example.com/acme/mono\n");
        mono.file("ledger/NOTES.md", "next\n");
        mono.commit("next");
        keys.signTag(mono, "ledger/v0.3.1", alice, "ledger 0.3.1\n\ningot-package: example.com/acme/mono/ledger\n");

        writeApp("example.com/acme/mono/ledger", mono.url(), "0.3.1", ", path = \"ledger\"", BOUND);
        workspace().lock(false, true);
        assertEquals("ssh:" + alice.fingerprint(), locked("example.com/acme/mono/ledger").signer());

        Files.delete(app.resolve("ingot.lock"));
        writeApp("example.com/acme/mono/ledger", mono.url(), "0.3.0", ", path = \"ledger\"", BOUND);
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true),
                "the repository path is not the package path");
        assertTrue(e.getMessage().contains("tag ledger/v0.3.0 of example.com/acme/mono/ledger"), e.getMessage());
    }

    @Test
    void reportModeWarnsAboutAMissingLineAndRecordsNoSigner() throws IOException {
        keys.signTag(money, "v1.0.0", alice);
        writeApp(MONEY, money.url(), "1.0.0", "", BOUND);
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml")).replace("\"require\"", "\"report\""));

        workspace().lock(false, true);

        assertEquals("", locked(MONEY).signer());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("does not name the package")), warnings.toString());
    }
}
