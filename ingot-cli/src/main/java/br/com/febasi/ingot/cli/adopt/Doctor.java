package br.com.febasi.ingot.cli.adopt;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Volumes;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.GitUrl;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.store.Store;
import br.com.febasi.ingot.trust.TrustInfo;
import br.com.febasi.ingot.trust.TrustMode;
import br.com.febasi.ingot.trust.TrustParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code ingot doctor} (ING-68, ADR-0029): checks the machine and the project and says what is
 * missing and how to fix it. It is read-only: it never writes a file, never creates
 * {@code INGOT_HOME}, and never starts Gradle, Maven or a JDK. The only process it starts is git,
 * through {@link GitRunner}: {@code git --version}, and with {@code online} one
 * {@code git ls-remote} per distinct host of the manifests. Nothing is installed or downloaded.
 */
public final class Doctor {
    /** The schema of {@code ingot doctor --json}. */
    public static final String SCHEMA = "ingot.doctor/1";

    /** The oldest git Ingot supports (docs/install.md). */
    static final int GIT_MAJOR = 2;
    static final int GIT_MINOR = 30;
    // ING-76 spike: the floors come from gradle.properties through version.properties, so doctor
    // and the build agree: the JDK a bridge runs on, the JDK standalone runs on, the oldest Gradle
    // and Maven. The default package release (PackageInfo.DEFAULT_JAVA) is a third, separate fact.
    private static final Properties FLOORS = floors();
    public static final int BRIDGE_JDK = Integer.parseInt(FLOORS.getProperty("ingot.bridgeRelease"));
    public static final int STANDALONE_JDK = Integer.parseInt(FLOORS.getProperty("ingot.javaRelease"));
    static final int GRADLE_MAJOR = Integer.parseInt(FLOORS.getProperty("ingot.gradleFloor").split("\\.")[0]);
    static final int GRADLE_MINOR = Integer.parseInt(FLOORS.getProperty("ingot.gradleFloor").split("\\.")[1]);
    static final int MAVEN_MAJOR = Integer.parseInt(FLOORS.getProperty("ingot.mavenFloor").split("\\.")[0]);
    static final int MAVEN_MINOR = Integer.parseInt(FLOORS.getProperty("ingot.mavenFloor").split("\\.")[1]);
    /** Below this, free space under {@code INGOT_HOME} is a warning. */
    static final long LOW_SPACE = 1L << 30;
    /** Below this, it is a failure. */
    static final long NO_SPACE = 100L << 20;

    private static final Pattern GIT_VERSION = Pattern.compile("git version (\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final Pattern GRADLE_DISTRIBUTION = Pattern.compile("gradle-(\\d+)\\.(\\d+)(?:\\.(\\d+))?([-.\\w]*?)-(?:bin|all)\\.zip");
    private static final Pattern MAVEN_DISTRIBUTION = Pattern.compile("apache-maven-(\\d+)\\.(\\d+)\\.(\\d+)([-.\\w]*?)-bin\\.(?:zip|tar\\.gz)");
    /**
     * The user information of a URL ({@code https://user:token@host}), up to the last {@code @}
     * before the host so a password with an {@code @} is removed whole; it is never printed.
     */
    private static final Pattern USERINFO = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s'\"]*@");

    /** How long {@code --online} waits for one host before it reports it as not answering. */
    public static final Duration HOST_TIMEOUT = Duration.ofSeconds(15);

    private final Path home;
    private final GitRunner git;
    private final Machine machine;
    private final Duration hostTimeout;

    /**
     * @param home {@code INGOT_HOME}
     * @param git the git runner the other commands use
     * @param machine the machine to read
     */
    public Doctor(Path home, GitRunner git, Machine machine) {
        this(home, git, machine, HOST_TIMEOUT);
    }

    /** With {@code hostTimeout} in place of {@link #HOST_TIMEOUT}; tests shorten it. */
    public Doctor(Path home, GitRunner git, Machine machine, Duration hostTimeout) {
        this.home = home;
        this.git = git;
        this.machine = machine;
        this.hostTimeout = hostTimeout;
    }

    /** Every check for the project in {@code dir}; with {@code online}, one {@code git ls-remote} per host too. */
    public List<Check> checks(Path dir, boolean online) {
        List<Check> checks = new ArrayList<>();
        BuildMode mode = BuildMode.detect(dir);
        checks.add(git());
        checks.add(jdk(dir, mode));
        buildTool(dir, mode).ifPresent(checks::add);
        checks.addAll(home());
        checks.addAll(project(dir, online));
        return checks;
    }

    /** Whether any check failed: {@code ingot doctor} then exits with 1. */
    public static boolean failed(List<Check> checks) {
        return checks.stream().anyMatch(c -> c.status() == Check.Status.FAIL);
    }

    /** The checks for a person, one line each with the fix under it, and a count. */
    public static void text(List<Check> checks, PrintStream out) {
        for (Check c : checks) {
            out.printf(Locale.ROOT, "%-4s  %-10s %s%n", c.status().word(), c.id(), c.summary());
            if (c.fix() != null) {
                out.println("                 fix: " + c.fix());
            }
        }
        long warnings = checks.stream().filter(c -> c.status() == Check.Status.WARN).count();
        long failures = checks.stream().filter(c -> c.status() == Check.Status.FAIL).count();
        out.println("doctor: " + (checks.size() - warnings - failures) + " ok, " + warnings + (warnings == 1 ? " warning, " : " warnings, ")
                + failures + (failures == 1 ? " failure" : " failures"));
    }

    /** The checks as {@value #SCHEMA} JSON. */
    public static Map<String, Object> json(List<Check> checks, String version, boolean online) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schema", SCHEMA);
        m.put("ingot", version);
        m.put("online", online);
        m.put("checks", checks.stream().map(Check::json).toList());
        m.put("failed", failed(checks));
        return m;
    }

    // git

    private Check git() {
        GitRunner.Executable exe;
        try {
            exe = git.executable();
        } catch (IngotException e) {
            return Check.fail("git", e.getMessage(),
                    "unset INGOT_GIT, or point it at a git you own (docs/security.md#the-git-binary)");
        }
        String where = exe.executable().equals("git")
                ? machine.which("git").map(Path::toString).orElse("git on PATH")
                : exe.executable();
        GitRunner.Result r;
        try {
            r = git.run(null, List.of("--version"));
        } catch (IngotException e) {
            return Check.fail("git", "git cannot be started (" + where + ")",
                    "install git " + GIT_MAJOR + "." + GIT_MINOR + " or newer and put it on PATH (docs/install.md)");
        }
        Matcher m = GIT_VERSION.matcher(r.out());
        if (r.exitCode() != 0 || !m.find()) {
            return Check.fail("git", "git --version did not answer with a version (" + where + ")",
                    "install git " + GIT_MAJOR + "." + GIT_MINOR + " or newer and put it on PATH (docs/install.md)");
        }
        int major = Integer.parseInt(m.group(1));
        int minor = Integer.parseInt(m.group(2));
        String version = m.group(0).substring("git version ".length());
        String summary = "git " + version + " at " + where + " (" + exe.reason() + ")";
        if (major < GIT_MAJOR || major == GIT_MAJOR && minor < GIT_MINOR) {
            return Check.fail("git", summary + " is older than " + GIT_MAJOR + "." + GIT_MINOR,
                    "install git " + GIT_MAJOR + "." + GIT_MINOR + " or newer, first on PATH or named by INGOT_GIT (docs/install.md)");
        }
        return Check.ok("git", summary);
    }

    // JDK

    private static Properties floors() {
        Properties p = new Properties();
        try (InputStream in = Doctor.class.getResourceAsStream("/br/com/febasi/ingot/cli/version.properties")) {
            if (in == null) {
                throw new IllegalStateException("version.properties is missing from the CLI");
            }
            p.load(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return p;
    }

    private Check jdk(Path dir, BuildMode mode) {
        int wanted = mode == BuildMode.GRADLE || mode == BuildMode.MAVEN ? BRIDGE_JDK : STANDALONE_JDK;
        return switch (mode) {
            case GRADLE -> {
                Path criteria = dir.resolve("gradle/gradle-daemon-jvm.properties");
                String pinned = properties(criteria).getProperty("toolchainVersion");
                if (pinned != null) {
                    int v = parseInt(pinned.strip());
                    if (v >= wanted) {
                        yield Check.ok("jdk", "the Gradle daemon asks for a JDK " + v + " (gradle/gradle-daemon-jvm.properties)");
                    }
                    yield Check.fail("jdk", "gradle/gradle-daemon-jvm.properties asks for a JDK " + pinned.strip()
                            + "; the plugin needs " + wanted + " or newer",
                            "./gradlew updateDaemonJvm --jvm-version=" + wanted + ", or set toolchainVersion=" + wanted
                                    + " in that file (docs/gradle-plugin.md#requirements)");
                }
                yield jdk("java", "the Gradle daemon runs on", true,
                        "pin the daemon to a JDK " + wanted + ": ./gradlew updateDaemonJvm --jvm-version=" + wanted
                                + " (docs/gradle-plugin.md#requirements), or set JAVA_HOME to a JDK " + wanted, wanted);
            }
            case MAVEN -> jdk("java", "Maven runs on", true, "set JAVA_HOME to a JDK " + wanted
                    + " or newer; `mvn --version` shows the Java Maven uses (docs/maven-extension.md#requirements)", wanted);
            case STANDALONE -> jdk("javac", "ingot build compiles with", true, "set JAVA_HOME to a JDK " + wanted
                    + " or newer, or put its bin directory on PATH (docs/standalone.md#requirements)", wanted);
            case NONE -> jdk("javac", "ingot build, test, run and package would compile with", false, "set JAVA_HOME to a JDK "
                    + wanted + " or newer before you use the standalone build commands (docs/standalone.md#requirements)", wanted);
        };
    }

    /** A JDK check for {@code tool}; a missing or old JDK fails when {@code required}, and is a warning otherwise. */
    private Check jdk(String tool, String role, boolean required, String fix, int wanted) {
        String javaHome = machine.env().get("JAVA_HOME");
        Optional<Jdk> found = Jdk.find(machine, tool);
        if (javaHome != null && !javaHome.isBlank() && found.filter(j -> j.origin().equals("JAVA_HOME")).isEmpty()) {
            String summary = "JAVA_HOME is " + javaHome + ", which has no bin/" + tool;
            return required ? Check.fail("jdk", summary, fix) : Check.warn("jdk", summary, fix);
        }
        if (found.isEmpty()) {
            String summary = "no JDK found: JAVA_HOME is not set and there is no " + tool + " on PATH";
            return required ? Check.fail("jdk", summary, fix) : Check.warn("jdk", summary, fix);
        }
        Jdk jdk = found.get();
        if (jdk.major() < 0) {
            return Check.warn("jdk", "the release of the JDK at " + jdk.home() + " (" + jdk.origin() + ") is not known: it has no"
                    + " release file", "set JAVA_HOME to a JDK " + wanted + " or newer, so its release can be read");
        }
        String summary = role + " JDK " + jdk.major() + " at " + jdk.home() + " (" + jdk.origin() + ")";
        if (jdk.major() < wanted) {
            summary += "; " + wanted + " or newer is needed";
            return required ? Check.fail("jdk", summary, fix) : Check.warn("jdk", summary, fix);
        }
        return Check.ok("jdk", summary);
    }

    // Gradle or Maven, from the wrapper files

    private Optional<Check> buildTool(Path dir, BuildMode mode) {
        if (mode == BuildMode.GRADLE) {
            Path file = dir.resolve("gradle/wrapper/gradle-wrapper.properties");
            if (!Files.isRegularFile(file)) {
                return Optional.of(Check.warn("gradle", "no Gradle wrapper (gradle/wrapper/gradle-wrapper.properties), so the Gradle"
                        + " version is not known without running Gradle", "check that `gradle --version` is " + GRADLE_MAJOR
                        + "." + GRADLE_MINOR + " or newer, or add a wrapper with `gradle wrapper`"));
            }
            String url = properties(file).getProperty("distributionUrl", "");
            Matcher m = GRADLE_DISTRIBUTION.matcher(url);
            if (!m.find()) {
                return Optional.of(Check.warn("gradle", "the Gradle version is not in the distributionUrl of"
                        + " gradle/wrapper/gradle-wrapper.properties", "check that `./gradlew --version` is " + GRADLE_MAJOR + "." + GRADLE_MINOR + " or newer"));
            }
            String version = m.group(1) + "." + m.group(2) + (m.group(3) == null ? "" : "." + m.group(3)) + m.group(4);
            int gradleMajor = Integer.parseInt(m.group(1));
            int gradleMinor = Integer.parseInt(m.group(2));
            if (gradleMajor < GRADLE_MAJOR || gradleMajor == GRADLE_MAJOR && gradleMinor < GRADLE_MINOR) {
                return Optional.of(Check.fail("gradle", "the Gradle wrapper uses Gradle " + version + "; the plugin needs " + GRADLE_MAJOR
                        + "." + GRADLE_MINOR + " or newer", "./gradlew wrapper --gradle-version <" + GRADLE_MAJOR
                        + "." + GRADLE_MINOR + " or newer>, then commit the wrapper (docs/gradle-plugin.md#requirements)"));
            }
            return Optional.of(Check.ok("gradle", "Gradle " + version + " (gradle/wrapper/gradle-wrapper.properties)"));
        }
        if (mode == BuildMode.MAVEN) {
            Path file = dir.resolve(".mvn/wrapper/maven-wrapper.properties");
            String needed = MAVEN_MAJOR + "." + MAVEN_MINOR;
            if (!Files.isRegularFile(file)) {
                return Optional.of(Check.warn("maven", "no Maven wrapper (.mvn/wrapper/maven-wrapper.properties), so the Maven version"
                        + " is not known without running Maven", "check that `mvn --version` is " + needed + " or newer"));
            }
            Matcher m = MAVEN_DISTRIBUTION.matcher(properties(file).getProperty("distributionUrl", ""));
            if (!m.find()) {
                return Optional.of(Check.warn("maven", "the Maven version is not in the distributionUrl of"
                        + " .mvn/wrapper/maven-wrapper.properties", "check that `./mvnw --version` is " + needed + " or newer"));
            }
            int major = Integer.parseInt(m.group(1));
            int minor = Integer.parseInt(m.group(2));
            String version = m.group(1) + "." + m.group(2) + "." + m.group(3) + m.group(4);
            if (major < MAVEN_MAJOR || major == MAVEN_MAJOR && minor < MAVEN_MINOR) {
                return Optional.of(Check.fail("maven", "the Maven wrapper uses Maven " + version + "; the extension needs " + needed
                        + " or newer", "./mvnw wrapper:wrapper -Dmaven=<" + needed
                        + " or newer>, then commit the wrapper (docs/maven-extension.md#requirements)"));
            }
            return Optional.of(Check.ok("maven", "Maven " + version + " (.mvn/wrapper/maven-wrapper.properties)"));
        }
        return Optional.empty();
    }

    // INGOT_HOME

    private List<Check> home() {
        List<Check> checks = new ArrayList<>();
        String move = "set INGOT_HOME to a directory you can write (docs/store.md)";
        Path existing = home;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        boolean exists = existing != null && existing.equals(home);
        if (existing == null || !Files.isDirectory(existing)) {
            checks.add(Check.fail("home", "INGOT_HOME " + home + " cannot be created: "
                    + (existing == null ? "no parent directory exists" : existing + " is not a directory"), move));
            return checks;
        }
        if (!Files.isWritable(existing)) {
            checks.add(Check.fail("home", "INGOT_HOME " + home + (exists ? " is not writable" : " cannot be created: " + existing
                    + " is not writable"), move));
            return checks;
        }
        String type = machine.fileSystem().apply(existing);
        if (Volumes.keepsAppleDouble(machine.os(), type)) {
            checks.add(Check.fail("home", "INGOT_HOME " + home + " is on a volume of type " + type + ", where macOS writes an"
                    + " AppleDouble file next to every file", "set INGOT_HOME to a directory on APFS or another file system with"
                    + " extended attributes (docs/store.md#volumes-without-extended-attributes)"));
        } else {
            checks.add(Check.ok("home", "INGOT_HOME " + home + (exists ? "" : " (created on first use)") + ", writable"
                    + (type.isEmpty() ? "" : ", " + type)));
        }
        checks.add(link());
        long free = machine.usableSpace().applyAsLong(existing);
        String prune = "free space on that volume, run `ingot store prune`, or set INGOT_HOME to a larger volume (docs/store.md)";
        if (free < 0) {
            checks.add(Check.warn("space", "the free space of the volume of INGOT_HOME is not known", "check it, for example with df"));
        } else if (free < NO_SPACE) {
            checks.add(Check.fail("space", size(free) + " free on the volume of INGOT_HOME", prune));
        } else if (free < LOW_SPACE) {
            checks.add(Check.warn("space", size(free) + " free on the volume of INGOT_HOME", prune));
        } else {
            checks.add(Check.ok("space", size(free) + " free on the volume of INGOT_HOME"));
        }
        if (machine.windows()) {
            // Reading the registry needs a native call or reg.exe; the doctor starts neither (ADR-0028, item 5).
            checks.add(Check.warn("long-paths", "Windows long paths: unknown, Ingot cannot read"
                    + " HKLM\\SYSTEM\\CurrentControlSet\\Control\\FileSystem LongPathsEnabled without starting a process",
                    "check with `reg query HKLM\\SYSTEM\\CurrentControlSet\\Control\\FileSystem /v LongPathsEnabled` (0x1 is"
                            + " enabled); as an administrator, enable it with `reg add"
                            + " HKLM\\SYSTEM\\CurrentControlSet\\Control\\FileSystem /v LongPathsEnabled /t REG_DWORD /d 1 /f`"
                            + " (docs/adr/0028-windows-support.md)"));
        }
        return checks;
    }

    private Check link() {
        Store.Mode mode;
        try {
            mode = Store.Mode.parse(machine.env().get(Store.ENVIRONMENT));
        } catch (IngotException e) {
            return Check.fail("link", e.getMessage(), "unset " + Store.ENVIRONMENT + ", or set it to auto, clone, hardlink or copy"
                    + " (docs/store.md)");
        }
        Store.Link link = new Store(home.resolve("store"), mode, w -> {}).link();
        return Check.ok("link", "the store places files by " + link.id() + " (" + Store.ENVIRONMENT + "=" + mode.id() + ")");
    }

    // The project: manifest, lock, trust tools and hosts

    private List<Check> project(Path dir, boolean online) {
        List<Check> checks = new ArrayList<>();
        if (!Files.isRegularFile(dir.resolve(ManifestParser.FILE_NAME))) {
            checks.add(Check.warn("project", "no " + ManifestParser.FILE_NAME + " in " + dir,
                    "run `ingot init` to set the project up (docs/first-use.md)"));
            return checks;
        }
        GitSource source = new GitSource(home, git, w -> {}, new Store(home.resolve("store"), Store.Mode.COPY, w -> {}));
        Workspace ws = new Workspace(dir, source);
        Manifest manifest;
        Manifest root;
        List<Workspace.Member> members;
        try {
            manifest = ws.manifest();
            members = ws.members();
            root = ws.resolutionRoot();
        } catch (IngotException e) {
            checks.add(Check.fail("project", ManifestParser.FILE_NAME + " cannot be read: " + e.getMessage(),
                    "correct it (docs/manifest.md); an editor with the schema or `ingot lsp` shows where (docs/ide-integration.md)"));
            return checks;
        }
        checks.add(Check.ok("project", ManifestParser.FILE_NAME + ": package " + manifest.pkg().name()
                + (members.isEmpty() ? "" : ", workspace of " + members.size() + (members.size() == 1 ? " member" : " members"))));
        checks.add(lock(ws, root));
        trust(dir, manifest.trust()).ifPresent(checks::add);
        if (online) {
            checks.addAll(hosts(manifest, members));
        }
        return checks;
    }

    private static Check lock(Workspace ws, Manifest root) {
        Optional<Lockfile> lock;
        try {
            lock = ws.lockfile();
        } catch (IngotException e) {
            return Check.fail("lock", Lockfile.FILE_NAME + " cannot be read: " + e.getMessage(),
                    "restore it from git, or run `ingot lock` to write it again");
        }
        if (lock.isEmpty()) {
            return Check.warn("lock", "no " + Lockfile.FILE_NAME + " yet", "run `ingot lock`, or the build's first command,"
                    + " and commit " + Lockfile.FILE_NAME + " (docs/first-use.md)");
        }
        Lockfile l = lock.get();
        if (l.inputs().isEmpty()) {
            return Check.warn("lock", Lockfile.FILE_NAME + " has no inputs digest, so it cannot be compared with "
                    + ManifestParser.FILE_NAME + " offline", "run `ingot lock` and commit the result");
        }
        if (!l.inputs().equals(Lockfile.inputs(root, l.entries()))) {
            return Check.warn("lock", Lockfile.FILE_NAME + " is out of date with " + ManifestParser.FILE_NAME,
                    "run `ingot lock`, or the build, and commit " + Lockfile.FILE_NAME + "; a build with --locked fails until then");
        }
        int n = l.entries().size();
        return Check.ok("lock", Lockfile.FILE_NAME + " is up to date with " + ManifestParser.FILE_NAME + " (" + n
                + (n == 1 ? " git package)" : " git packages)"));
    }

    /** The tools git runs to verify the signature kinds the trust policy uses (ADR-0022), when one is declared. */
    private Optional<Check> trust(Path dir, TrustInfo declared) {
        TrustMode mode = declared.effectiveMode();
        if (mode == TrustMode.OFF) {
            return Optional.empty();
        }
        List<TrustInfo.Signer> signers = new ArrayList<>(declared.signers().values());
        if (declared.policy() != null) {
            try {
                Path file = dir.resolve(declared.policy().file());
                signers.addAll(TrustParser.policy(declared.policy().file(), Files.readString(file, StandardCharsets.UTF_8))
                        .signers().values());
            } catch (IOException | RuntimeException e) {
                // An unreadable or invalid policy file fails `ingot lock` with its own message.
            }
        }
        Set<String> tools = new LinkedHashSet<>();
        signers.forEach(s -> tools.add(s.ssh() != null ? "ssh-keygen" : "gpg"));
        if (tools.isEmpty()) {
            return Optional.of(Check.ok("trust", "the trust policy (" + mode.word() + ") declares no signers"));
        }
        List<String> missing = tools.stream().filter(t -> machine.which(t).isEmpty()).toList();
        if (missing.isEmpty()) {
            return Optional.of(Check.ok("trust", "the trust policy (" + mode.word() + ") verifies tags with "
                    + String.join(" and ", tools.stream().map(t -> t + " at " + machine.which(t).orElseThrow()).toList())));
        }
        String summary = "the trust policy (" + mode.word() + ") verifies tags with " + String.join(" and ", missing)
                + ", not found on PATH";
        String fix = "install " + String.join(" and ", missing.stream()
                .map(t -> t.equals("gpg") ? "GnuPG (gpg)" : "OpenSSH (ssh-keygen)").toList()) + " and put it on PATH (docs/trust.md)";
        return Optional.of(mode == TrustMode.REQUIRE ? Check.fail("trust", summary, fix) : Check.warn("trust", summary, fix));
    }

    /** One {@code git ls-remote} per distinct host of the root's and the members' git dependencies. */
    private List<Check> hosts(Manifest manifest, List<Workspace.Member> members) {
        Map<String, String> first = new LinkedHashMap<>();
        List<Manifest> manifests = new ArrayList<>();
        manifests.add(manifest);
        members.forEach(m -> manifests.add(m.manifest()));
        for (Manifest m : manifests) {
            List<GitDependency> deps = new ArrayList<>(m.gitDependencies());
            deps.addAll(m.gitDevDependencies());
            deps.forEach(d -> first.putIfAbsent(host(d.url()), d.url()));
        }
        List<Check> checks = new ArrayList<>();
        if (first.isEmpty()) {
            checks.add(Check.ok("hosts", "no git dependencies to reach"));
            return checks;
        }
        Map<String, String> environment = batchEnvironment();
        long seconds = hostTimeout.toSeconds();
        first.forEach((host, url) -> {
            String unsafe = GitUrl.problem(url);
            if (unsafe != null) {
                // The manifest parser refuses such a URL already (ING-71); a URL is never handed to git unchecked.
                checks.add(Check.fail("host", host + ": the git URL of a dependency is refused: " + unsafe,
                        "use " + GitUrl.FORMS + " (docs/security.md#git-urls)"));
                return;
            }
            Optional<GitRunner.Result> answer;
            try {
                answer = git.run(null, List.of("ls-remote", "--end-of-options", url, "HEAD"), environment, hostTimeout);
            } catch (IngotException e) {
                checks.add(Check.fail("host", host + ": git cannot be started", "see the git check above"));
                return;
            }
            if (answer.isEmpty()) {
                checks.add(Check.warn("host", host + " did not answer in " + (seconds > 0 ? seconds + " s" : hostTimeout.toMillis() + " ms"),
                        "check the network, and that git reaches " + host + " without asking anything (an SSH host key to"
                                + " accept, a credential helper that prompts): run `git ls-remote` with the URL of a package on it"));
                return;
            }
            GitRunner.Result r = answer.get();
            if (r.exitCode() == 0) {
                checks.add(Check.ok("host", host + ": reachable with your git credentials"));
            } else {
                String why = redact(r.stderr().lines().filter(l -> !l.isBlank()).findFirst().orElse("git ls-remote exited with "
                        + r.exitCode()));
                checks.add(Check.fail("host", host + ": " + why, "check that the git credentials you already use reach " + host
                        + " (SSH agent, credential helper, `gh auth`); docs/architecture.md#credentials"));
            }
        });
        return checks;
    }

    /**
     * The environment of {@code git ls-remote}: no terminal prompt, and SSH in batch mode so a
     * host key or passphrase question fails instead of waiting. SSH is only put in batch mode when
     * the user has not chosen an SSH command ({@code GIT_SSH_COMMAND}, {@code GIT_SSH} or
     * {@code core.sshCommand}), which is left exactly as it is.
     */
    private Map<String, String> batchEnvironment() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("GIT_TERMINAL_PROMPT", "0");
        if (machine.env().containsKey("GIT_SSH_COMMAND") || machine.env().containsKey("GIT_SSH")) {
            return environment;
        }
        try {
            GitRunner.Result r = git.run(null, List.of("config", "--get", "core.sshCommand"));
            if (r.exitCode() == 0 && !r.out().isBlank()) {
                return environment;
            }
        } catch (IngotException e) {
            return environment;
        }
        environment.put("GIT_SSH_COMMAND", "ssh -o BatchMode=yes");
        return environment;
    }

    /** The host of a git URL, without user information: {@code github.com}, {@code git.acme.com:8443}, or {@code local}. */
    static String host(String url) {
        int scheme = url.indexOf("://");
        if (scheme > 0) {
            if (url.regionMatches(true, 0, "file", 0, scheme)) {
                return "local";
            }
            String rest = url.substring(scheme + 3);
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            int at = authority.lastIndexOf('@');
            String host = at < 0 ? authority : authority.substring(at + 1);
            return host.isEmpty() ? "local" : host.toLowerCase(Locale.ROOT);
        }
        // scp-like: [user@]host:path, where host has no slash before the colon.
        int colon = url.indexOf(':');
        int slash = url.indexOf('/');
        if (colon > 0 && (slash < 0 || colon < slash)) {
            String authority = url.substring(0, colon);
            int at = authority.lastIndexOf('@');
            return (at < 0 ? authority : authority.substring(at + 1)).toLowerCase(Locale.ROOT);
        }
        return "local";
    }

    /** {@code text} with the user information of every URL in it removed. */
    static String redact(String text) {
        return USERINFO.matcher(text).replaceAll("$1");
    }

    private static Properties properties(Path file) {
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                // Unreadable: reported as unknown by the caller.
            }
        }
        return p;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String size(long bytes) {
        if (bytes >= 1L << 30) {
            return String.format(Locale.ROOT, "%.1f GiB", bytes / (double) (1L << 30));
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (double) (1L << 20));
    }
}
