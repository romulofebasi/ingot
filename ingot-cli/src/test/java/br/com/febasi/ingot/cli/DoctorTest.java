package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.cli.adopt.Check;
import br.com.febasi.ingot.cli.adopt.Doctor;
import br.com.febasi.ingot.cli.adopt.Machine;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.testing.GitFixture;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code ingot doctor} (ING-68): every check is made to fail, or to warn where a warning is the
 * worst it reports, and shows its fix. The machine is a fake one where it can be: a {@code PATH}
 * of empty files, JDK directories with only a {@code release} file, and a file system whose
 * type and free space a test chooses. Git is real, or a script that prints an old version.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "the fake tools are POSIX shell scripts")
class DoctorTest {
    private static final long GIB = 1L << 30;

    @TempDir
    Path tmp;

    private Path bin;
    private Path project;
    private Path home;
    private final Map<String, String> env = new HashMap<>();
    private String os = "Linux";
    private String fileSystem = "ext4";
    private long free = 50 * GIB;
    private GitRunner git = new GitRunner();

    @BeforeEach
    void machine() throws Exception {
        bin = Files.createDirectories(tmp.resolve("bin"));
        project = Files.createDirectories(tmp.resolve("project"));
        home = tmp.resolve("home");
        env.put("PATH", bin.toString());
        env.put("JAVA_HOME", jdk("jdk-25", "25.0.1").toString());
        Files.createDirectories(project.resolve("src/main/java"));
    }

    /** A JDK directory: a {@code release} file and empty executables in {@code bin}. */
    private Path jdk(String name, String version) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("jdks").resolve(name));
        Files.writeString(dir.resolve("release"), "IMPLEMENTOR=\"Test\"\nJAVA_VERSION=\"" + version + "\"\n");
        executable(dir.resolve("bin/java"), "");
        executable(dir.resolve("bin/javac"), "");
        return dir;
    }

    private static Path executable(Path file, String script) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + script);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }

    private List<Check> checks(boolean online) {
        Machine machine = new Machine(os, Map.copyOf(env), p -> fileSystem, p -> free);
        return new Doctor(home, git, machine).checks(project, online);
    }

    private Check check(String id) {
        return checks(false).stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no check " + id + " in " + checks(false)));
    }

    private static String text(List<Check> checks) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Doctor.text(checks, new PrintStream(bytes, true, StandardCharsets.UTF_8));
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private static void fails(Check c, String fix) {
        assertEquals(Check.Status.FAIL, c.status(), c.toString());
        assertTrue(c.fix() != null && c.fix().contains(fix), "fix of " + c);
        assertTrue(text(List.of(c)).contains("fix: " + c.fix()), "the fix is printed");
        assertTrue(Doctor.failed(List.of(c)));
    }

    private static void warns(Check c, String fix) {
        assertEquals(Check.Status.WARN, c.status(), c.toString());
        assertTrue(c.fix() != null && c.fix().contains(fix), "fix of " + c);
        assertFalse(Doctor.failed(List.of(c)), "a warning does not fail the doctor");
    }

    @Test
    void aSetUpStandaloneMachinePassesEveryCheck() throws Exception {
        Files.writeString(project.resolve("ingot.toml"), "[package]\nname = \"app\"\n");
        List<Check> checks = checks(false);
        assertEquals(List.of("git", "jdk", "home", "link", "space", "project", "lock"), checks.stream().map(Check::id).toList());
        assertEquals(Check.Status.OK, checks.get(0).status(), checks.toString());
        assertTrue(checks.get(1).summary().contains("JDK 25"), checks.get(1).summary());
        checks.subList(2, 6).forEach(c -> assertEquals(Check.Status.OK, c.status(), c.toString()));
        assertNull(checks.get(0).fix());
        warns(checks.get(6), "ingot lock");
        assertTrue(text(checks).endsWith("doctor: 6 ok, 1 warning, 0 failures\n"), text(checks));
    }

    @Test
    void gitThatCannotStartFails() {
        git = new GitRunner(tmp.resolve("no-such-git").toString());
        fails(check("git"), "install git 2.30 or newer");
    }

    @Test
    void gitOlderThan230Fails() throws Exception {
        git = new GitRunner(executable(tmp.resolve("old/git"), "echo 'git version 2.25.1'\n").toString());
        Check c = check("git");
        fails(c, "install git 2.30 or newer");
        assertTrue(c.summary().startsWith("git 2.25.1 at " + tmp.resolve("old/git")), c.summary());
    }

    @Test
    void aStandaloneProjectWithAnOlderJdkFails() throws Exception {
        env.put("JAVA_HOME", jdk("jdk-21", "21.0.5").toString());
        Check c = check("jdk");
        fails(c, "set JAVA_HOME to a JDK 25 or newer");
        assertTrue(c.summary().contains("JDK 21"), c.summary());
    }

    @Test
    void aBridgeBuildRunsOnTheBridgeJdkWhileStandaloneNeedsItsOwn() throws Exception {
        // ING-76 spike: the floors come from gradle.properties (ingot.bridgeRelease, ingot.javaRelease).
        env.put("JAVA_HOME", jdk("jdk-" + Doctor.BRIDGE_JDK, Doctor.BRIDGE_JDK + ".0.9").toString());
        fails(check("jdk"), "set JAVA_HOME to a JDK " + Doctor.STANDALONE_JDK + " or newer");
        Files.writeString(project.resolve("pom.xml"), "<project/>\n");
        Check maven = check("jdk");
        assertEquals(Check.Status.OK, maven.status(), maven.toString());
        assertTrue(maven.summary().contains("Maven runs on JDK " + Doctor.BRIDGE_JDK), maven.summary());
        env.put("JAVA_HOME", jdk("jdk-old", (Doctor.BRIDGE_JDK - 1) + ".0.9").toString());
        fails(check("jdk"), "set JAVA_HOME to a JDK " + Doctor.BRIDGE_JDK + " or newer");
    }

    @Test
    void noJdkAtAllFailsAndAJavaHomeWithoutBinFails() throws Exception {
        env.remove("JAVA_HOME");
        fails(check("jdk"), "set JAVA_HOME");
        env.put("JAVA_HOME", Files.createDirectories(tmp.resolve("not-a-jdk")).toString());
        Check c = check("jdk");
        fails(c, "set JAVA_HOME");
        assertTrue(c.summary().contains("has no bin/javac"), c.summary());
    }

    @Test
    void aJdkOnPathIsFoundThroughItsReleaseFile() throws Exception {
        env.remove("JAVA_HOME");
        env.put("PATH", bin + File.pathSeparator + jdk("jdk-25-path", "25").resolve("bin"));
        Check c = check("jdk");
        assertEquals(Check.Status.OK, c.status(), c.toString());
        assertTrue(c.summary().endsWith("(PATH)"), c.summary());
    }

    @Test
    void theGradleDaemonCriteriaDecideTheJdkOfAGradleBuild() throws Exception {
        Files.writeString(project.resolve("settings.gradle.kts"), "rootProject.name = \"app\"\n");
        Files.createDirectories(project.resolve("gradle"));
        Files.writeString(project.resolve("gradle/gradle-daemon-jvm.properties"), "toolchainVersion=16\n");
        fails(check("jdk"), "./gradlew updateDaemonJvm --jvm-version=17");
        Files.writeString(project.resolve("gradle/gradle-daemon-jvm.properties"), "toolchainVersion=25\n");
        assertEquals(Check.Status.OK, check("jdk").status());
    }

    @Test
    void aGradleWrapperOlderThanTheFloorFails() throws Exception {
        Files.writeString(project.resolve("build.gradle"), "plugins { id 'java' }\n");
        warns(check("gradle"), "gradle --version");
        Files.createDirectories(project.resolve("gradle/wrapper"));
        Files.writeString(project.resolve("gradle/wrapper/gradle-wrapper.properties"),
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.7-bin.zip\n");
        Check c = check("gradle");
        fails(c, "./gradlew wrapper --gradle-version");
        assertTrue(c.summary().contains("Gradle 8.7; the plugin needs 8.8 or newer"), c.summary());
        Files.writeString(project.resolve("gradle/wrapper/gradle-wrapper.properties"),
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-all.zip\n");
        assertEquals("Gradle 8.8 (gradle/wrapper/gradle-wrapper.properties)", check("gradle").summary());
    }

    @Test
    void aMavenWrapperOlderThan39Fails() throws Exception {
        Files.writeString(project.resolve("pom.xml"), "<project/>\n");
        warns(check("maven"), "mvn --version");
        Files.createDirectories(project.resolve(".mvn/wrapper"));
        Files.writeString(project.resolve(".mvn/wrapper/maven-wrapper.properties"), "distributionUrl="
                + "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.8.8/apache-maven-3.8.8-bin.zip\n");
        fails(check("maven"), "./mvnw wrapper:wrapper");
        Files.writeString(project.resolve(".mvn/wrapper/maven-wrapper.properties"), "distributionUrl="
                + "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.11/apache-maven-3.9.11-bin.zip\n");
        assertEquals(Check.Status.OK, check("maven").status());
    }

    @Test
    void anIngotHomeThatCannotBeCreatedFails() throws Exception {
        Files.writeString(tmp.resolve("a-file"), "");
        home = tmp.resolve("a-file/home");
        Check c = check("home");
        fails(c, "set INGOT_HOME to a directory you can write");
        assertTrue(c.summary().contains("is not a directory"), c.summary());
        assertFalse(Files.exists(home), "the doctor creates nothing");
    }

    @Test
    void anIngotHomeOnAFatVolumeOnMacosFails() {
        os = "Mac OS X";
        fileSystem = "msdos";
        fails(check("home"), "APFS");
    }

    @Test
    void anUnknownStoreLinkFails() {
        env.put("INGOT_STORE_LINK", "sideways");
        fails(check("link"), "auto, clone, hardlink or copy");
    }

    @Test
    void littleFreeSpaceWarnsAndAlmostNoneFails() {
        free = 500L << 20;
        warns(check("space"), "ingot store prune");
        free = 10L << 20;
        fails(check("space"), "ingot store prune");
    }

    @Test
    void onWindowsLongPathsAreReportedUnknownWithTheFix() {
        assertTrue(checks(false).stream().noneMatch(c -> c.id().equals("long-paths")), "only on Windows");
        os = "Windows 11";
        warns(check("long-paths"), "reg query HKLM\\SYSTEM\\CurrentControlSet\\Control\\FileSystem /v LongPathsEnabled");
    }

    @Test
    void aMissingOrBrokenManifestIsReported() throws Exception {
        warns(check("project"), "ingot init");
        Files.writeString(project.resolve("ingot.toml"), "[package]\nname = \"app\"\ncolour = \"red\"\n");
        fails(check("project"), "docs/manifest.md");
    }

    @Test
    void aLockOutOfDateWithTheManifestWarns() throws Exception {
        GitFixture lib = GitFixture.create(tmp.resolve("lib"));
        lib.manifest(GitFixture.packageManifest("lib")).commit("lib");
        lib.tag("v1.0.0").tag("v1.1.0");
        String manifest = "[package]\nname = \"app\"\n\n[dependencies]\n\"example.com/acme/lib\" = { version = \"%s\", git = \"%s\" }\n";
        Files.writeString(project.resolve("ingot.toml"), manifest.formatted("1.0.0", lib.url()));
        PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        assertEquals(0, new Main(sink, sink, Map.of("INGOT_HOME", home.toString()), project).run(new String[] {"lock"}));
        Check ok = check("lock");
        assertEquals(Check.Status.OK, ok.status(), ok.toString());
        assertEquals("ingot.lock is up to date with ingot.toml (1 git package)", ok.summary());
        Files.writeString(project.resolve("ingot.toml"), manifest.formatted("1.1.0", lib.url()));
        warns(check("lock"), "run `ingot lock`");
        Files.writeString(project.resolve("ingot.lock"), "not a lock");
        fails(check("lock"), "ingot lock");
    }

    private static final String TRUST = """
            [package]
            name = "app"

            [trust-signers]
            alice = { ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF alice@acme.com" }

            [trust-packages]
            "*" = ["alice"]
            """;

    @Test
    void aTrustPolicyNeedsTheToolsOfItsSignatureKinds() throws Exception {
        Files.writeString(project.resolve("ingot.toml"), "[package]\nname = \"app\"\n");
        assertTrue(checks(false).stream().noneMatch(c -> c.id().equals("trust")), "no policy, no check");
        Files.writeString(project.resolve("ingot.toml"), TRUST);
        Check c = check("trust");
        fails(c, "install OpenSSH (ssh-keygen)");
        assertTrue(c.summary().startsWith("the trust policy (require)"), c.summary());
        Files.writeString(project.resolve("ingot.toml"), TRUST.replace("[trust-signers]", "[trust]\nmode = \"report\"\n\n[trust-signers]"));
        warns(check("trust"), "ssh-keygen");
        executable(bin.resolve("ssh-keygen"), "");
        assertEquals(Check.Status.OK, check("trust").status());
    }

    @Test
    void onlineAsksEachHostOnceAndNeverPrintsCredentials() throws Exception {
        GitFixture lib = GitFixture.create(tmp.resolve("lib"));
        lib.manifest(GitFixture.packageManifest("lib")).commit("lib");
        lib.tag("v1.0.0");
        GitFixture other = GitFixture.create(tmp.resolve("other"));
        other.manifest(GitFixture.packageManifest("other")).commit("other");
        other.tag("v1.0.0");
        Files.writeString(project.resolve("ingot.toml"), """
                [package]
                name = "app"

                [dependencies]
                "example.com/acme/lib" = { version = "1.0.0", git = "%s" }
                "example.com/acme/other" = { version = "1.0.0", git = "%s" }
                "example.com/acme/private" = { version = "1.0.0", git = "https://127.0.0.1:9/acme/private.git" }
                """.formatted(lib.url(), other.url()));
        assertTrue(checks(false).stream().noneMatch(c -> c.id().startsWith("host")), "offline by default");
        List<Check> hosts = checks(true).stream().filter(c -> c.id().equals("host")).toList();
        assertEquals(2, hosts.size(), "one ls-remote per host: " + hosts);
        assertEquals(Check.Status.OK, hosts.get(0).status(), hosts.toString());
        assertTrue(hosts.get(0).summary().startsWith("local: "), hosts.get(0).summary());
        fails(hosts.get(1), "credentials you already use reach 127.0.0.1:9");
        assertTrue(hosts.get(1).summary().startsWith("127.0.0.1:9: "), hosts.get(1).summary());
    }

    @Test
    void aManifestWithCredentialsInAGitUrlFailsWithoutPrintingThem() throws Exception {
        // Since ING-73 the manifest refuses user information in a git URL, so --online never reaches git with it.
        Files.writeString(project.resolve("ingot.toml"), """
                [package]
                name = "app"

                [dependencies]
                "example.com/acme/private" = { version = "1.0.0", git = "https://alice:s3cret@127.0.0.1:9/acme/private.git" }
                """);
        List<Check> all = checks(true);
        assertTrue(all.stream().noneMatch(c -> c.id().equals("host")), "no host is asked: " + all);
        String printed = text(all) + Json.write(Doctor.json(all, "test", true));
        assertFalse(printed.contains("s3cret"), printed);
        assertFalse(printed.contains("alice"), printed);
    }

    @Test
    void credentialsInAMessageOfGitAreRemoved() throws Exception {
        // A git whose message carries user information it got elsewhere (a url.insteadOf rewrite, a helper).
        git = new GitRunner(executable(tmp.resolve("echoing/git"), """
                [ "$1" = --version ] && { echo 'git version 2.47.0'; exit 0; }
                echo "fatal: repository not found: https://alice:s3c@ret@git.example.com/acme/private.git ($*)" >&2
                exit 128
                """).toString());
        Files.writeString(project.resolve("ingot.toml"), """
                [package]
                name = "app"

                [dependencies]
                "example.com/acme/private" = { version = "1.0.0", git = "https://git.example.com/acme/private.git" }
                """);
        Check host = checks(true).stream().filter(c -> c.id().equals("host")).findFirst().orElseThrow();
        fails(host, "git.example.com");
        assertTrue(host.summary().startsWith("git.example.com: fatal: repository not found: "), host.summary());
        assertFalse(host.summary().contains("alice"), host.summary());
        assertFalse(host.summary().contains("s3c"), host.summary());
        assertTrue(host.summary().contains("(ls-remote --end-of-options https://git.example.com/acme/private.git HEAD)"),
                "the URL can never be read as an option: " + host.summary());
    }

    @Test
    void sshRunsInBatchModeUnlessTheUserChoseAnSshCommand() throws Exception {
        Path configured = tmp.resolve("core-ssh-command");
        // A git that reports the SSH command it would use, and has core.sshCommand set when the file exists.
        git = new GitRunner(executable(tmp.resolve("ssh/git"), """
                [ "$1" = --version ] && { echo 'git version 2.47.0'; exit 0; }
                [ "$1" = config ] && { [ -f "%s" ] && { echo 'ssh -i ~/.ssh/work'; exit 0; }; exit 1; }
                echo "ssh command: [$GIT_SSH_COMMAND] prompt: [$GIT_TERMINAL_PROMPT]" >&2
                exit 128
                """.formatted(configured)).toString());
        Files.writeString(project.resolve("ingot.toml"), """
                [package]
                name = "app"

                [dependencies]
                "example.com/acme/lib" = { version = "1.0.0", git = "git@git.example.com:acme/lib.git" }
                """);
        java.util.function.Supplier<String> summary = () -> checks(true).stream().filter(c -> c.id().equals("host")).findFirst()
                .orElseThrow().summary();
        assertEquals("git.example.com: ssh command: [ssh -o BatchMode=yes] prompt: [0]", summary.get());
        Files.writeString(configured, "");
        assertEquals("git.example.com: ssh command: [] prompt: [0]", summary.get(), "core.sshCommand is left alone");
        Files.delete(configured);
        env.put("GIT_SSH_COMMAND", "ssh -F ~/.ssh/work.conf");
        assertEquals("git.example.com: ssh command: [] prompt: [0]", summary.get(), "GIT_SSH_COMMAND is left alone");
    }

    @Test
    void aHostThatDoesNotAnswerIsAWarningAndGitIsKilled() throws Exception {
        Path pid = tmp.resolve("ls-remote.pid");
        // A git whose ls-remote hangs, as one waiting for an SSH host key would; its child records its pid.
        git = new GitRunner(executable(tmp.resolve("hanging/git"), """
                [ "$1" = --version ] && { echo 'git version 2.47.0'; exit 0; }
                [ "$1" = config ] && exit 1
                sh -c 'echo $$ > "%s"; exec sleep 60'
                """.formatted(pid)).toString());
        Files.writeString(project.resolve("ingot.toml"), """
                [package]
                name = "app"

                [dependencies]
                "example.com/acme/slow" = { version = "1.0.0", git = "https://git.example.com/acme/slow.git" }
                """);
        Machine machine = new Machine(os, Map.copyOf(env), p -> fileSystem, p -> free);
        long start = System.nanoTime();
        Check host = new Doctor(home, git, machine, java.time.Duration.ofMillis(800)).checks(project, true).stream()
                .filter(c -> c.id().equals("host")).findFirst().orElseThrow();
        assertTrue(System.nanoTime() - start < 20_000_000_000L, "the doctor does not wait for the host");
        warns(host, "git ls-remote");
        assertEquals("git.example.com did not answer in 800 ms", host.summary());
        long child = Long.parseLong(Files.readString(pid).strip());
        assertFalse(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false), "the processes git started are killed");
    }

    @Test
    void theCommandPrintsJsonAndExitsWithOneOnAFailure() throws Exception {
        Files.writeString(tmp.resolve("a-file"), "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
        int code = new Main(o, o, Map.of("INGOT_HOME", tmp.resolve("a-file/home").toString()), project)
                .run(new String[] {"doctor", "--json"});
        assertEquals(1, code, out.toString(StandardCharsets.UTF_8));
        String json = out.toString(StandardCharsets.UTF_8);
        Path schema = Path.of(System.getProperty("ingot.schemas"), "ingot.doctor-1.schema.json");
        JsonNode doc = new ObjectMapper().readTree(json);
        assertEquals(List.of(), SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(Files.readString(schema))
                .validate(doc), json);
        assertEquals("ingot.doctor/1", doc.get("schema").asString());
        assertTrue(doc.get("failed").asBoolean(), json);
        assertEquals("fail", doc.get("checks").get(2).get("status").asString(), json);
        assertEquals(2, new Main(o, o, Map.of(), project).run(new String[] {"doctor", "--fix"}), "an unknown option is a usage error");
    }
}
