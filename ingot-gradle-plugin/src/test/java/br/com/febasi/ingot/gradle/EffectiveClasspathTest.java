package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-74: a package that needs a Maven artifact is compiled by {@code ingotCompile} against the
 * class path Gradle resolved, and a platform the consumer applies to every project can raise the
 * artifact's version. Its output is keyed by that effective class path, so two consumers that
 * resolve different versions never share bytecode, whatever the build order, and two consumers
 * that resolve the same class path share one output.
 *
 * <p>The artifact {@code com.acme:helper} has a constant that differs between 1.0.0 and 2.0.0;
 * {@code javac} inlines it into the package, so the value a consumer prints is the version the
 * package was compiled against.
 */
class EffectiveClasspathTest {
    private static final String RATES = "example.com/acme/rates";

    @TempDir
    Path tmp;

    private GitFixture rates;
    private Path repository;

    @BeforeEach
    void setUp() throws Exception {
        repository = tmp.resolve("maven-repo");
        helper("1.0.0", 1);
        helper("2.0.0", 2);
        bom("2.0.0");
        rates = GitFixture.create(tmp.resolve("rates"));
        rates.manifest(GitFixture.compiledManifest("rates", "\"maven:com.acme:helper\" = \"1.0.0\""));
        rates.file("src/main/java/com/acme/rates/Rate.java", """
                package com.acme.rates;

                public final class Rate {
                    private Rate() {}

                    public static int compiledAgainst() {
                        return com.acme.helper.Helper.VERSION;
                    }

                    public static void main(String[] args) {
                        System.out.println("rates compiled against helper " + compiledAgainst());
                    }
                }
                """);
        rates.commit("rates");
        rates.tag("v1.0.0");
    }

    @Test
    void aConsumerWithARaisedVersionDoesNotReuseTheOutputOfAnEarlierPlainConsumer() throws Exception {
        Path home = tmp.resolve("home");
        Path plain = consumer("plain", false);
        Path raised = consumer("raised", true);

        assertCompiledAgainst(1, plain, home);
        assertCompiledAgainst(2, raised, home);
        assertCompiledAgainst(1, plain, home);
        assertEquals(2, outputs(home), "one output per effective class path");
    }

    @Test
    void aPlainConsumerDoesNotReuseTheOutputOfAnEarlierConsumerWithARaisedVersion() throws Exception {
        Path home = tmp.resolve("home");
        Path plain = consumer("plain", false);
        Path raised = consumer("raised", true);

        assertCompiledAgainst(2, raised, home);
        assertCompiledAgainst(1, plain, home);
        assertCompiledAgainst(2, raised, home);
        assertEquals(2, outputs(home), "one output per effective class path");
    }

    @Test
    void consumersWithTheSameEffectiveClassPathShareOneOutput() throws Exception {
        Path home = tmp.resolve("home");
        Path first = consumer("first", true);
        Path second = consumer("second", true);

        assertCompiledAgainst(2, first, home);
        List<String> jars = jars(home);
        assertCompiledAgainst(2, second, home);

        assertEquals(jars, jars(home), "the second consumer stores nothing new: it found the first one's output");
        BuildResult binary = gradle(second, home, "run").build();
        assertNull(binary.task(":ingot:rates:compileJava"), "the second consumer consumes the shared jar");
        assertTrue(binary.getOutput().contains("compiled against helper 2"), binary.getOutput());
    }

    @Test
    void aPlatformAddedAfterTheOutputWasChosenNeverRunsOnStaleBytecode() throws Exception {
        Path home = tmp.resolve("home");
        Path app = consumer("app", false);
        assertCompiledAgainst(1, app, home);

        consumer("app", true);
        BuildResult changed = gradle(app, home, "run").run();

        assertFalse(changed.getOutput().contains("compiled against helper 1"), "stale bytecode ran:\n" + changed.getOutput());
        assertEquals(TaskOutcome.FAILED, changed.task(":ingot:rates:ingotCheck").getOutcome(), changed.getOutput());
        assertTrue(changed.getOutput().contains("run the build again"), changed.getOutput());
        assertNull(changed.task(":compileJava"), "nothing compiled against the old output");
        assertCompiledAgainst(2, app, home);
    }

    @Test
    void aClassPathRecordInTheProjectDirectoryHasNoEffect() throws Exception {
        Path home = tmp.resolve("home");
        Path plain = consumer("plain", false);
        Path raised = consumer("raised", true);
        assertCompiledAgainst(2, raised, home);
        assertCompiledAgainst(1, plain, home);

        // A record committed to the checkout (or planted in it) names the raised consumer's output.
        String planned = plannedKey(plain, home);
        List<String> raisedLines = recordedClasspath(home, "2");
        Path forged = plain.resolve(".gradle/ingot/classpaths").resolve(planned);
        Files.createDirectories(forged.getParent());
        Files.writeString(forged, "ingot.classpath/1\n" + String.join("\n", raisedLines) + "\n");
        delete(plain.resolve("build"));

        BuildResult r = gradle(plain, home, "run").run();

        assertFalse(r.getOutput().contains("compiled against helper 2"), "a project file chose the bytecode:\n" + r.getOutput());
        assertTrue(r.getOutput().contains("compiled against helper 1"), "a project file is not even read:\n" + r.getOutput());

        // The same record planted where Ingot keeps them, in the Ingot home: at most a loud failure.
        try (Stream<Path> dirs = Files.list(home.resolve("bindings"))) {
            for (Path d : dirs.toList()) {
                Files.writeString(d.resolve(planned), "ingot.classpath/1\n" + String.join("\n", raisedLines) + "\n");
            }
        }
        BuildResult planted = gradle(plain, home, "run").run();
        assertFalse(planted.getOutput().contains("compiled against helper 2"), "a planted record chose the bytecode:\n"
                + planted.getOutput());
        assertCompiledAgainst(1, plain, home);
    }

    @Test
    void aFreshCheckoutWithAWarmHomeConsumesTheOutputAtOnce() throws Exception {
        Path home = tmp.resolve("home");
        Path first = consumer("ci", true);
        assertCompiledAgainst(2, first, home);

        // Another checkout of the same commit: ingot.lock and the sources, no .gradle and no build.
        Path fresh = consumer("ci-fresh", true);
        Files.copy(first.resolve("ingot.lock"), fresh.resolve("ingot.lock"), StandardCopyOption.REPLACE_EXISTING);
        BuildResult r = gradle(fresh, home, "run", "-Pingot.locked=true").build();

        assertTrue(r.getOutput().contains("compiled against helper 2"), r.getOutput());
        assertNull(r.task(":ingot:rates:compileJava"), "the default key from ingot.lock finds the output:\n" + r.getOutput());
    }

    @Test
    void aDirectoryAddedToTheClassPathByHandEntersTheKeyByItsContentNotItsPath() throws Exception {
        Path home = tmp.resolve("home");
        Path one = withExtra(consumer("one", false), "extra-one", "a");
        Path two = withExtra(consumer("two", false), "extra-two", "a");
        Path three = withExtra(consumer("three", false), "extra-three", "b");

        assertCompiledAgainst(1, one, home);
        assertCompiledAgainst(1, two, home);
        assertEquals(1, outputs(home), "the same content under another path shares the output");
        assertCompiledAgainst(1, three, home);
        assertEquals(2, outputs(home), "other content is another class path");
    }

    /** Adds a directory holding {@code content} to the main compile class path of every Java project, rates included. */
    private Path withExtra(Path consumer, String name, String content) throws IOException {
        Path extra = tmp.resolve(name);
        write(extra, "extra.txt", content);
        Files.writeString(consumer.resolve("build.gradle.kts"), Files.readString(consumer.resolve("build.gradle.kts")) + """

                allprojects {
                    pluginManager.withPlugin("java") {
                        extensions.getByType<SourceSetContainer>()["main"].compileClasspath += files("%s")
                    }
                }
                """.formatted(extra.toString().replace("\\", "/")));
        return consumer;
    }

    @Test
    void aLockedBuildFailsUntilTheLockRecordsTheClassPathItResolves() throws Exception {
        Path home = tmp.resolve("home");
        Path app = consumer("app", false);
        assertCompiledAgainst(1, app, home);

        // The class path changes, and CI builds the commit with the old ingot.lock.
        consumer("app", true);
        for (int run = 1; run <= 2; run++) {
            BuildResult locked = gradle(app, home, "run", "-Pingot.locked=true").buildAndFail();
            assertFalse(locked.getOutput().contains("compiled against helper"), "run " + run + " ran bytecode:\n" + locked.getOutput());
            assertTrue(locked.getOutput().contains("update ingot.lock"), "run " + run + ":\n" + locked.getOutput());
        }

        gradle(app, home, "run").run();
        assertCompiledAgainst(2, app, home);
        BuildResult after = gradle(app, home, "run", "-Pingot.locked=true").build();
        assertTrue(after.getOutput().contains("compiled against helper 2"), after.getOutput());
    }

    @Test
    void aLockedBuildOfAPackageWithoutARecordedClassPathBuildsItAndTrustsNoRecord() throws Exception {
        Path home = tmp.resolve("home");
        Path first = consumer("first", true);
        assertCompiledAgainst(2, first, home);
        String lock = Files.readString(first.resolve("ingot.lock"));
        int at = lock.indexOf("\n[[classpath]]");

        Path ci = consumer("ci", true);
        Files.writeString(ci.resolve("ingot.lock"), at < 0 ? lock : lock.substring(0, at) + "\n");
        List<String> records = records(home);
        for (int run = 1; run <= 2; run++) {
            BuildResult r = gradle(ci, home, "run", "-Pingot.locked=true").build();
            assertTrue(r.getOutput().contains("compiled against helper 2"), r.getOutput());
            assertNotNull(r.task(":ingot:rates:compileJava"), "run " + run + ": built as a project, no record trusted\n" + r.getOutput());
            assertEquals(records, records(home), "run " + run + ": a locked build without [[classpath]] writes no record");
        }
    }

    @Test
    void aLockedBuildNeverTrustsARecordThatDisagreesWithTheLock() throws Exception {
        Path home = tmp.resolve("home");
        Path raised = consumer("raised", true);
        Path plain = consumer("plain", false);
        assertCompiledAgainst(2, raised, home);
        assertCompiledAgainst(1, plain, home);
        String planned = plannedKey(plain, home);
        List<String> raisedLines = recordedClasspath(home, "2");
        try (Stream<Path> dirs = Files.list(home.resolve("bindings"))) {
            for (Path d : dirs.toList()) {
                Files.writeString(d.resolve(planned), "ingot.classpath/1\n" + String.join("\n", raisedLines) + "\n");
            }
        }

        BuildResult r = gradle(plain, home, "run", "-Pingot.locked=true").build();

        assertTrue(r.getOutput().contains("compiled against helper 1"), "the lock's key, not the record's:\n" + r.getOutput());
    }

    /** The class path records of every checkout in {@code home}. */
    private static List<String> records(Path home) throws IOException {
        Path bindings = home.resolve("bindings");
        if (!Files.isDirectory(bindings)) {
            return List.of();
        }
        try (Stream<Path> s = Files.walk(bindings)) {
            return s.filter(Files::isRegularFile).map(p -> bindings.relativize(p).toString()).sorted().toList();
        }
    }

    @Test
    void everyTaskThatCompilesOrRunsAgainstThePackageWaitsForItsCheck() throws Exception {
        Path home = tmp.resolve("home");
        Path app = consumer("app", false);
        // A project without JavaCompile: a compile task of another language and a JavaExec.
        write(app, "tool/build.gradle.kts", """
                plugins {
                    base
                }

                val cp = configurations.create("cp") {
                    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
                }
                dependencies {
                    "cp"(ingot("example.com/acme/rates"))
                }

                abstract class ProbeCompile : AbstractCompile() {
                    @TaskAction
                    fun compile() { println("probe compile ran") }
                }

                // Stands for Kotlin's compile task, matched by its type name; the Kotlin plugin is not
                // applied here, it would need the plugin portal in every test run.
                abstract class ProbeKotlinCompile : DefaultTask() {
                    @TaskAction
                    fun compile() { println("probe kotlin ran") }
                }

                tasks.register<ProbeCompile>("probeCompile") {
                    classpath = cp
                    source(layout.projectDirectory.file("build.gradle.kts"))
                    destinationDirectory = layout.buildDirectory.dir("probe")
                    sourceCompatibility = "25"
                    targetCompatibility = "25"
                }
                tasks.register<ProbeKotlinCompile>("probeKotlin")
                tasks.register<JavaExec>("probeRun") {
                    classpath = cp
                    mainClass = "com.acme.rates.Rate"
                }
                """);
        write(app, "member/build.gradle.kts", """
                plugins {
                    `java-library`
                }

                dependencies {
                    implementation(ingot("example.com/acme/rates"))
                }
                """);
        Files.writeString(app.resolve("settings.gradle.kts"), Files.readString(app.resolve("settings.gradle.kts"))
                + "include(\"tool\", \"member\")\n");
        assertCompiledAgainst(1, app, home);

        consumer("app", true);
        Files.writeString(app.resolve("settings.gradle.kts"), Files.readString(app.resolve("settings.gradle.kts"))
                + "include(\"tool\", \"member\")\n");
        for (String task : List.of(":tool:probeRun", ":tool:probeCompile", ":tool:probeKotlin", ":member:test")) {
            BuildResult r = gradle(app, home, task).buildAndFail();
            assertEquals(TaskOutcome.FAILED, r.task(":ingot:rates:ingotCheck").getOutcome(), task + ":\n" + r.getOutput());
            assertNull(r.task(task), task + " ran before the check:\n" + r.getOutput());
            assertFalse(r.getOutput().contains("rates compiled against helper 1"), r.getOutput());
            // The check recorded the new class path: undo it, so the next task sees the stale output again.
            delete(home.resolve("bindings"));
            Files.writeString(app.resolve("ingot.lock"), Files.readString(app.resolve("ingot.lock"))
                    .replaceAll("version = \"2.0.0\"", "version = \"1.0.0\"")
                    .replaceAll("hash = \"sha256:" + sha256(repository.resolve("com/acme/helper/2.0.0/helper-2.0.0.jar")) + "\"",
                            "hash = \"sha256:" + sha256(repository.resolve("com/acme/helper/1.0.0/helper-1.0.0.jar")) + "\""));
        }
    }

    private static String sha256(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    /** The planned key of rates for {@code consumer}, computed by the core from its lock, as the plugin does. */
    private static String plannedKey(Path consumer, Path home) {
        Workspace.LockResult r = new Workspace(consumer, new GitSource(home, new GitRunner(), w -> {})).lock(true, false);
        return new OutputCache(home, w -> {}).plan(r.resolution(), r.sources(), r.lockfile()).get(RATES).key();
    }

    /** The class path lines of the stored rates output compiled against helper {@code version}. */
    private static List<String> recordedClasspath(Path home, String version) throws IOException {
        try (Stream<Path> s = Files.list(home.resolve("build"))) {
            for (Path entry : s.filter(p -> p.getFileName().toString().length() == 64).toList()) {
                List<String> lines = Files.readAllLines(entry.resolve("ingot-output"));
                List<String> classpath = lines.stream().filter(l -> l.startsWith("classpath ")).map(l -> l.substring(10)).toList();
                if (classpath.stream().anyMatch(l -> l.contains("helper") && l.contains(version + ".0.0"))) {
                    return classpath;
                }
            }
        }
        throw new AssertionError("no output compiled against helper " + version);
    }

    private static void delete(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }

    /** Runs the consumer twice: the first build may compile from source, the second consumes the output cache. */
    private void assertCompiledAgainst(int version, Path consumer, Path home) throws Exception {
        for (int i = 0; i < 2; i++) {
            BuildResult r = gradle(consumer, home, "run").build();
            assertTrue(r.getOutput().contains("compiled against helper " + version), consumer.getFileName() + " build " + (i + 1)
                    + ":\n" + r.getOutput());
            assertTrue(r.getOutput().contains("runs with helper " + version), r.getOutput());
            if (i == 1) {
                assertNull(r.task(":ingot:rates:compileJava"), "the second build consumes the compiled output");
            }
        }
    }

    private Path consumer(String name, boolean raised) throws IOException {
        Path dir = tmp.resolve(name);
        write(dir, "ingot.toml", "[package]\nname = \"" + name + "\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"" + RATES + "\" = { version = \"1.0.0\", git = \"" + rates.url() + "\" }\n");
        write(dir, "settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                dependencyResolutionManagement {
                    repositories {
                        maven { url = uri("%s") }
                    }
                }
                rootProject.name = "%s"
                """.formatted(repository.toUri(), name));
        // The platform reaches every project, the synthesized ones included, as a convention
        // applied from the root build script would.
        String platform = raised ? """
                allprojects {
                    pluginManager.withPlugin("java") {
                        dependencies {
                            "implementation"(platform("com.acme:helper-bom:2.0.0"))
                        }
                    }
                }
                """ : "";
        write(dir, "build.gradle.kts", """
                plugins {
                    application
                }

                %s
                dependencies {
                    implementation(ingot("example.com/acme/rates"))
                }

                application {
                    mainClass = "com.acme.app.Main"
                }
                """.formatted(platform));
        write(dir, "src/main/java/com/acme/app/Main.java", """
                package com.acme.app;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        System.out.println("compiled against helper " + com.acme.rates.Rate.compiledAgainst());
                        Class<?> helper = Class.forName("com.acme.helper.Helper");
                        System.out.println("runs with helper " + helper.getField("VERSION").get(null));
                    }
                }
                """);
        return dir;
    }

    private GradleRunner gradle(Path dir, Path home, String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        // These tests rewrite build scripts between builds within milliseconds; without file system
        // watching the daemon checks them again instead of trusting events that may not have arrived.
        all.add("--no-watch-fs");
        all.add("--stacktrace");
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(dir.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    /** The output entries of {@code home} that hold rates. */
    private static long outputs(Path home) throws IOException {
        return jars(home).size();
    }

    /** The rates jars of the output cache, with their file keys, so a rewrite shows. */
    private static List<String> jars(Path home) throws IOException {
        Path build = home.resolve("build");
        try (Stream<Path> s = Files.walk(build)) {
            return s.filter(p -> p.getFileName().toString().equals("rates-1.0.0.jar")).filter(p -> !p.startsWith(build.resolve("tmp")))
                    .map(p -> {
                        try {
                            Object key = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
                            return build.relativize(p) + " " + key;
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }).sorted().toList();
        }
    }

    /** {@code com.acme:helper:<version>} in the file repository, whose {@code Helper.VERSION} is {@code value}. */
    private void helper(String version, int value) throws Exception {
        Path dir = repository.resolve("com/acme/helper/" + version);
        Files.createDirectories(dir);
        Path src = tmp.resolve("helper-src-" + version + "/com/acme/helper/Helper.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.acme.helper; public final class Helper { public static final int VERSION = " + value
                + "; }\n");
        Path classes = tmp.resolve("helper-classes-" + version);
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString()));
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dir.resolve("helper-" + version + ".jar")))) {
            jar.putNextEntry(new JarEntry("com/acme/helper/Helper.class"));
            jar.write(Files.readAllBytes(classes.resolve("com/acme/helper/Helper.class")));
            jar.closeEntry();
        }
        Files.writeString(dir.resolve("helper-" + version + ".pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>helper</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(version), StandardCharsets.UTF_8);
        assertNotNull(dir);
    }

    /** {@code com.acme:helper-bom:<version>}: a Maven BOM that manages helper at {@code version}. */
    private void bom(String version) throws IOException {
        Path dir = repository.resolve("com/acme/helper-bom/" + version);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("helper-bom-" + version + ".pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>helper-bom</artifactId>
                  <version>%1$s</version>
                  <packaging>pom</packaging>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>com.acme</groupId>
                        <artifactId>helper</artifactId>
                        <version>%1$s</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                </project>
                """.formatted(version), StandardCharsets.UTF_8);
    }

    private static void write(Path dir, String path, String content) throws IOException {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }
}
