package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.output.Prebuilt;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.prebuilt.ReleaseAssets;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-19 (ADR-0027) end to end: a maintainer releases a package with {@code ingot release --yes
 * --sign --prebuilt <dir>}, and a standalone build that trusts the maintainer's key uses the jar
 * instead of compiling, as long as it selects the versions the jar was compiled against. Real
 * repositories, keys and signatures; the release host is the directory the release wrote.
 */
class PrebuiltReleaseTest {
    private static final String MONEY = "github.com/acme/money";
    private static final String DECIMAL = "example.com/acme/decimal";

    @TempDir
    Path tmp;

    private SigningKeys keys;
    private SigningKeys.SshKey alice;
    private GitFixture decimal;
    private GitFixture money;
    private Path home;
    private Path dist;
    private final List<String> asked = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        alice = keys.ssh("alice");
        home = tmp.resolve("home");
        dist = tmp.resolve("dist");
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file("src/main/java/decimal/Decimal.java", "package decimal;\npublic class Decimal { public static int scale() { return 2; } }\n");
        decimal.commit("decimal 1.0.0");
        decimal.tag("v1.0.0");
        decimal.file("NOTES.md", "1.1.0\n");
        decimal.commit("decimal 1.1.0");
        decimal.tag("v1.1.0");

        money = GitFixture.create(tmp.resolve("money"));
        money.git("config", "user.name", "Ingot Test");
        money.git("config", "user.email", "test@example.invalid");
        money.git("config", "gpg.format", "ssh");
        money.git("config", "user.signingkey", alice.privateKey().toString());
        money.git("remote", "add", "origin", "https://github.com/acme/money.git");
        money.manifest(GitFixture.packageManifest("money", "\"" + DECIMAL + "\" = { version = \"1.0.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/money/Money.java",
                "package money;\npublic class Money { public static String currency() { return \"BRL\" + decimal.Decimal.scale(); } }\n");
        money.file(".gitignore", "build/\n");
        new Workspace(money.directory(), new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2)).lock(false, true);
        money.commit("money");
    }

    @AfterEach
    void tearDown() {
        if (keys != null) {
            keys.close();
        }
    }

    private int release(ByteArrayOutputStream out, String... args) {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        GitRunner git = new GitRunner();
        ReleaseCommand command = new ReleaseCommand(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), Map.of(), home, money.directory(),
                d -> new Workspace(d, new GitSource(home, git, w -> {}), Parallel.jobs(2)), git);
        int code = command.applyAsInt(List.of(args));
        out.writeBytes(err.toByteArray());
        return code;
    }

    /** The release host: the files the release wrote, by asset name. */
    private ReleaseAssets host() {
        return (source, tag, asset, max) -> {
            asked.add(tag + "/" + asset);
            Path f = dist.resolve(asset);
            try {
                return Files.isRegularFile(f) ? Optional.of(Files.readAllBytes(f)) : Optional.empty();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
    }

    private Path consumer(String name, String decimalVersion) throws IOException {
        Path app = tmp.resolve(name);
        Files.createDirectories(app.resolve("src/main/java/app"));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"" + name + "\"\n\n[dependencies]\n\"" + MONEY
                + "\" = { version = \"0.1.0\", git = \"" + money.url() + "\" }\n\"" + DECIMAL + "\" = { version = \"" + decimalVersion
                + "\", git = \"" + decimal.url() + "\" }\n\n[trust]\nmode = \"require\"\n\n[trust-signers]\nalice = { ssh = \""
                + alice.publicLine() + "\" }\n\n[trust-packages]\n\"" + MONEY + "\" = [\"alice\"]\n\"" + DECIMAL + "\" = \"unsigned\"\n\n"
                + "[prebuilt]\nuse = \"signed\"\n");
        Files.writeString(app.resolve("src/main/java/app/App.java"),
                "package app;\npublic class App { public static void main(String[] a) { System.out.println(money.Money.currency()); } }\n");
        return app;
    }

    private String build(Path app) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Workspace ws = new Workspace(app, new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2)).notes(notes::add);
        new StandaloneBuild(ws, home, Map.of(), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(out, true, StandardCharsets.UTF_8)).assets(host()).build(StandaloneBuild.Options.DEFAULT);
        return out.toString(StandardCharsets.UTF_8);
    }

    /** The records of every compiled output of money in the home. */
    private List<String> moneyRecords() throws IOException {
        List<String> out = new ArrayList<>();
        try (Stream<Path> entries = Files.list(home.resolve("build"))) {
            for (Path e : entries.filter(p -> Files.isRegularFile(p.resolve("ingot-output"))).toList()) {
                String record = Files.readString(e.resolve("ingot-output"));
                if (record.contains("path " + MONEY + "\n")) {
                    out.add(record);
                }
            }
        }
        return out;
    }

    @Test
    void aReleasedPrebuiltJarIsUsedByATrustingConsumerThatSelectsTheSameVersions() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(0, release(out, "release", "minor", "--yes", "--sign", "--package", MONEY, "--prebuilt", dist.toString()),
                out.toString());

        Path jar = dist.resolve("money-0.1.0-ingot.jar");
        Path sources = dist.resolve("money-0.1.0-ingot-sources.jar");
        assertTrue(Files.isRegularFile(jar) && Files.isRegularFile(sources), out.toString());
        String message = money.git("tag", "-l", "--format=%(contents)", "v0.1.0");
        List<Prebuilt.Statement> stated = Prebuilt.statements(message);
        assertEquals(1, stated.size(), message);
        assertEquals(MONEY, stated.getFirst().path());
        assertEquals(Prebuilt.sha256(Files.readAllBytes(jar)), stated.getFirst().jar());
        assertEquals(Prebuilt.sha256(Files.readAllBytes(sources)), stated.getFirst().sources());

        Path app = consumer("app", "1.0.0");
        String built = build(app);

        assertEquals(stated.getFirst().lockValue(), Lockfile.read(app).orElseThrow().find(MONEY).orElseThrow().prebuilt());
        assertEquals(List.of("v0.1.0/money-0.1.0-ingot.jar", "v0.1.0/money-0.1.0-ingot-sources.jar"), asked, built);
        assertEquals(1, moneyRecords().size());
        assertTrue(moneyRecords().getFirst().contains("origin prebuilt"), moneyRecords().getFirst());

        // A consumer that raises decimal compiles money against 1.1.0 itself, and never asks the host.
        asked.clear();
        String raised = build(consumer("raised", "1.1.0"));
        assertTrue(asked.isEmpty(), asked.toString());
        assertFalse(raised.contains("prebuilt"), raised);
        assertEquals(1, notes.stream().filter(n -> n.startsWith("prebuilt: " + MONEY + " 0.1.0 is compiled from source in this build")
                && n.contains("compiled against other versions")).count(), notes.toString());
        // Said once per written lock, not on every build.
        notes.clear();
        build(tmp.resolve("raised"));
        assertTrue(notes.isEmpty(), notes.toString());
        assertEquals(2, moneyRecords().size());
        assertEquals(1, moneyRecords().stream().filter(r -> r.contains("origin prebuilt")).count());
    }

    @Test
    void aPrebuiltJarNeedsASignedTag() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(2, release(out, "release", "minor", "--yes", "--prebuilt", dist.toString()));
        assertTrue(out.toString().contains("--prebuilt <dir> needs --yes and --sign"), out.toString());
        assertFalse(Files.exists(dist));
        assertTrue(money.git("tag", "-l").isBlank());
    }

    @Test
    void theDeclaredRepositoryAndTheOriginMustNameTheSamePathCaseIncluded() {
        money.manifest(GitFixture.packageManifest("money", "\"" + DECIMAL + "\" = { version = \"1.0.0\", git = \"" + decimal.url() + "\" }")
                + "\n[workspace]\nrepository = \"github.com/Acme/money\"\nmembers = [\"lib\"]\n");
        money.file("lib/ingot.toml", GitFixture.packageManifest("lib"));
        new Workspace(money.directory(), new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2)).lock(false, true);
        money.commit("workspace");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(1, release(out, "release", "minor", "--yes", "--sign", "--prebuilt", dist.toString()));

        assertTrue(out.toString().contains("the package is github.com/Acme/money (--package or [workspace] repository), and the origin remote"
                + " names github.com/acme/money"), out.toString());
        assertTrue(money.git("tag", "-l").isBlank());
        assertFalse(Files.exists(dist));
    }

    @Test
    void aPathInferredOnlyFromTheOriginIsRefused() {
        // The origin is github.com/acme/money, but nothing declares the package path.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(2, release(out, "release", "minor", "--yes", "--sign", "--prebuilt", dist.toString()));
        assertTrue(out.toString().contains("--prebuilt needs the package path: pass --package <path>, or declare [workspace] repository"),
                out.toString());
        assertTrue(money.git("tag", "-l").isBlank());
        assertFalse(Files.exists(dist));
    }

    @Test
    void theDryRunShowsThePackagePath() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(0, release(out, "release", "minor", "--package", MONEY, "--prebuilt", dist.toString()), out.toString());
        assertTrue(out.toString().contains("package path: " + MONEY + " (the prebuilt jar is stated for exactly this path)"),
                out.toString());
        assertTrue(out.toString().contains("dry run: no tag created"), out.toString());
        assertTrue(money.git("tag", "-l").isBlank());
        assertFalse(Files.exists(dist));
    }

    @Test
    void theOriginMustAgreeWithTheDeclaredPathCaseIncluded() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(1, release(out, "release", "minor", "--yes", "--sign", "--package", "github.com/Acme/money", "--prebuilt",
                dist.toString()));
        assertTrue(out.toString().contains("the origin remote names github.com/acme/money"), out.toString());
        assertTrue(money.git("tag", "-l").isBlank());
    }

    @Test
    void anOriginElsewhereIsNeverPrinted() {
        money.git("remote", "set-url", "origin", "https://token@gitlab.example.com/acme/money.git");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(0, release(out, "release", "minor", "--package", MONEY, "--prebuilt", dist.toString()), out.toString());
        assertFalse(out.toString().contains("gitlab.example.com"), "the remote URL is never printed");
        assertFalse(out.toString().contains("token"), out.toString());
    }
}
