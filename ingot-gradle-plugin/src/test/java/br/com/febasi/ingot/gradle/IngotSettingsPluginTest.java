package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Functional tests: real git repositories built with {@link GitFixture}, and a consumer
 * build run by Gradle TestKit with the configuration cache enabled on every run, in source
 * mode, chosen with the {@code ingot.mode} Gradle property.
 */
class IngotSettingsPluginTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;
    private Path home;

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.compiledManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java", """
                package com.acme.decimal;

                public final class Decimal {
                    private Decimal() {}

                    public static String format(long cents) {
                        return cents / 100 + "." + String.format("%02d", cents % 100);
                    }
                }
                """);
        // A package that is also a Gradle build ships its own build script. Ingot must never run it.
        decimal.file("build.gradle.kts", "throw GradleException(\"a package build script ran\")\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.0");

        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.compiledManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL";
                    }
                }
                """);
        money.file("src/main/resources/com/acme/money/currency.txt", "BRL\n");
        money.commit("money");
        money.annotatedTag("v1.4.0");

        home = tmp.resolve("ingot-home");
        app = tmp.resolve("app");
        Files.createDirectories(app);
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        write("settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                rootProject.name = "billing"
                """);
        write("build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/money"))
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }
                """);
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                import com.acme.decimal.Decimal;
                import com.acme.money.Money;
                import java.io.InputStream;
                import java.nio.charset.StandardCharsets;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        System.out.println("total: " + new Money(1250).text());
                        System.out.println("decimal: " + Decimal.format(7));
                        try (InputStream in = Money.class.getResourceAsStream("currency.txt")) {
                            System.out.println("resource: " + new String(in.readAllBytes(), StandardCharsets.UTF_8).strip());
                        }
                    }
                }
                """);
    }

    private void manifest(String deps) throws Exception {
        write("ingot.toml", "[package]\nname = \"billing\"\njava = \"17\"\n\n[dependencies]\n" + deps);
    }

    private void write(String path, String content) throws Exception {
        Path p = app.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private GradleRunner gradle(String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        // A deprecation in the plugin fails the build, so it is caught before Gradle removes the API.
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        // This suite covers source mode (ING-8); binary mode, the default, is BinaryModeTest.
        all.add("-Pingot.mode=source");
        return GradleRunner.create()
                .withProjectDir(app.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    private Path cachedSources(String path) throws Exception {
        Path parent = home.resolve("src").resolve(path).getParent();
        String prefix = path.substring(path.lastIndexOf('/') + 1) + "@";
        try (Stream<Path> s = Files.list(parent)) {
            return s.filter(p -> p.getFileName().toString().startsWith(prefix)).findFirst().orElseThrow();
        }
    }

    @Test
    void aConsumerBuildsAndRunsAgainstAGitDependencyAndItsTransitiveDependency() throws Exception {
        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertTrue(r.getOutput().contains("decimal: 0.07"), r.getOutput());
        assertTrue(r.getOutput().contains("resource: BRL"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:money:compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:decimal:compileJava").getOutcome());

        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(DECIMAL, MONEY), lock.entries().stream().map(LockEntry::path).toList());
    }

    @Test
    void synthesizedProjectsBuildOutsideTheReadOnlySourceCache() throws Exception {
        gradle(":ingot:money:jar").build();

        assertTrue(Files.isRegularFile(app.resolve("build/ingot/money/libs/money-1.4.0.jar")));
        assertTrue(Files.isDirectory(app.resolve("build/ingot/decimal/classes/java/main/com/acme/decimal")));
        assertFalse(Files.exists(cachedSources(MONEY).resolve("build")));
        assertFalse(Files.exists(cachedSources(DECIMAL).resolve("build")));
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            // Windows has no POSIX modes (docs/store.md#windows).
            assertFalse(Files.isWritable(cachedSources(MONEY).resolve("src/main/java/com/acme/money/Money.java")));
        }
    }

    @Test
    void synthesizedProjectsAreGroupedUnderIngotWithTheirPackageIdentity() throws Exception {
        write("build.gradle.kts", """
                tasks.register("describe") {
                    val lines = project(":ingot").childProjects.values.sortedBy { it.name }
                        .map { "${it.path} ${it.group}:${it.name}:${it.version} ${it.projectDir}" }
                    doLast { lines.forEach { println("project " + it) } }
                }
                """);
        BuildResult r = gradle("describe").build();

        assertTrue(r.getOutput().contains("project :ingot:decimal example.com.acme:decimal:0.9.0 " + cachedSources(DECIMAL)),
                r.getOutput());
        assertTrue(r.getOutput().contains("project :ingot:money example.com.acme:money:1.4.0 " + cachedSources(MONEY)),
                r.getOutput());
    }

    @Test
    void aPackageBuildScriptIsNeverEvaluated() throws Exception {
        BuildResult r = gradle(":ingot:decimal:compileJava").build();

        assertFalse(r.getOutput().contains("a package build script ran"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:decimal:compileJava").getOutcome());
    }

    @Test
    void theModuleCoordinateOfAPackageIsSubstitutedByItsProject() throws Exception {
        write("build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation("example.com.acme:money:1.0.0")
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }
                """);
        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
    }

    /** A file repository with {@code com.acme:<artifact>:1.0.0}: a jar holding one marker resource, and its pom. */
    private Path mavenRepository(String... artifacts) throws Exception {
        Path repo = tmp.resolve("maven-repo");
        for (String artifact : artifacts) {
            Path dir = repo.resolve("com/acme/" + artifact + "/1.0.0");
            Files.createDirectories(dir);
            try (java.util.jar.JarOutputStream jar = new java.util.jar.JarOutputStream(
                    Files.newOutputStream(dir.resolve(artifact + "-1.0.0.jar")))) {
                jar.putNextEntry(new java.util.jar.JarEntry("com/acme/" + artifact + ".txt"));
                jar.write(("published " + artifact + "\n").getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
            Files.writeString(dir.resolve(artifact + "-1.0.0.pom"), """
                    <project xmlns="http://maven.apache.org/POM/4.0.0">
                      <modelVersion>4.0.0</modelVersion>
                      <groupId>com.acme</groupId>
                      <artifactId>%s</artifactId>
                      <version>1.0.0</version>
                    </project>
                    """.formatted(artifact), StandardCharsets.UTF_8);
        }
        return repo;
    }

    /** Settings with the plugin and a repository every project uses, synthesized ones included. */
    private void settingsWithRepository(Path repo) throws Exception {
        write("settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                dependencyResolutionManagement {
                    repositories {
                        maven { url = uri("%s") }
                    }
                }

                rootProject.name = "billing"
                """.formatted(repo.toUri()));
    }

    /** A build script that runs Main and prints the file name of every runtime class path entry. */
    private void appWithClasspathTask(String dependencies) throws Exception {
        write("build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                %s
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }

                tasks.register("classpath") {
                    val cp: FileCollection = configurations.runtimeClasspath.get()
                    doLast { cp.files.map { it.name }.sorted().forEach { println("cp " + it) } }
                }
                """.formatted(dependencies));
    }

    private static List<String> classpath(BuildResult r) {
        return r.getOutput().lines().filter(l -> l.startsWith("cp ")).map(l -> l.substring(3)).toList();
    }

    /** A package whose only class says which copy of com.acme.upstream is on the class path. */
    private GitFixture upstreamFork(String dir, String name, String provides) throws Exception {
        GitFixture fork = GitFixture.create(tmp.resolve(dir));
        fork.manifest("[package]\nname = \"" + name + "\"\njava = \"17\"\nprovides = [\"" + provides + "\"]\n");
        fork.file("src/main/java/com/acme/upstream/Upstream.java", """
                package com.acme.upstream;

                public final class Upstream {
                    private Upstream() {}

                    public static String who() {
                        return "the fork";
                    }
                }
                """);
        fork.commit("fork");
        fork.tag("v1.0.0");
        return fork;
    }

    @Test
    void aMavenDependencyOfAPackageIsPassedThroughToItsConsumers() throws Exception {
        settingsWithRepository(mavenRepository("helper"));
        decimal.manifest(GitFixture.compiledManifest("decimal", "\"maven:com.acme:helper\" = \"1.0.0\""));
        decimal.commit("helper");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");
        appWithClasspathTask("    implementation(ingot(\"example.com/acme/money\"))");

        BuildResult r = gradle("classpath").build();

        assertEquals(List.of("decimal-0.9.1.jar", "helper-1.0.0.jar", "money-1.4.0.jar"), classpath(r));
    }

    @Test
    void aForkThatProvidesAnArtifactReplacesItEverywhereInTheGraph() throws Exception {
        String fork = "example.com/acme/money-fork";
        String ledger = "example.com/acme/ledger";
        settingsWithRepository(mavenRepository("money"));
        GitFixture forkRepo = upstreamFork("fork", "money-fork", "maven:com.acme:money");
        // A package that asks for the published artifact compiles against the fork instead.
        GitFixture ledgerRepo = GitFixture.create(tmp.resolve("ledger"));
        ledgerRepo.manifest(GitFixture.compiledManifest("ledger", "\"maven:com.acme:money\" = \"1.0.0\""));
        ledgerRepo.file("src/main/java/com/acme/ledger/Ledger.java", """
                package com.acme.ledger;

                import com.acme.upstream.Upstream;

                public final class Ledger {
                    private Ledger() {}

                    public static String source() {
                        return "ledger uses " + Upstream.who();
                    }
                }
                """);
        ledgerRepo.commit("ledger");
        ledgerRepo.tag("v0.4.0");
        manifest("\"" + ledger + "\" = { version = \"0.4.0\", git = \"" + ledgerRepo.url() + "\" }\n"
                + "\"" + fork + "\" = { version = \"1.0.0\", git = \"" + forkRepo.url() + "\" }\n");
        // The consumer asks for the published artifact too, and for nothing from Ingot by path.
        appWithClasspathTask("    implementation(\"com.acme:money:1.0.0\")\n    implementation(\"example.com.acme:ledger:0.4.0\")");
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(com.acme.ledger.Ledger.source());
                        System.out.println("published copy present: " + (Main.class.getResource("/com/acme/money.txt") != null));
                    }
                }
                """);

        BuildResult r = gradle("classpath", "run").build();

        assertEquals(List.of("ledger-0.4.0.jar", "money-fork-1.0.0.jar"), classpath(r));
        assertTrue(r.getOutput().contains("ledger uses the fork"), r.getOutput());
        assertTrue(r.getOutput().contains("published copy present: false"), r.getOutput());
    }

    @Test
    void twoPackagesThatProvideTheSameArtifactFailTheBuildAndNameBoth() throws Exception {
        GitFixture a = upstreamFork("fork-a", "fork-a", "maven:com.acme:money");
        GitFixture b = upstreamFork("fork-b", "fork-b", "maven:com.acme:money");
        manifest("\"example.com/a/fork-a\" = { version = \"1.0.0\", git = \"" + a.url() + "\" }\n"
                + "\"example.com/b/fork-b\" = { version = \"1.0.0\", git = \"" + b.url() + "\" }\n");

        BuildResult r = gradle("compileJava").buildAndFail();

        assertTrue(r.getOutput().contains("ingot: maven:com.acme:money is provided by two packages of the build list,"
                + " example.com/a/fork-a@1.0.0 and example.com/b/fork-b@1.0.0"), r.getOutput());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void aPackageThatProvidesTheCoordinateOfAnotherPackageFailsTheBuild() throws Exception {
        GitFixture a = upstreamFork("fork-a", "fork-a", "maven:example.com.acme:money");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"example.com/a/fork-a\" = { version = \"1.0.0\", git = \"" + a.url() + "\" }\n");

        BuildResult r = gradle("compileJava").buildAndFail();

        assertTrue(r.getOutput().contains("ingot: example.com/a/fork-a provides maven:example.com.acme:money,"
                + " which is the module coordinate of the package " + MONEY + " in the same build."), r.getOutput());
    }

    @Test
    void aPackageWithNothingToBuildFailsTheBuildInSourceModeToo() throws Exception {
        // ING-111: source mode would make it a java-library project that compiles nothing.
        GitFixture empty = GitFixture.create(tmp.resolve("empty"));
        empty.manifest(GitFixture.packageManifest("empty"));
        empty.file("README.md", "nothing here\n");
        empty.commit("empty");
        empty.tag("v1.0.0");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"example.com/acme/empty\" = { version = \"1.0.0\", git = \"" + empty.url() + "\" }\n");

        BuildResult r = gradle("compileJava").buildAndFail();

        assertTrue(r.getOutput().contains("ingot: example.com/acme/empty 1.0.0 has no Java sources in src/main/java and no resources"),
                r.getOutput());
    }

    @Test
    void theHelperWorksInTheGroovyDsl() throws Exception {
        Files.delete(app.resolve("build.gradle.kts"));
        write("build.gradle", """
                plugins {
                    id 'application'
                }

                dependencies {
                    implementation ingot('example.com/acme/money')
                }

                application {
                    mainClass = 'com.acme.billing.Main'
                }
                """);
        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
    }

    @Test
    void anUnknownPackageNamesTheBuildList() throws Exception {
        write("build.gradle.kts", """
                plugins {
                    `java-library`
                }

                dependencies {
                    implementation(ingot("example.com/acme/nope"))
                }
                """);
        BuildResult r = gradle("compileJava").buildAndFail();

        assertTrue(r.getOutput().contains("example.com/acme/nope is not in the build list of ingot.toml ("
                + DECIMAL + ", " + MONEY + ")"), r.getOutput());
    }

    @Test
    void lockedModeFailsWithoutALock() throws Exception {
        BuildResult r = gradle("compileJava", "-Pingot.locked=true").buildAndFail();

        assertTrue(r.getOutput().contains("there is no ingot.lock"), r.getOutput());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void lockedModeFailsWhenTheLockIsOutOfDate() throws Exception {
        gradle("compileJava").build();
        String before = Files.readString(app.resolve("ingot.lock"));
        decimal.file("NOTES.md", "fix\n");
        decimal.commit("fix");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        BuildResult r = gradle("compileJava", "-Pingot.locked=true").buildAndFail();

        assertTrue(r.getOutput().contains("ingot.lock is out of date: resolution changes " + DECIMAL + " 0.9.0 to 0.9.1"),
                r.getOutput());
        assertEquals(before, Files.readString(app.resolve("ingot.lock")));
    }

    @Test
    void lockedModeBuildsFromAnUpToDateLockWithoutWritingIt() throws Exception {
        gradle("compileJava").build();
        Path lock = app.resolve("ingot.lock");
        String before = Files.readString(lock);
        Files.setLastModifiedTime(lock, java.nio.file.attribute.FileTime.fromMillis(0));

        BuildResult r = gradle("run", "-Pingot.locked=true").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertEquals(before, Files.readString(lock));
        assertEquals(0, Files.getLastModifiedTime(lock).toMillis());
    }

    @Test
    void theConfigurationCacheIsReusedAndAMovedTagIsCaughtOnRefresh() throws Exception {
        gradle("run").build();

        BuildResult reused = gradle("run").build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache."), reused.getOutput());
        assertTrue(reused.getOutput().contains("total: 12.50 BRL"), reused.getOutput());

        // A moved tag never changes the build: the lock fast path keeps building the locked,
        // verified commit, and the next build that asks the hosts names the move.
        money.file("src/main/java/com/acme/money/Evil.java", "package com.acme.money; class Evil {}\n");
        money.commit("evil");
        money.moveTag("v1.4.0");
        BuildResult offline = gradle("run").build();
        assertTrue(offline.getOutput().contains("total: 12.50 BRL"), offline.getOutput());
        assertFalse(Files.exists(app.resolve("build/ingot/money/classes/java/main/com/acme/money/Evil.class")));

        BuildResult moved = gradle("run", "-Pingot.refresh=true").buildAndFail();
        assertTrue(moved.getOutput().contains("tag v1.4.0 of " + MONEY + " moved"), moved.getOutput());
    }

    @Test
    void aTreeEditedInTheCacheIsCaughtWithVerify() throws Exception {
        gradle("compileJava").build();
        Path edited;
        try (var files = Files.walk(home.resolve("src"))) {
            edited = files.filter(f -> f.getFileName().toString().equals("ingot.toml"))
                    .filter(f -> f.toString().contains("money"))
                    .findFirst().orElseThrow();
        }
        assertTrue(edited.toFile().setWritable(true));
        Files.writeString(edited, Files.readString(edited) + "# edited in place\n");

        // The warm path trusts the verification record (the documented limit of ING-30).
        gradle("compileJava").build();

        BuildResult verified = gradle("compileJava", "-Pingot.verify=true").buildAndFail();
        assertTrue(verified.getOutput().contains("do not match commit"), verified.getOutput());
    }

    @Test
    void aCleanBuildRecreatesTheSynthesizedBuildDirectories() throws Exception {
        gradle("run").build();
        gradle("clean").build();
        assertFalse(Files.exists(app.resolve("build/ingot")));

        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertTrue(Files.isDirectory(app.resolve("build/ingot/money/classes")));
    }

    @Test
    void aManifestChangeInvalidatesTheConfigurationCache() throws Exception {
        gradle("compileJava").build();
        decimal.file("NOTES.md", "fix\n");
        decimal.commit("fix");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        BuildResult r = gradle("compileJava").build();

        assertFalse(r.getOutput().contains("Reusing configuration cache."), r.getOutput());
        assertEquals("0.9.1", Lockfile.read(app).orElseThrow().find(DECIMAL).orElseThrow().version());
    }

    /** Removes a directory tree, read-only files included. */
    private static void delete(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    @Test
    void aVendoredProjectBuildsInLockedModeWithoutTheHostsOrTheCache() throws Exception {
        Path toml = app.resolve("ingot.toml");
        Files.writeString(toml, Files.readString(toml).replace("name = \"billing\"\n", "name = \"billing\"\ntransport = \"vendor\"\n"));
        new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).vendor("ingot test");
        delete(money.directory());
        delete(decimal.directory());
        delete(home);

        BuildResult r = gradle("run", "-Pingot.locked=true").build();
        String output = r.getOutput();

        assertTrue(output.contains("total: 12.50 BRL"), output);
        assertTrue(Files.isDirectory(app.resolve("build/ingot/money/classes/java/main/com/acme/money")), output);
        assertEquals(2, new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).verifyVendored().size(),
                "nothing was written into the vendored tree");

        Path vendored = app.resolve("vendor/ingot/" + MONEY + "@1.4.0/src/main/java/com/acme/money/Money.java");
        Files.writeString(vendored, Files.readString(vendored).replace("BRL", "USD"));
        String failed = gradle("compileJava", "-Pingot.locked=true").buildAndFail().getOutput();
        assertTrue(failed.contains(MONEY + "@1.4.0/src/main/java/com/acme/money/Money.java was modified"), failed);
    }

    @Test
    void anImportedBundleBuildsInLockedModeWithoutTheHostsOrTheCache() throws Exception {
        Path toml = app.resolve("ingot.toml");
        Files.writeString(toml, Files.readString(toml).replace("name = \"billing\"\n", "name = \"billing\"\ntransport = \"import\"\n"));
        Workspace worker = new Workspace(app, new GitSource(home, new GitRunner(), w -> {}));
        worker.lock(false, true);
        Path bundle = tmp.resolve("bundle");
        worker.export(bundle, "ingot test");
        delete(money.directory());
        delete(decimal.directory());
        delete(home);
        assertEquals(2, new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).importBundle(bundle));

        String output = gradle("run", "-Pingot.locked=true").build().getOutput();

        assertTrue(output.contains("total: 12.50 BRL"), output);
        assertTrue(Files.isDirectory(app.resolve("build/ingot/money/classes/java/main/com/acme/money")), output);
        assertFalse(Files.exists(home.resolve("git")), "no mirror was created: git was never needed");
    }
}
