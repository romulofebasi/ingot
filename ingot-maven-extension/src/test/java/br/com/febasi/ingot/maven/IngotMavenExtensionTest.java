package br.com.febasi.ingot.maven;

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
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.api.io.TempDir;

/**
 * Functional tests: real git repositories built with {@link GitFixture}, and a consumer
 * project built by a real Maven distribution (provisioned by Gradle) that loads the extension
 * from {@code .mvn/extensions.xml}. Maven's local repository is shared between tests and
 * holds the extension; artifacts of the consumer come from a file repository.
 */
class IngotMavenExtensionTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;
    private Path home;

    /** The outcome of one Maven run. */
    private record Run(int exit, String output) {
        Run succeeded() {
            assertEquals(0, exit, output);
            return this;
        }

        Run failed() {
            assertTrue(exit != 0, output);
            return this;
        }

        boolean says(String text) {
            return output.contains(text);
        }
    }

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
        // A package that is also a Maven or Gradle build ships its own build files. Ingot never
        // reads them: this POM is not even well formed, so reading it would fail the build.
        decimal.file("pom.xml", "<project>a package build file was read\n");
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
        // Maven reports the real path of the root directory (/private/var rather than /var on macOS).
        app = tmp.toRealPath().resolve("app");
        Files.createDirectories(app);
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        write(".mvn/extensions.xml", """
                <extensions>
                  <extension>
                    <groupId>br.com.febasi.ingot</groupId>
                    <artifactId>ingot-maven-extension</artifactId>
                    <version>%s</version>
                  </extension>
                </extensions>
                """.formatted(System.getProperty("ingot.extensionVersion")));
        // The version written here is not the selected one: any version of the coordinate is the package.
        pom(dependency("example.com.acme", "money", "1.0.0"));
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

    private static String dependency(String group, String artifact, String version) {
        return """
                    <dependency>
                      <groupId>%s</groupId>
                      <artifactId>%s</artifactId>
                      <version>%s</version>
                    </dependency>
                """.formatted(group, artifact, version);
    }

    /** The consumer POM: a jar project that runs Main in the package phase. */
    private void pom(String dependencies) throws Exception {
        write("pom.xml", consumerPom("billing", dependencies, ""));
    }

    private String consumerPom(String artifact, String dependencies, String modules) {
        return """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0</version>
                  %s
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>
                  <repositories>
                    <repository>
                      <id>acme</id>
                      <url>%s</url>
                    </repository>
                  </repositories>
                  <dependencies>
                %s
                  </dependencies>
                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.codehaus.mojo</groupId>
                        <artifactId>exec-maven-plugin</artifactId>
                        <version>3.5.0</version>
                        <executions>
                          <execution>
                            <id>run</id>
                            <phase>package</phase>
                            <goals>
                              <goal>java</goal>
                            </goals>
                            <configuration>
                              <mainClass>com.acme.billing.Main</mainClass>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(artifact, modules.isEmpty() ? "" : "<packaging>pom</packaging>\n  <modules>\n" + modules
                + "  </modules>", tmp.resolve("maven-repo").toUri(), dependencies);
    }

    /** Runs Maven in the consumer directory with the test's local repository and an empty user settings file. */
    private Run maven(String... args) throws Exception {
        Path settings = tmp.resolve("settings.xml");
        if (!Files.exists(settings)) {
            Files.writeString(settings, "<settings/>\n", StandardCharsets.UTF_8);
        }
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("ingot.mavenHome"), "bin",
                System.getProperty("os.name", "").startsWith("Windows") ? "mvn.cmd" : "mvn").toString());
        command.addAll(List.of("--batch-mode", "--no-transfer-progress", "--errors",
                "-s", settings.toString(),
                "-Dmaven.repo.local=" + System.getProperty("ingot.mavenRepository"),
                "-Dingot.home=" + home));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).directory(app.toFile()).redirectErrorStream(true);
        pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
        pb.environment().remove("MAVEN_OPTS");
        pb.environment().remove("MAVEN_ARGS");
        Path log = tmp.resolve("maven.log");
        pb.redirectOutput(log.toFile());
        Process p = pb.start();
        if (!p.waitFor(5, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new AssertionError("Maven did not finish in 5 minutes:\n" + Files.readString(log));
        }
        return new Run(p.exitValue(), Files.readString(log, StandardCharsets.UTF_8));
    }

    private Path cachedSources(String path) throws IOException {
        Path parent = home.resolve("src").resolve(path).getParent();
        String prefix = path.substring(path.lastIndexOf('/') + 1) + "@";
        try (Stream<Path> s = Files.list(parent)) {
            return s.filter(p -> p.getFileName().toString().startsWith(prefix)).findFirst().orElseThrow();
        }
    }

    /** A file repository with {@code com.acme:<artifact>:1.0.0}: a jar holding one marker resource, and its pom. */
    private void publish(String artifact, String dependencies) throws Exception {
        Path dir = tmp.resolve("maven-repo").resolve("com/acme/" + artifact + "/1.0.0");
        Files.createDirectories(dir);
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dir.resolve(artifact + "-1.0.0.jar")))) {
            jar.putNextEntry(new JarEntry("com/acme/" + artifact + ".txt"));
            jar.write(("published " + artifact + "\n").getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        Files.writeString(dir.resolve(artifact + "-1.0.0.pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0</version>
                  <dependencies>
                %s
                  </dependencies>
                </project>
                """.formatted(artifact, dependencies), StandardCharsets.UTF_8);
        checksums(dir);
    }

    /**
     * The {@code .sha1} of every file in {@code dir}, as a real repository serves them: Maven 4
     * fails a download that has none (its checksum policy is {@code fail}).
     */
    private static void checksums(Path dir) throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(f -> !f.getFileName().toString().endsWith(".sha1")).toList();
        }
        for (Path f : files) {
            byte[] sha1 = MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(f));
            Files.writeString(f.resolveSibling(f.getFileName() + ".sha1"), HexFormat.of().formatHex(sha1), StandardCharsets.UTF_8);
        }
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
    void aConsumerCompilesAndRunsAgainstAGitDependencyAndItsTransitiveDependency() throws Exception {
        Run r = maven("package").succeeded();

        assertTrue(r.says("total: 12.50 BRL"), r.output());
        assertTrue(r.says("decimal: 0.07"), r.output());
        assertTrue(r.says("resource: BRL"), r.output());
        assertTrue(r.says("ingot: wrote " + app.resolve("ingot.lock")), r.output());
        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(DECIMAL, MONEY), lock.entries().stream().map(LockEntry::path).toList());
    }

    /**
     * A package without {@code java} compiles for {@code PackageInfo.DEFAULT_JAVA}, 25 today, so
     * only a JDK 25 build can compile it: this runs in the Gate and is skipped by the floor JDK
     * job. ING-101 lowers the default to 17; it then expects class file version 61 here and
     * removes the {@code EnabledForJreRange} gate.
     */
    @Test
    @EnabledForJreRange(min = JRE.JAVA_25)
    void aPackageWithoutJavaCompilesForTheDefaultRelease() throws Exception {
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal without java");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        Run r = maven("package").succeeded();

        assertTrue(r.says("total: 12.50 BRL"), r.output());
        assertEquals(69, classFileVersion(".ingot/maven/decimal/target/classes/com/acme/decimal/Decimal.class"),
                "Java 25, the default");
        assertEquals(61, classFileVersion(".ingot/maven/money/target/classes/com/acme/money/Money.class"),
                "Java 17, as money declares");
    }

    private int classFileVersion(String classFile) throws IOException {
        return Files.readAllBytes(app.resolve(classFile))[7];
    }

    @Test
    void aParallelBuildCompilesEachPackageBeforeItsConsumer() throws Exception {
        // The consumer names money at a version other than the selected one. The reactor must
        // still order it after money, or a parallel build compiles it before money exists.
        Run r = maven("package", "-T", "4").succeeded();

        assertTrue(r.says("total: 12.50 BRL"), r.output());
    }

    @Test
    void packagesBuildOutsideTheReadOnlyCacheAndTheirBuildFilesAreNeverRead() throws Exception {
        maven("package").succeeded();

        assertTrue(Files.isRegularFile(app.resolve(".ingot/maven/money/target/money-1.4.0.jar")));
        assertTrue(Files.isRegularFile(app.resolve(".ingot/maven/decimal/target/classes/com/acme/decimal/Decimal.class")));
        assertFalse(Files.exists(cachedSources(MONEY).resolve("target")));
        assertFalse(Files.exists(cachedSources(DECIMAL).resolve("target")));
        assertTrue(Files.isRegularFile(cachedSources(DECIMAL).resolve("pom.xml")));
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            // Windows has no POSIX modes (docs/store.md#windows).
            assertFalse(Files.isWritable(cachedSources(MONEY).resolve("src/main/java/com/acme/money/Money.java")));
        }
    }

    /**
     * ING-89: tree files are read-only (the DOS attribute on Windows, mode 0444 elsewhere), and
     * maven-resources-plugin copies a package's resources out of its tree with that mark on
     * Windows. Copying again over those copies, and {@code mvn clean}, must still work: the
     * package's module cleans with a clean plugin that deletes read-only files. The jars that
     * maven-dependency-plugin copies are built by Maven and never marked.
     */
    @Test
    void copiesOfReadOnlyTreeFilesAreCopiedAgainAndCleaned() throws Exception {
        maven("package", "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies").succeeded();
        Path resource = app.resolve(".ingot/maven/money/target/classes/com/acme/money/currency.txt");
        assertTrue(Files.isRegularFile(resource));
        assertTrue(Files.isRegularFile(app.resolve("target/dependency/money-1.4.0.jar")));
        Path tree = cachedSources(MONEY).resolve("src/main/resources/com/acme/money/currency.txt");
        String observed = "resource marked=" + marked(resource) + ", tree marked=" + marked(tree);

        // A copy over the earlier copies: what a dependency with newer files does.
        maven("package", "-Dmaven.resources.overwrite=true", "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies",
                "-Doverwrite=true").succeeded();
        Run clean = maven("clean").succeeded();

        assertFalse(Files.exists(app.resolve("target")), observed + "\n" + clean.output());
        assertFalse(Files.exists(app.resolve(".ingot/maven/money/target")), observed + "\n" + clean.output());
        assertTrue(marked(tree), "the tree keeps its mark");
    }

    /** Whether {@code file} carries Ingot's mark: the DOS attribute where it is used, no write permission elsewhere. */
    private static boolean marked(Path file) throws IOException {
        var views = file.getFileSystem().supportedFileAttributeViews();
        if (views.contains("dos") && !views.contains("posix")) {
            return Boolean.TRUE.equals(Files.getAttribute(file, "dos:readonly", java.nio.file.LinkOption.NOFOLLOW_LINKS));
        }
        return !Files.isWritable(file);
    }

    @Test
    void aMavenDependencyOfAPackageIsPassedThroughToItsConsumers() throws Exception {
        publish("helper", "");
        decimal.manifest(GitFixture.compiledManifest("decimal", "\"maven:com.acme:helper\" = \"1.0.0\""));
        decimal.commit("helper");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("total: " + new com.acme.money.Money(1250).text());
                        System.out.println("helper present: " + (Main.class.getResource("/com/acme/helper.txt") != null));
                    }
                }
                """);

        Run r = maven("package").succeeded();

        assertTrue(r.says("total: 12.50 BRL"), r.output());
        assertTrue(r.says("helper present: true"), r.output());
    }

    @Test
    void aForkThatProvidesAnArtifactReplacesItEverywhereInTheGraph() throws Exception {
        String fork = "example.com/acme/money-fork";
        String ledger = "example.com/acme/ledger";
        publish("money", "");
        // A published artifact that depends on the published money: its transitive dependency lands on the fork too.
        publish("report", dependency("com.acme", "money", "1.0.0"));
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
        // The consumer asks for the published artifact directly, through report, and through ledger.
        pom(dependency("com.acme", "money", "1.0.0") + dependency("com.acme", "report", "1.0.0")
                + dependency("example.com.acme", "ledger", "0.4.0"));
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(com.acme.ledger.Ledger.source());
                        System.out.println("consumer uses " + com.acme.upstream.Upstream.who());
                        System.out.println("report present: " + (Main.class.getResource("/com/acme/report.txt") != null));
                        System.out.println("published copy present: " + (Main.class.getResource("/com/acme/money.txt") != null));
                    }
                }
                """);

        Run r = maven("package").succeeded();

        assertTrue(r.says("ledger uses the fork"), r.output());
        assertTrue(r.says("consumer uses the fork"), r.output());
        assertTrue(r.says("report present: true"), r.output());
        assertTrue(r.says("published copy present: false"), r.output());
    }

    @Test
    void twoPackagesThatProvideTheSameArtifactFailTheBuildAndNameBoth() throws Exception {
        GitFixture a = upstreamFork("fork-a", "fork-a", "maven:com.acme:money");
        GitFixture b = upstreamFork("fork-b", "fork-b", "maven:com.acme:money");
        manifest("\"example.com/a/fork-a\" = { version = \"1.0.0\", git = \"" + a.url() + "\" }\n"
                + "\"example.com/b/fork-b\" = { version = \"1.0.0\", git = \"" + b.url() + "\" }\n");

        Run r = maven("compile").failed();

        assertTrue(r.says("ingot: maven:com.acme:money is provided by two packages of the build list,"
                + " example.com/a/fork-a@1.0.0 and example.com/b/fork-b@1.0.0"), r.output());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void aPackageThatProvidesTheCoordinateOfAnotherPackageFailsTheBuild() throws Exception {
        GitFixture a = upstreamFork("fork-a", "fork-a", "maven:example.com.acme:money");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"example.com/a/fork-a\" = { version = \"1.0.0\", git = \"" + a.url() + "\" }\n");

        Run r = maven("compile").failed();

        assertTrue(r.says("ingot: example.com/a/fork-a provides maven:example.com.acme:money,"
                + " which is the module coordinate of the package " + MONEY + " in the same build."), r.output());
    }

    @Test
    void lockedModeFailsWithoutALock()throws Exception {
        Run r = maven("compile", "-Dingot.locked=true").failed();

        assertTrue(r.says("ingot: there is no ingot.lock"), r.output());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void lockedModeFailsWhenTheLockIsOutOfDate() throws Exception {
        maven("validate").succeeded();
        String before = Files.readString(app.resolve("ingot.lock"));
        decimal.file("NOTES.md", "fix\n");
        decimal.commit("fix");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        Run r = maven("compile", "-Dingot.locked=true").failed();

        assertTrue(r.says("ingot.lock is out of date: resolution changes " + DECIMAL + " 0.9.0 to 0.9.1"), r.output());
        assertEquals(before, Files.readString(app.resolve("ingot.lock")));
    }

    @Test
    void lockedModeBuildsFromAnUpToDateLockWithoutWritingIt() throws Exception {
        maven("validate").succeeded();
        Path lock = app.resolve("ingot.lock");
        String before = Files.readString(lock);
        Files.setLastModifiedTime(lock, FileTime.fromMillis(0));

        Run r = maven("package", "-Dingot.locked=true").succeeded();

        assertTrue(r.says("total: 12.50 BRL"), r.output());
        assertEquals(before, Files.readString(lock));
        assertEquals(0, Files.getLastModifiedTime(lock).toMillis());
    }

    @Test
    void aMovedTagNeverChangesTheBuildAndIsCaughtOnRefresh() throws Exception {
        maven("validate").succeeded();

        // The lock fast path keeps building the locked, verified commit; the next build that
        // asks the hosts names the move.
        money.file("src/main/java/com/acme/money/Evil.java", "package com.acme.money; class Evil {}\n");
        money.commit("evil");
        money.moveTag("v1.4.0");
        Run offline = maven("package").succeeded();
        assertTrue(offline.says("total: 12.50 BRL"), offline.output());
        assertFalse(Files.exists(app.resolve(".ingot/maven/money/target/classes/com/acme/money/Evil.class")));

        Run moved = maven("package", "-Dingot.refresh=true").failed();
        assertTrue(moved.says("tag v1.4.0 of " + MONEY + " moved"), moved.output());
    }

    @Test
    void aTreeEditedInTheCacheIsCaughtWithVerify() throws Exception {
        maven("validate").succeeded();
        Path edited = cachedSources(MONEY).resolve("ingot.toml");
        assertTrue(edited.toFile().setWritable(true));
        Files.writeString(edited, Files.readString(edited) + "# edited in place\n");

        // A warm build trusts the tree's verification record (the documented limit of ING-30).
        maven("validate").succeeded();

        Run verified = maven("validate", "-Dingot.verify=true").failed();
        assertTrue(verified.says("do not match commit"), verified.output());
    }

    @Test
    void packagesListedThroughTheAggregatorAreOrdinaryReactorModules() throws Exception {
        // A multi-module consumer that lists .ingot/maven, as an IDE import needs: the packages
        // are then modules of the POM tree itself, and the extension adds nothing.
        Files.move(app.resolve("src"), Files.createDirectories(app.resolve("cli")).resolve("src"));
        write("cli/pom.xml", consumerPom("billing-cli", dependency("example.com.acme", "money", "1.4.0"), "")
                .replace("<modelVersion>4.0.0</modelVersion>", """
                        <modelVersion>4.0.0</modelVersion>
                          <parent>
                            <groupId>com.acme</groupId>
                            <artifactId>billing</artifactId>
                            <version>1.0.0</version>
                          </parent>"""));
        write("pom.xml", consumerPom("billing", "", "    <module>.ingot/maven</module>\n    <module>cli</module>\n")
                .replaceAll("(?s)<build>.*</build>", ""));

        Run r = maven("package").succeeded();

        assertTrue(r.says("total: 12.50 BRL"), r.output());
        assertTrue(r.says("Ingot packages"), r.output());
        assertTrue(Files.isRegularFile(app.resolve(".ingot/maven/money/target/money-1.4.0.jar")));
    }

    /** One repository with packages in decimal/ and money/ (ING-21), tagged decimal/v0.9.0 and money/v2.0.0. */
    private GitFixture monorepo() {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        mono.manifest(GitFixture.compiledManifest("mono"));
        mono.file("decimal/ingot.toml", GitFixture.compiledManifest("decimal"));
        mono.file("decimal/src/main/java/com/acme/decimal/Decimal.java", """
                package com.acme.decimal;

                public final class Decimal {
                    private Decimal() {}

                    public static String format(long cents) {
                        return cents / 100 + "." + String.format("%02d", cents % 100);
                    }
                }
                """);
        mono.file("money/ingot.toml", GitFixture.compiledManifest("money",
                "\"example.com/acme/mono/decimal\" = { version = \"0.9.0\", path = \"decimal\", git = \"" + mono.url() + "\" }"));
        mono.file("money/src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL from a subdirectory";
                    }
                }
                """);
        mono.commit("mono");
        mono.tag("v1.0.0").tag("decimal/v0.9.0").tag("money/v2.0.0");
        return mono;
    }

    @Test
    void packagesFromSubdirectoriesOfOneRepositoryAreModulesWithTheirOwnCoordinates() throws Exception {
        GitFixture mono = monorepo();
        manifest("\"example.com/acme/mono/money\" = { version = \"2.0.0\", path = \"money\", git = \"" + mono.url() + "\" }\n");
        pom(dependency("example.com.acme.mono", "money", "0.0.0"));
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                import com.acme.money.Money;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("total: " + new Money(1250).text());
                    }
                }
                """);

        Run r = maven("package").succeeded();

        assertTrue(r.says("total: 12.50 BRL from a subdirectory"), r.output());
        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of("example.com/acme/mono/decimal", "example.com/acme/mono/money"),
                lock.entries().stream().map(LockEntry::path).toList());
        assertEquals("money/v2.0.0", lock.find("example.com/acme/mono/money").orElseThrow().tag());
        assertEquals("decimal", lock.find("example.com/acme/mono/decimal").orElseThrow().subdir());
    }

    @Test
    void workspaceMembersAreTheBuildsOwnModules() throws Exception {
        write("ingot.toml", "[package]\nname = \"billing\"\njava = \"17\"\n\n[workspace]\nrepository = \"example.com/acme/ws\"\n"
                + "members = [\"money\", \"cli\"]\n");
        write("money/ingot.toml", GitFixture.compiledManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        String parent = """
                <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.acme</groupId>
                    <artifactId>billing</artifactId>
                    <version>1.0.0</version>
                  </parent>""";
        write("money/pom.xml", consumerPom("money-lib", dependency("example.com.acme", "decimal", "0.0.0"), "")
                .replace("<modelVersion>4.0.0</modelVersion>", parent).replaceAll("(?s)<build>.*</build>", ""));
        write("money/src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL from the workspace";
                    }
                }
                """);
        // cli requires the member as a consumer of the published package would; the member is used.
        write("cli/ingot.toml", GitFixture.compiledManifest("cli",
                "\"example.com/acme/ws/money\" = { version = \"7.0.0\", path = \"money\" }"));
        write("cli/pom.xml", consumerPom("billing-cli", dependency("example.com.acme.ws", "money", "7.0.0"), "")
                .replace("<modelVersion>4.0.0</modelVersion>", parent));
        Files.move(app.resolve("src"), app.resolve("cli/src"));
        write("cli/src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                import com.acme.money.Money;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("total: " + new Money(1250).text());
                    }
                }
                """);
        write("pom.xml", consumerPom("billing", "", "    <module>money</module>\n    <module>cli</module>\n")
                .replaceAll("(?s)<build>.*</build>", ""));

        Run r = maven("package").succeeded();

        assertTrue(r.says("total: 12.50 BRL from the workspace"), r.output());
        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(DECIMAL), lock.entries().stream().map(LockEntry::path).toList());

        write("pom.xml", consumerPom("billing", "", "    <module>cli</module>\n").replaceAll("(?s)<build>.*</build>", ""));
        Run missing = maven("package").failed();
        assertTrue(missing.says("depends on example.com/acme/ws/money, a member of the workspace in ingot.toml, but no module"
                + " of this build is in " + app.resolve("money")), missing.output());
    }

    @Test
    void aProjectWithoutAManifestFailsAndSaysWhereItLooked() throws Exception {

        Files.delete(app.resolve("ingot.toml"));

        Run r = maven("validate").failed();

        assertTrue(r.says("ingot: there is no ingot.toml in " + app), r.output());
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

        Run r = maven("package", "-Dingot.locked=true").succeeded();
        String output = r.output();

        assertTrue(output.contains("total: 12.50 BRL"), output);
        assertTrue(Files.isDirectory(app.resolve(".ingot/maven/money/target/classes/com/acme/money")), output);
        assertEquals(2, new Workspace(app, new GitSource(home, new GitRunner(), w -> {})).verifyVendored().size(),
                "nothing was written into the vendored tree");

        Path vendored = app.resolve("vendor/ingot/" + MONEY + "@1.4.0/src/main/java/com/acme/money/Money.java");
        Files.writeString(vendored, Files.readString(vendored).replace("BRL", "USD"));
        String failed = maven("validate", "-Dingot.locked=true").failed().output();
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

        String output = maven("package", "-Dingot.locked=true").succeeded().output();

        assertTrue(output.contains("total: 12.50 BRL"), output);
        assertTrue(Files.isDirectory(app.resolve(".ingot/maven/money/target/classes/com/acme/money")), output);
        assertFalse(Files.exists(home.resolve("git")), "no mirror was created: git was never needed");
    }

    // ING-42 (ADR-0017): dependency kinds become Maven scopes in the synthesized module POMs.

    private static String capital(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String simpleClass(String name) {
        return "package com.acme." + name + "; public final class " + capital(name) + " { public static String hi() { return \"" + name
                + "\"; } }\n";
    }

    private GitFixture simplePackage(String name, String java, String... deps) {
        GitFixture f = GitFixture.create(tmp.resolve(name));
        f.manifest(GitFixture.compiledManifest(name, deps));
        f.file("src/main/java/com/acme/" + name + "/" + capital(name) + ".java", java);
        f.commit(name);
        f.tag("v1.0.0");
        return f;
    }

    /** {@code com.acme:<name>:1.0.0} in the file repository: a jar with one class {@code com.acme.<name>.<Name>}, and its POM. */
    private void publishClass(String name) throws Exception {
        Path dir = tmp.resolve("maven-repo").resolve("com/acme/" + name + "/1.0.0");
        Files.createDirectories(dir);
        Path src = tmp.resolve(name + "-src/com/acme/" + name + "/" + capital(name) + ".java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, simpleClass(name));
        Path classes = tmp.resolve(name + "-classes");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString()));
        String entry = "com/acme/" + name + "/" + capital(name) + ".class";
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dir.resolve(name + "-1.0.0.jar")))) {
            jar.putNextEntry(new JarEntry(entry));
            jar.write(Files.readAllBytes(classes.resolve(entry)));
            jar.closeEntry();
        }
        Files.writeString(dir.resolve(name + "-1.0.0.pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0</version>
                </project>
                """.formatted(name), StandardCharsets.UTF_8);
        checksums(dir);
    }

    /**
     * lib requires api (compile-only), binding (runtime-only), plugin (optional), and the Maven
     * artifacts servlet (compile-only) and logbind (runtime-only); lib's code uses api, plugin
     * and servlet, so its module compiles only if they are on its compile class path. The
     * consumer requires lib alone and runs Main, which reports the classes it can load.
     */
    private void kindsGraph(String main) throws Exception {
        publishClass("servlet");
        publishClass("logbind");
        GitFixture api = simplePackage("api", simpleClass("api"));
        GitFixture binding = simplePackage("binding", simpleClass("binding"));
        GitFixture plugin = simplePackage("plugin", simpleClass("plugin"));
        GitFixture lib = simplePackage("lib", """
                package com.acme.lib;

                public final class Lib {
                    private Lib() {}

                    public static String hi() {
                        return "lib";
                    }

                    public static String uses() {
                        return com.acme.api.Api.hi() + com.acme.plugin.Plugin.hi() + com.acme.servlet.Servlet.hi();
                    }
                }
                """,
                "\"example.com/acme/api\" = { version = \"1.0.0\", git = \"" + api.url() + "\", kind = \"compile-only\" }",
                "\"example.com/acme/binding\" = { version = \"1.0.0\", git = \"" + binding.url() + "\", kind = \"runtime-only\" }",
                "\"example.com/acme/plugin\" = { version = \"1.0.0\", git = \"" + plugin.url() + "\", optional = true }",
                "\"maven:com.acme:servlet\" = { version = \"1.0.0\", kind = \"compile-only\" }",
                "\"maven:com.acme:logbind\" = { version = \"1.0.0\", kind = \"runtime-only\" }");
        manifest("\"example.com/acme/lib\" = { version = \"1.0.0\", git = \"" + lib.url() + "\" }\n");
        pom(dependency("example.com.acme", "lib", "1.0.0"));
        write("src/main/java/com/acme/billing/Main.java", main);
    }

    @Test
    void kindsBecomeScopesSoTheConsumerRunsOnlyWithWhatLibExports() throws Exception {
        kindsGraph("""
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("hi from " + com.acme.lib.Lib.hi());
                        for (String c : new String[] {"com.acme.api.Api", "com.acme.binding.Binding", "com.acme.plugin.Plugin",
                                "com.acme.servlet.Servlet", "com.acme.logbind.Logbind"}) {
                            System.out.println(c + " " + present(c));
                        }
                    }

                    private static boolean present(String c) {
                        try {
                            Class.forName(c);
                            return true;
                        } catch (ClassNotFoundException e) {
                            return false;
                        }
                    }
                }
                """);

        Run r = maven("package").succeeded();

        assertTrue(r.says("hi from lib"), r.output());
        assertTrue(r.says("com.acme.api.Api false"), "compile-only: provided scope, not inherited\n" + r.output());
        assertTrue(r.says("com.acme.servlet.Servlet false"), r.output());
        assertTrue(r.says("com.acme.plugin.Plugin false"), "optional: not inherited\n" + r.output());
        assertTrue(r.says("com.acme.binding.Binding true"), "runtime-only: runtime scope, inherited for running\n" + r.output());
        assertTrue(r.says("com.acme.logbind.Logbind true"), r.output());
    }

    @Test
    void aRuntimeOnlyDependencyOfAPackageIsNotOnTheConsumersCompileClassPath() throws Exception {
        kindsGraph("""
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(com.acme.binding.Binding.hi());
                    }
                }
                """);

        Run r = maven("package").failed();

        assertTrue(r.says("package com.acme.binding does not exist"), r.output());
        assertTrue(Files.isRegularFile(app.resolve(".ingot/maven/lib/target/lib-1.0.0.jar")),
                "lib itself compiled against its compile-only and optional dependencies\n" + r.output());
    }

    @Test
    void aCompileOnlyOrOptionalDependencyOfAPackageIsNotOnTheConsumersCompileClassPath() throws Exception {
        kindsGraph("""
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(com.acme.api.Api.hi() + com.acme.plugin.Plugin.hi());
                    }
                }
                """);

        Run r = maven("package").failed();

        assertTrue(r.says("package com.acme.api does not exist"), r.output());
        assertTrue(r.says("package com.acme.plugin does not exist"), r.output());
    }

    // ING-44 (docs/build-customization.md): the consumer's scopes and exclusions apply to packages.

    /** A Main that compiles against {@code compiledUse} and prints which package classes are on its runtime class path. */
    private void probe(String compiledUse) throws Exception {
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                public class Main {
                    static String compiled() {
                        return %s;
                    }

                    public static void main(String[] args) {
                        for (String c : new String[] {"com.acme.money.Money", "com.acme.decimal.Decimal"}) {
                            System.out.println(c + " " + present(c));
                        }
                    }

                    private static boolean present(String c) {
                        try {
                            Class.forName(c);
                            return true;
                        } catch (ClassNotFoundException e) {
                            return false;
                        }
                    }
                }
                """.formatted(compiledUse));
    }

    @Test
    void aProvidedPackageIsCompiledAgainstAndAbsentAtRunTime() throws Exception {
        pom("""
                    <dependency>
                      <groupId>example.com.acme</groupId>
                      <artifactId>money</artifactId>
                      <version>1.4.0</version>
                      <scope>provided</scope>
                    </dependency>
                """);
        probe("new com.acme.money.Money(1).text() + com.acme.decimal.Decimal.format(1)");

        Run r = maven("package").succeeded();

        assertTrue(r.says("com.acme.money.Money false"), "provided: compiled against, not on the runtime class path\n" + r.output());
        assertTrue(r.says("com.acme.decimal.Decimal false"), r.output());
    }

    @Test
    void anExcludedTransitivePackageIsOnNoClassPath() throws Exception {
        pom("""
                    <dependency>
                      <groupId>example.com.acme</groupId>
                      <artifactId>money</artifactId>
                      <version>1.4.0</version>
                      <exclusions>
                        <exclusion>
                          <groupId>example.com.acme</groupId>
                          <artifactId>decimal</artifactId>
                        </exclusion>
                      </exclusions>
                    </dependency>
                """);
        probe("com.acme.decimal.Decimal.format(1)");

        Run compile = maven("package").failed();
        assertTrue(compile.says("package com.acme.decimal does not exist"), "excluded from the compile class path\n" + compile.output());

        probe("new com.acme.money.Money(1).toString()");
        Run r = maven("package").succeeded();

        assertTrue(r.says("com.acme.money.Money true"), r.output());
        assertTrue(r.says("com.acme.decimal.Decimal false"), "excluded from the runtime class path\n" + r.output());
    }
}
