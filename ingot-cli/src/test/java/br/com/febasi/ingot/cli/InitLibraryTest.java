package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.source.git.GitRunner;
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
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ingot init --library} (ING-92, ADR-0033 section 3) on a corpus of library layouts with
 * real git repositories: standalone, Gradle Kotlin DSL, Maven and a package in a subdirectory of a
 * monorepo. Each runs as a dry run, then with {@code --yes}, then again to show that nothing
 * changes; no run creates a tag or contacts a host. Two cases run what the kit writes: the API
 * diff gate of the release workflow on a change that removes a public method, and a consumer
 * that pastes the TRUST.md snippet and locks a tag made by {@code ingot release --yes --sign}.
 */
class InitLibraryTest {
    @TempDir
    Path tmp;

    private SigningKeys keys;

    @AfterEach
    void close() {
        if (keys != null) {
            keys.close();
        }
    }

    private record Run(int code, String out, String err) {}

    /** A git that sees no signing key, whatever the user's global configuration says. */
    private static final GitRunner NO_KEY = new GitRunner(List.of("git", "-c", "user.signingkey=", "-c", "gpg.format=ssh"));

    private Run run(Path dir, String... args) {
        return run(dir, new GitRunner(), args);
    }

    private Run run(Path dir, GitRunner git, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir, git).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private Run init(Path dir, GitRunner git, String... options) {
        List<String> args = new ArrayList<>(List.of("init", "--library"));
        args.addAll(List.of(options));
        return run(dir, git, args.toArray(String[]::new));
    }

    private static GitFixture repo(Path dir, String origin) {
        GitFixture r = GitFixture.create(dir);
        r.git("config", "user.name", "Ingot Test");
        r.git("config", "user.email", "test@example.invalid");
        r.git("config", "commit.gpgsign", "false");
        r.git("config", "tag.gpgsign", "false");
        if (origin != null) {
            r.git("remote", "add", "origin", origin);
        }
        return r;
    }

    private SigningKeys.SshKey sshKey(GitFixture r) {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        SigningKeys.SshKey key = keys.ssh("release");
        r.git("config", "gpg.format", "ssh");
        r.git("config", "user.signingkey", key.privateKey().toString());
        return key;
    }

    private static Map<Path, String> snapshot(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).filter(p -> !dir.relativize(p).startsWith(".git"))
                    .collect(Collectors.toMap(p -> p, p -> {
                        try {
                            return Files.readString(p);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }));
        }
    }

    /** A dry run that writes nothing, then --yes, then --yes again that changes nothing; no tag at any point. */
    private Run dryThenApplyTwice(GitFixture r, Path dir, GitRunner git, String... options) throws IOException {
        String tags = r.git("tag", "--list");
        Map<Path, String> before = snapshot(r.directory());
        Run dry = init(dir, git, options);
        assertEquals(0, dry.code(), dry.err() + dry.out());
        assertTrue(dry.out().contains("dry run: "), dry.out());
        assertEquals(before, snapshot(r.directory()), "a dry run writes nothing");

        List<String> yes = new ArrayList<>(List.of(options));
        yes.add("--yes");
        Run applied = init(dir, git, yes.toArray(String[]::new));
        assertEquals(0, applied.code(), applied.err() + applied.out());
        Map<Path, String> after = snapshot(r.directory());

        Run again = init(dir, git, yes.toArray(String[]::new));
        assertEquals(0, again.code(), again.err() + again.out());
        assertTrue(again.out().startsWith("nothing to change: "), again.out());
        assertEquals(after, snapshot(r.directory()), "the second run changes nothing");
        assertEquals(tags, r.git("tag", "--list"), "init --library never creates a tag");
        return applied;
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /**
     * The workflow installs a released Ingot whose archive hash it states, so a reviewer sees the
     * hash and a changed archive fails the install. 0.11.1's is the one its SHA256SUMS lists.
     */
    private static void assertPinned(String workflow) {
        java.util.regex.Matcher v = java.util.regex.Pattern.compile("INGOT_VERSION: '(\\d+\\.\\d+\\.\\d+)'").matcher(workflow);
        java.util.regex.Matcher h = java.util.regex.Pattern.compile("INGOT_SHA256: '([0-9a-f]{64})'").matcher(workflow);
        assertTrue(v.find() && h.find(), workflow);
        if (v.group(1).equals("0.11.1")) {
            assertEquals("055a96712495c61761724683138e3a33d78a47b92392d6c0f95fe1bd78e5f920", h.group(1));
        }
        assertTrue(workflow.contains("sha256sum -c -"), workflow);
    }

    /** The {@code toml} block of TRUST.md, as a consumer copies it. */
    private static String trustSnippet(Path trust) throws IOException {
        String text = read(trust);
        int start = text.indexOf("```toml\n");
        assertTrue(start >= 0, text);
        return text.substring(start + "```toml\n".length(), text.indexOf("```", start + 7));
    }

    private static final String MONEY = """
            package com.acme.money;

            public final class Money {
                public long cents() {
                    return 0;
                }

                public Money scale(int factor) {
                    return this;
                }
            }
            """;

    // Standalone

    @Test
    void aStandaloneLibraryOnGitHubGetsTheWholeKit() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), "git@github.com:acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.file("src/main/java/module-info.java", "module com.acme.money {\n    exports com.acme.money;\n}\n");
        r.file("README.md", "# Money\n\nMoney for the JVM.\n");
        r.commit("money");
        SigningKeys.SshKey key = sshKey(r);
        Path dir = r.directory();

        Run dry = init(dir, new GitRunner());
        assertEquals(0, dry.code(), dry.err());
        assertTrue(dry.out().contains("library: github.com/acme/money (the git remote origin)"), dry.out());
        assertTrue(dry.out().contains("+++ b/.github/workflows/ingot-release.yml"), dry.out());
        assertTrue(dry.out().contains("+++ b/.github/workflows/ingot-ci.yml"), dry.out());
        assertTrue(dry.out().contains("+++ b/TRUST.md"), dry.out());
        assertTrue(dry.out().contains("+[![ingot: package](https://febasi.com.br/badges/ingot/package.svg)]"), dry.out());
        assertTrue(dry.out().contains("first release: ingot release --yes --sign --package github.com/acme/money creates v0.1.0"),
                dry.out());

        Run applied = dryThenApplyTwice(r, dir, new GitRunner());
        assertTrue(applied.out().contains("wrote .github/workflows/ingot-release.yml"), applied.out());

        String release = read(dir.resolve(".github/workflows/ingot-release.yml"));
        assertTrue(release.contains("    environment: ingot-release\n"), "the key is an environment secret: " + release);
        assertTrue(release.contains("PACKAGE: 'github.com/acme/money'"), release);
        assertTrue(release.contains("secrets.INGOT_RELEASE_KEY"), release);
        assertPinned(release);
        assertTrue(release.lines().filter(l -> !l.strip().startsWith("#")).noneMatch(l -> l.contains("gitsign") || l.contains("sigstore")),
                "signs with an SSH key, never gitsign: " + release);
        for (String line : release.lines().filter(l -> l.contains("uses:")).toList()) {
            assertTrue(line.matches("\\s*(- )?uses: [\\w./-]+@[0-9a-f]{40} # v[\\d.]+"), "pinned by SHA: " + line);
        }

        String ci = read(dir.resolve(".github/workflows/ingot-ci.yml"));
        assertTrue(ci.contains("run: ingot lock --locked"), ci);
        assertTrue(ci.contains("run: ingot build --locked"), "no tests yet, so a locked build: " + ci);
        assertTrue(ci.contains("      - 'main'\n"), "the push trigger names the default branch, quoted: " + ci);
        assertPinned(ci);

        String trust = trustSnippet(dir.resolve("TRUST.md"));
        String[] pub = key.publicLine().split(" ");
        assertTrue(trust.contains("money = { ssh = \"" + pub[0] + " " + pub[1] + "\" }"), "the key line of the .pub file: " + trust);
        assertTrue(trust.contains("\"github.com/acme/money\" = { signers = [\"money\"], bind = \"message\" }"), trust);
        assertTrue(read(dir.resolve("TRUST.md")).contains(key.fingerprint()), "names the fingerprint ssh-keygen prints");
        assertFalse(read(dir.resolve("ingot.toml")).contains("[trust"), "never written into the author's own trust tables");

        assertEquals("# Money\n\n[![ingot: package](https://febasi.com.br/badges/ingot/package.svg)](https://febasi.com.br/products/ingot)\n\n"
                + "Money for the JVM.\n", read(dir.resolve("README.md")));
    }

    @Test
    void withoutAPackagePathOrAnOriginItStopsAndAsksForPackage() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), null);
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.commit("money");
        Run run = init(r.directory(), NO_KEY);
        assertEquals(2, run.code(), run.out());
        assertTrue(run.err().contains("--package"), run.err());
        assertEquals("", run.out(), "nothing printed before the question");

        Run given = init(r.directory(), NO_KEY, "--package", "git.acme.internal/libs/money");
        assertEquals(0, given.code(), given.err());
        assertTrue(given.out().contains("library: git.acme.internal/libs/money (--package)"), given.out());
        assertTrue(given.out().contains("not on GitHub"), given.out());
        assertFalse(given.out().contains("+++ b/.github/workflows/"), "no workflow for another host: " + given.out());
        assertTrue(given.out().contains("ingot release minor"), "the steps are printed instead: " + given.out());

        assertEquals(2, init(r.directory(), NO_KEY, "--package", "not a path").code());
        assertEquals(2, run(r.directory(), NO_KEY, "init", "--package", "github.com/acme/money").code(), "--package needs --library");
    }

    @Test
    void withoutASigningKeyNoTrustFileIsWrittenAndTheWayToCreateOneIsPrinted() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), "https://github.com/acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.commit("money");
        Run applied = dryThenApplyTwice(r, r.directory(), NO_KEY);
        assertFalse(Files.exists(r.directory().resolve("TRUST.md")), applied.out());
        assertTrue(applied.out().contains("ssh-keygen -t ed25519"), applied.out());
        assertTrue(Files.exists(r.directory().resolve(".github/workflows/ingot-release.yml")));
        assertTrue(applied.out().contains("badge: there is no README.md"), applied.out());
    }

    @Test
    void aReleaseKeyGivenAsAPublicKeyFileNamesTheSigner() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), "https://github.com/acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.commit("money");
        String line = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIO00KklAZwi2Mt0DJdSqsLvJ/S9i0O/xzWXV+Q7SQLHl";
        Path pub = tmp.resolve("release.pub");
        Files.writeString(pub, line + " release bot\n");
        Run run = init(r.directory(), NO_KEY, "--release-key", pub.toString(), "--yes");
        assertEquals(0, run.code(), run.err());
        String text = read(r.directory().resolve("TRUST.md"));
        assertTrue(text.contains("money = { ssh = \"" + line + "\" }"), text);
        assertTrue(text.contains("SHA256:mm0q+/0bzBbVYroqF6t7qk9pJzINqLneZNUYmteUGvc"), "the touchstone key's fingerprint: " + text);

        Files.writeString(tmp.resolve("release"), "-----BEGIN OPENSSH PRIVATE KEY-----\n");
        Run privateKey = init(r.directory(), NO_KEY, "--release-key", tmp.resolve("release").toString());
        assertEquals(2, privateKey.code(), "only a .pub file is read: " + privateKey.out());
    }

    @Test
    void anOpenPgpKeyGivesItsFingerprintAndTheExportCommand() throws IOException {
        assumeTrue(SigningKeys.gpgAvailable(), "gpg is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        SigningKeys.GpgKey key = keys.gpg("release");
        GitFixture r = repo(tmp.resolve("money"), "https://github.com/acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.commit("money");
        r.git("config", "gpg.format", "openpgp");
        r.git("config", "user.signingkey", key.fingerprint());
        Run run = init(r.directory(), new GitRunner(), "--yes");
        assertEquals(0, run.code(), run.err());
        String trust = trustSnippet(r.directory().resolve("TRUST.md"));
        assertTrue(trust.contains("money = { openpgp = \"trust/money.asc\", fingerprint = \"" + key.fingerprint() + "\" }"), trust);
        assertTrue(run.out().contains("gpg --armor --export " + key.fingerprint() + " > money.asc"), run.out());
    }

    // Gradle, Kotlin DSL

    @Test
    void aGradleKotlinLibraryGetsALockedGradleBuildInCi() throws IOException {
        GitFixture r = repo(tmp.resolve("ledger"), "https://github.com/acme/ledger.git");
        r.file("settings.gradle.kts", "rootProject.name = \"ledger\"\n");
        r.file("build.gradle.kts", """
                plugins {
                    `java-library`
                }

                java {
                    toolchain {
                        languageVersion = JavaLanguageVersion.of(21)
                    }
                }
                """);
        r.file("gradlew", "#!/bin/sh\n");
        r.file("src/main/java/com/acme/ledger/Ledger.java", "package com.acme.ledger;\npublic class Ledger {}\n");
        r.file("README.md", "# Ledger\n\n[![build](https://example.invalid/badge.svg)](https://example.invalid)\n\nA ledger.\n");
        r.commit("ledger");
        sshKey(r);
        Run applied = dryThenApplyTwice(r, r.directory(), new GitRunner());
        assertTrue(applied.out().contains("updated README.md"), applied.out());

        String ci = read(r.directory().resolve(".github/workflows/ingot-ci.yml"));
        assertTrue(ci.contains("run: ingot lock --locked"), ci);
        assertTrue(ci.contains("run: ./gradlew check -Pingot.locked=true"), ci);
        assertTrue(ci.contains("21\n") && ci.contains("25\n"), "the package's JDK and Ingot's: " + ci);
        assertEquals("# Ledger\n\n[![build](https://example.invalid/badge.svg)](https://example.invalid)\n"
                + "[![ingot: package](https://febasi.com.br/badges/ingot/package.svg)](https://febasi.com.br/products/ingot)\n\n"
                + "A ledger.\n", read(r.directory().resolve("README.md")), "the badge joins the badge row");
    }

    // Maven

    @Test
    void aMavenLibraryGetsALockedMavenBuildAndAPrintedBadgeWithoutAHeading() throws IOException {
        GitFixture r = repo(tmp.resolve("rates"), "https://github.com/acme/rates.git");
        r.file("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>rates</artifactId>
                  <version>1.0.0</version>
                  <properties>
                    <maven.compiler.release>25</maven.compiler.release>
                  </properties>
                </project>
                """);
        r.file("src/main/java/com/acme/rates/Rates.java", "package com.acme.rates;\npublic class Rates {}\n");
        r.file("README.md", "<p align=\"center\"><img src=\"logo.svg\"></p>\n\nRates.\n");
        r.commit("rates");
        sshKey(r);
        Run applied = dryThenApplyTwice(r, r.directory(), new GitRunner());
        assertTrue(applied.out().contains("badge: README.md is not edited"), applied.out());
        assertTrue(applied.out().contains("[![ingot: package]"), "printed instead: " + applied.out());
        assertEquals("<p align=\"center\"><img src=\"logo.svg\"></p>\n\nRates.\n", read(r.directory().resolve("README.md")));

        String ci = read(r.directory().resolve(".github/workflows/ingot-ci.yml"));
        assertTrue(ci.contains("run: mvn -B verify -Dingot.locked=true"), ci);
        assertTrue(Files.exists(r.directory().resolve(".mvn/extensions.xml")), "the usual init runs too");
    }

    // A package in a subdirectory of a monorepo

    @Test
    void aPackageInASubdirectoryUsesItsOwnTagsAndWorkflowsAtTheRepositoryRoot() throws IOException {
        GitFixture r = repo(tmp.resolve("mono"), "git@github.com:acme/mono.git");
        r.file("libs/money/src/main/java/com/acme/money/Money.java", MONEY);
        r.file("libs/money/src/test/java/com/acme/money/MoneyTest.java", "package com.acme.money;\nclass MoneyTest {}\n");
        r.file("README.md", "# Mono\n");
        r.commit("money");
        r.tag("libs/money/v1.0.0").tag("libs/money/v1.1.0-rc.1").tag("v2.0.0").tag("release-3").tag("libs/other/v0.1.0");
        sshKey(r);
        Path dir = r.directory().resolve("libs/money");

        Run dry = init(dir, new GitRunner());
        assertEquals(0, dry.code(), dry.err());
        assertTrue(dry.out().contains("library: github.com/acme/mono/libs/money (the git remote origin)"), dry.out());
        assertTrue(dry.out().contains("+++ b/../../.github/workflows/ingot-release-libs-money.yml"), dry.out());
        assertTrue(dry.out().contains("release tags: libs/money/v1.0.0"), dry.out());
        assertTrue(dry.out().contains("pre-releases: libs/money/v1.1.0-rc.1"), dry.out());
        assertTrue(dry.out().contains("ignored by ingot release: libs/other/v0.1.0, release-3, v2.0.0"), dry.out());
        assertTrue(dry.out().contains("last release: libs/money/v1.0.0"), dry.out());

        dryThenApplyTwice(r, dir, new GitRunner());
        String release = read(r.directory().resolve(".github/workflows/ingot-release-libs-money.yml"));
        assertTrue(release.contains("working-directory: 'libs/money'"), release);
        assertTrue(release.contains("PACKAGE: 'github.com/acme/mono/libs/money'"), release);
        assertTrue(release.contains("TAG_PREFIX: 'libs/money/'"), release);
        String ci = read(r.directory().resolve(".github/workflows/ingot-ci-libs-money.yml"));
        assertTrue(ci.contains("run: ingot test --locked"), ci);
        assertTrue(Files.exists(dir.resolve("TRUST.md")), "next to the package");
        assertEquals("# Mono\n", read(r.directory().resolve("README.md")), "the repository's README is not the package's");

        Run wrong = init(dir, new GitRunner(), "--package", "github.com/acme/mono");
        assertEquals(2, wrong.code(), "the path of a package in libs/money ends with /libs/money: " + wrong.out());
    }

    @Test
    void aDirectoryThatCannotBeAPackageSubdirectoryIsRefused() throws IOException {
        GitFixture r = repo(tmp.resolve("mono"), "git@github.com:acme/mono.git");
        r.file("my lib/src/main/java/a/A.java", "package a;\npublic class A {}\n");
        r.commit("a");
        Run run = init(r.directory().resolve("my lib"), NO_KEY);
        assertEquals(2, run.code(), run.out());
        assertTrue(run.err().contains("cannot be a package subdirectory"), run.err());
        assertFalse(Files.exists(r.directory().resolve(".github")), "nothing written");
    }

    @Test
    void aDefaultBranchThatIsNotASafeNameIsNotWrittenIntoTheWorkflow() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), "https://github.com/acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.commit("money");
        r.git("update-ref", "refs/remotes/origin/$(id)", "HEAD");
        r.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/$(id)");
        assertEquals(0, init(r.directory(), NO_KEY, "--yes").code());
        String ci = read(r.directory().resolve(".github/workflows/ingot-ci.yml"));
        assertFalse(ci.contains("$(id)"), ci);
        assertTrue(ci.contains("      - 'main'\n"), "the current branch instead: " + ci);
    }

    // What the kit writes, run

    @Test
    void theReleaseWorkflowsGateFailsARemovedPublicMethodWithoutTheMajorLabel() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), "https://github.com/acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.file(".gitignore", "build/\n");
        r.commit("money");
        Path dir = r.directory();
        assertEquals(0, init(dir, NO_KEY, "--yes").code());
        assertEquals(0, run(dir, "lock").code(), "a commit is built with the lock it holds");
        r.commit("ingot");
        assertEquals(0, run(dir, "release", "--yes").code());

        r.file("src/main/java/com/acme/money/Money.java", MONEY.replace("""

                    public Money scale(int factor) {
                        return this;
                    }
                """, ""));
        r.commit("drop scale");

        List<String> gate = gateCommand(read(dir.resolve(".github/workflows/ingot-release.yml")));
        Run minor = run(dir, gate.stream().map(a -> a.equals("$LEVEL") ? "minor" : a).toArray(String[]::new));
        assertEquals(1, minor.code(), "a pull request without the major label fails: " + minor.out());
        assertTrue(minor.err().contains("requires major"), minor.err());
        Run major = run(dir, gate.stream().map(a -> a.equals("$LEVEL") ? "major" : a).toArray(String[]::new));
        assertEquals(0, major.code(), major.err());
        assertTrue(major.out().contains("dry run: no tag created"), major.out());
    }

    /** The arguments of the pull request job's {@code ingot release} step, as the workflow runs them. */
    private static List<String> gateCommand(String workflow) {
        String line = workflow.lines().map(String::strip).filter(l -> l.equals("run: ingot release \"$LEVEL\""))
                .findFirst().orElseThrow(() -> new AssertionError("no gate step: " + workflow));
        return List.of(line.substring("run: ingot ".length()).replace("\"", "").split(" "));
    }

    @Test
    void aConsumerThatPastesTheTrustSnippetLocksATagMadeByIngotReleaseSign() throws IOException {
        GitFixture r = repo(tmp.resolve("money"), "git@github.com:acme/money.git");
        r.file("src/main/java/com/acme/money/Money.java", MONEY);
        r.file(".gitignore", "build/\n");
        r.commit("money");
        SigningKeys.SshKey key = sshKey(r);
        Path dir = r.directory();
        Run kit = init(dir, new GitRunner(), "--yes");
        assertEquals(0, kit.code(), kit.err());
        assertEquals(0, run(dir, "lock").code());
        r.commit("ingot");
        Run release = run(dir, "release", "--yes", "--sign", "--package", "github.com/acme/money");
        assertEquals(0, release.code(), release.err());

        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n"
                + "\"github.com/acme/money\" = { version = \"0.1.0\", git = \"" + r.url() + "\" }\n\n" + trustSnippet(dir.resolve("TRUST.md")));
        Run lock = run(app, "lock");
        assertEquals(0, lock.code(), lock.err());
        String lockfile = read(app.resolve("ingot.lock"));
        assertTrue(lockfile.contains("signer = \"ssh:" + key.fingerprint() + "\""), lockfile);
        assertTrue(lockfile.contains("binding = \"message\""), lockfile);
    }
}
