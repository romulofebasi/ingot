package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.output.Prebuilt;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.prebuilt.ReleaseAssets;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-19 (ADR-0027): a consumer uses a package's prebuilt jar only when a tag signed by a key its
 * trust policy accepts states the jar's digest, and builds from source otherwise. Repositories,
 * keys and signatures are real (git and ssh-keygen); the release host is a map.
 */
class PrebuiltBinariesTest {
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private SigningKeys keys;
    private SigningKeys.SshKey alice;
    private GitFixture money;
    private Path app;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();
    /** The release host: asset bytes by {@code <tag>/<asset>}. */
    private final Map<String, byte[]> host = new HashMap<>();
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        alice = keys.ssh("alice");
        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.compiledManifest("money"));
        money.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money { public int cents() { return 1; } }\n");
        money.file("src/main/resources/money.properties", "currency=BRL\n");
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

    private ReleaseAssets assets() {
        return (source, tag, asset, max) -> {
            asked.add(tag + "/" + asset);
            return Optional.ofNullable(host.get(tag + "/" + asset));
        };
    }

    /** Builds the jar of HEAD as `ingot release --prebuilt` does and publishes it on the host. */
    private Prebuilt.Published publish(String path, String version) {
        OutputCache publisher = new OutputCache(tmp.resolve("publisher-home"), w -> {});
        Prebuilt.Published p = Prebuilt.build(path, version, "17", null, money.directory(), List.of(), Map.of(), publisher);
        host.put("v" + version + "/" + Prebuilt.jarName(MONEY, version), p.jar());
        host.put("v" + version + "/" + Prebuilt.sourcesName(MONEY, version), p.sources());
        return p;
    }

    private void signTag(String tag, String message, SigningKeys.SshKey key) {
        money.git("-c", "gpg.format=ssh", "-c", "user.signingkey=" + key.privateKey(), "tag", "-s", tag, "-m", message);
    }

    private void writeApp(String prebuilt) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n\"" + MONEY
                + "\" = { version = \"1.0.0\", git = \"" + money.url() + "\" }\n\n[trust]\nmode = \"require\"\n\n[trust-signers]\n"
                + "alice = { ssh = \"" + alice.publicLine() + "\" }\n\n[trust-packages]\n\"" + MONEY + "\" = [\"alice\"]\n\n" + prebuilt);
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}), Parallel.fromEnvironment(Map.of()),
                warnings::add);
    }

    private LockEntry locked() {
        return Lockfile.read(app).orElseThrow().find(MONEY).orElseThrow();
    }

    /** Builds the consumer's output of money in binary mode, with prebuilt jars when it opted in, and returns its record. */
    private String build() throws IOException {
        return build(java.util.function.UnaryOperator.identity());
    }

    /** {@link #build()} with the lock the integration is handed changed by {@code edit}. */
    private String build(java.util.function.UnaryOperator<Lockfile> edit) throws IOException {
        Workspace w = workspace();
        Workspace.LockResult r = w.lock(true, false);
        OutputCache cache = new OutputCache(tmp.resolve("home"), warnings::add);
        w.prebuilts(edit.apply(r.lockfile()), assets(), warnings::add).ifPresent(cache::prebuilt);
        Map<String, Output> plan = cache.plan(r.resolution(), r.sources(), r.lockfile());
        Output o = plan.get(MONEY);
        cache.ensure(o, plan);
        return Files.readString(cache.entry(o).resolve("ingot-output"), StandardCharsets.UTF_8);
    }

    private static final String SIGNED = "[prebuilt]\nuse = \"signed\"\n";

    @Test
    void aConsumerUsesTheAssetWhenATrustedSignedTagStatesItsHash() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);

        workspace().lock(false, true);
        assertEquals(p.statement().lockValue(), locked().prebuilt());

        String record = build();

        assertTrue(record.contains("origin prebuilt"), record);
        assertTrue(record.contains(OutputCacheRecord.jarDigest(p.jar())), record);
        assertEquals(List.of("v1.0.0/money-1.0.0-ingot.jar", "v1.0.0/money-1.0.0-ingot-sources.jar"), asked);
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void aTamperedAssetIsRefusedAndThePackageIsBuiltFromSource() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);
        workspace().lock(false, true);
        byte[] evil = p.jar().clone();
        evil[evil.length / 2] ^= 1;
        host.put("v1.0.0/money-1.0.0-ingot.jar", evil);

        String record = build();

        assertFalse(record.contains("origin prebuilt"), record);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("money-1.0.0-ingot.jar has sha256:")), warnings.toString());
    }

    @Test
    void aMissingAssetBuildsFromSource() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);
        workspace().lock(false, true);
        host.clear();

        assertFalse(build().contains("origin prebuilt"));
    }

    @Test
    void aStatementInAnUnsignedTagIsNeverRecorded() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        money.git("tag", "-a", "v1.0.0", "-m", "money 1.0.0\n\n" + p.statement().line());
        writeApp(SIGNED + "\n");
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml")).replace("mode = \"require\"",
                "mode = \"report\""));

        workspace().lock(false, true);

        assertEquals("", locked().prebuilt());
        assertFalse(build().contains("origin prebuilt"));
        assertTrue(asked.isEmpty(), asked.toString());
    }

    @Test
    void aStatementForAnotherPackageIsNotRecorded() throws IOException {
        Prebuilt.Published p = publish("example.com/acme/sibling", "1.0.0");
        signTag("v1.0.0", "sibling 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);

        workspace().lock(false, true);

        assertEquals("", locked().prebuilt());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("states a prebuilt jar for example.com/acme/sibling")), warnings.toString());
    }

    @Test
    void withoutTheOptInNothingIsRecordedOrDownloaded() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp("");

        workspace().lock(false, true);

        assertEquals("", locked().prebuilt());
        assertFalse(Files.readString(app.resolve("ingot.lock")).contains("prebuilt"));
        assertFalse(build().contains("origin prebuilt"));
        assertTrue(asked.isEmpty(), asked.toString());
    }

    @Test
    void aLockEditedToNameAnotherJarIsRefusedAgainstTheSignedTag() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);
        workspace().lock(false, true);
        // An attacker who controls the host and gets a lock edit merged: the lock names their jar.
        byte[] evil = "not the signed jar".getBytes(StandardCharsets.UTF_8);
        host.put("v1.0.0/money-1.0.0-ingot.jar", evil);
        String forged = p.statement().lockValue().replace(p.statement().jar(), Prebuilt.sha256(evil));

        // Edited in the file, the entry no longer matches what the signed tag states: a locked build fails.
        Path lock = app.resolve("ingot.lock");
        String text = Files.readString(lock);
        Files.writeString(lock, text.replace(p.statement().jar(), Prebuilt.sha256(evil)));
        IngotException e = org.junit.jupiter.api.Assertions.assertThrows(IngotException.class, () -> workspace().lock(true, false));
        assertTrue(e.getMessage().contains("changes the prebuilt jar of " + MONEY), e.getMessage());
        Files.writeString(lock, text);

        // Handed to the build anyway (a lock whose digest was forged too), the jar is refused at use.
        String record = build(l -> new Lockfile(l.entries().stream().map(x -> x.withPrebuilt(forged)).toList()));

        assertFalse(record.contains("origin prebuilt"), record);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("does not state the prebuilt jar")), warnings.toString());
    }

    @Test
    void aTagSignedAnewWithAnotherStatementIsALockDifference() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);
        workspace().lock(false, true);
        money.git("tag", "-d", "v1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\nno prebuilt jar this time", alice);

        IngotException e = org.junit.jupiter.api.Assertions.assertThrows(IngotException.class, () -> workspace().lock(true, false, true));

        assertTrue(e.getMessage().contains("changes the prebuilt jar of " + MONEY), e.getMessage());
    }

    @Test
    void anotherProjectWithoutTheOptInNeverReusesAPrebuiltOutput() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);
        workspace().lock(false, true);
        assertTrue(build().contains("origin prebuilt"));

        // The same home, another project that did not opt in: it compiles money itself.
        app = tmp.resolve("ledger");
        Files.createDirectories(app);
        writeApp("");
        workspace().lock(false, true);
        asked.clear();

        String record = build();

        assertFalse(record.contains("origin prebuilt"), record);
        assertTrue(asked.isEmpty(), asked.toString());
    }

    @Test
    void aRevokedSignerOrAWithdrawnOptInCompilesFromSource() throws IOException {
        Prebuilt.Published p = publish(MONEY, "1.0.0");
        signTag("v1.0.0", "money 1.0.0\n\n" + p.statement().line(), alice);
        writeApp(SIGNED);
        workspace().lock(false, true);
        assertTrue(build().contains("origin prebuilt"));

        // The project stops trusting alice for money: the lock drops her signature, with the acknowledgment.
        SigningKeys.SshKey bob = keys.ssh("bob");
        Files.writeString(app.resolve("ingot.toml"), Files.readString(app.resolve("ingot.toml"))
                .replace("mode = \"require\"", "mode = \"report\"")
                .replace("alice = { ssh = \"" + alice.publicLine() + "\" }", "bob = { ssh = \"" + bob.publicLine() + "\" }")
                .replace("[\"alice\"]", "[\"bob\"]"));
        workspace().acceptSigners(Map.of(MONEY, "none")).lock(false, true, true);
        assertEquals("", locked().prebuilt());

        assertFalse(build().contains("origin prebuilt"));

        // Trusted again but the opt-in withdrawn: still compiled.
        writeApp("");
        workspace().lock(false, true, true);
        assertFalse(build().contains("origin prebuilt"));
    }

    @Test
    void aStatementInjectedAfterTheSignatureIsNeverTrusted() throws IOException {
        // Alice signs a release without a prebuilt jar. Whoever controls the host appends, after the
        // END line, a statement for their own jar and an indented armor line: git still verifies
        // alice's signature, so only a parser that cuts exactly where git does keeps the line out
        // of the signed message (security review of #132).
        signTag("v1.0.0", "money 1.0.0\n", alice);
        byte[] evil = "the attacker's jar".getBytes(StandardCharsets.UTF_8);
        Prebuilt.Statement injected = new Prebuilt.Statement(MONEY, "1.0.0", "17", OutputCache.RECIPE,
                Prebuilt.closure(List.of(), Map.of()), Prebuilt.sha256(evil), Prebuilt.sha256(evil));
        host.put("v1.0.0/money-1.0.0-ingot.jar", evil);
        host.put("v1.0.0/money-1.0.0-ingot-sources.jar", evil);
        String original = money.git("cat-file", "tag", "v1.0.0");
        Path forged = tmp.resolve("forged-tag");
        Files.writeString(forged, original + injected.line() + "\n -----BEGIN SSH SIGNATURE-----\n");
        String oid = money.git("hash-object", "-t", "tag", "-w", "--literally", forged.toString()).strip();
        money.git("update-ref", "refs/tags/v1.0.0", oid);
        writeApp(SIGNED);

        IngotException e = org.junit.jupiter.api.Assertions.assertThrows(IngotException.class, () -> workspace().lock(false, true));

        assertTrue(e.getMessage().contains("cannot tell where its signature starts"), e.getMessage());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
        assertTrue(asked.isEmpty(), asked.toString());
    }

    @Test
    void theMarkerInsideALineIsNotAStatement() throws IOException {
        signTag("v1.0.0", "money 1.0.0\n\nWe now publish jars, see the ingot-prebuilt: lines of later tags.", alice);
        writeApp(SIGNED);

        workspace().lock(false, true);

        assertEquals("", locked().prebuilt());
    }

    /** The record line of a jar's digest, as the output cache writes it. */
    private static final class OutputCacheRecord {
        static String jarDigest(byte[] jar) {
            return Prebuilt.sha256(jar).substring("sha256:".length());
        }
    }
}
