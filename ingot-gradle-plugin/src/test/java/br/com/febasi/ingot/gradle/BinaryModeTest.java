package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-32: binary mode, the default. Packages are compiled once per machine into
 * {@code INGOT_HOME/build} and consumed as jars with sources jars from a local repository.
 * Real git repositories from {@link GitFixture}; every build runs with the configuration cache.
 */
class BinaryModeTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path home;
    private Path app;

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
        app = consumer("app", "");
    }

    /** A consumer of money that runs Main and lists its runtime class path. */
    private Path consumer(String name, String settingsBlock) throws Exception {
        Path dir = tmp.resolve(name);
        write(dir, "ingot.toml", "[package]\nname = \"" + name + "\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        settings(dir, settingsBlock);
        write(dir, "build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/money"))
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }

                tasks.register("classpath") {
                    val cp: FileCollection = configurations.runtimeClasspath.get()
                    doLast { cp.files.sortedBy { it.name }.forEach { println("cp " + it.name + " " + it) } }
                }
                """);
        write(dir, "src/main/java/com/acme/billing/Main.java", """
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
        return dir;
    }

    private void settings(Path dir, String block) throws Exception {
        write(dir, "settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                %s
                rootProject.name = "billing"
                """.formatted(block));
    }

    private static void write(Path dir, String path, String content) throws IOException {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private GradleRunner gradle(Path dir, String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(dir.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    /** {@code name path} of every runtime class path entry. */
    private static List<String> classpath(BuildResult r) {
        return r.getOutput().lines().filter(l -> l.startsWith("cp ")).map(l -> l.substring(3)).toList();
    }

    private static List<String> names(BuildResult r) {
        return classpath(r).stream().map(l -> l.substring(0, l.indexOf(' '))).toList();
    }

    /** The compiled jars of the machine cache, with the time each was written. */
    private List<String> compiledJars() throws IOException {
        Path build = home.resolve("build");
        if (!Files.isDirectory(build)) {
            return List.of();
        }
        try (Stream<Path> s = Files.walk(build)) {
            return s.filter(p -> p.toString().endsWith(".jar") && !p.toString().endsWith("-sources.jar"))
                    .filter(p -> !p.startsWith(build.resolve("tmp")))
                    .map(p -> {
                        try {
                            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
                            return p.getFileName() + " " + a.fileKey() + " " + a.lastModifiedTime().toMillis();
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }).sorted().toList();
        }
    }

    @Test
    void binaryModeIsTheDefaultAndConsumesJarsCompiledIntoTheMachineCache() throws Exception {
        BuildResult r = gradle(app, "run", "classpath").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertTrue(r.getOutput().contains("decimal: 0.07"), r.getOutput());
        assertTrue(r.getOutput().contains("resource: BRL"), r.getOutput());
        assertNull(r.task(":ingot:money:compileJava"), "no package is a project of the build");
        assertNull(r.task(":ingot:decimal:compileJava"));
        assertEquals(List.of("decimal-0.9.0.jar", "money-1.4.0.jar"), names(r));
        for (String entry : classpath(r)) {
            assertTrue(Path.of(entry.substring(entry.indexOf(' ') + 1)).startsWith(home.resolve("build")), entry);
        }
        assertFalse(r.getOutput().contains("a package build script ran"), r.getOutput());
        assertFalse(Files.exists(app.resolve("build/ingot/money")), "nothing is built in the project");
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
        write(app, "ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        BuildResult r = gradle(app, "run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertEquals(69, classFileVersion("decimal-0.9.1.jar", "com/acme/decimal/Decimal.class"), "Java 25, the default");
        assertEquals(61, classFileVersion("money-1.4.0.jar", "com/acme/money/Money.class"), "Java 17, as money declares");
    }

    /** The class file major version of {@code entry} in the compiled jar {@code jar} of the machine cache. */
    private int classFileVersion(String jar, String entry) throws IOException {
        try (Stream<Path> s = Files.walk(home.resolve("build"))) {
            Path found = s.filter(p -> p.getFileName().toString().equals(jar)).findFirst().orElseThrow();
            try (JarFile j = new JarFile(found.toFile())) {
                return j.getInputStream(j.getEntry(entry)).readNBytes(8)[7];
            }
        }
    }

    @Test
    void aSecondProjectReusingADependencyDoesNotCompileItAgain() throws Exception {
        gradle(app, "run").build();
        List<String> compiled = compiledJars();
        assertEquals(2, compiled.size(), compiled.toString());

        Path second = consumer("second", "");
        BuildResult r = gradle(second, "run", "classpath").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertEquals(compiled, compiledJars(), "the same files, not written again");
        assertEquals(List.of("decimal-0.9.0.jar", "money-1.4.0.jar"), names(r));
        assertNull(r.task(":ingot:money:compileJava"));
    }

    @Test
    void oneDependencyCanBeBuiltFromSourceWhileTheOthersStayBinary() throws Exception {
        settings(app, "ingot {\n    source(\"" + DECIMAL + "\")\n}\n");

        BuildResult r = gradle(app, "run", "classpath").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:decimal:compileJava").getOutcome());
        assertNull(r.task(":ingot:money:compileJava"));
        // money's metadata asks for decimal; the substitution hands it the source project.
        assertEquals(List.of("decimal-0.9.0.jar", "money-1.4.0.jar"), names(r));
        Path built = app.toRealPath().resolve("build/ingot/decimal");
        assertTrue(classpath(r).stream().anyMatch(l -> l.startsWith("decimal-0.9.0.jar " + built)),
                classpath(r).toString());
    }

    @Test
    void sourceModeCanBeChosenForTheWholeBuild() throws Exception {
        settings(app, "ingot {\n    mode = \"source\"\n}\n");

        BuildResult r = gradle(app, "run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:money:compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:decimal:compileJava").getOutcome());
        assertFalse(Files.exists(home.resolve("build")), "source mode compiles nothing into the machine cache");
    }

    @Test
    void anUnknownModeOrPackageFailsTheBuild() throws Exception {
        settings(app, "ingot {\n    mode = \"jar\"\n}\n");
        assertTrue(gradle(app, "help").buildAndFail().getOutput().contains("ingot: mode must be binary or source, not \"jar\""));

        settings(app, "ingot {\n    source(\"example.com/acme/nope\")\n}\n");
        String out = gradle(app, "help").buildAndFail().getOutput();
        assertTrue(out.contains("ingot: source(\"example.com/acme/nope\") names a package that is not in the build list ("
                + DECIMAL + ", " + MONEY + ")"), out);
    }

    @Test
    void theSourcesJarIsAttachedForIdes() throws Exception {
        // IntelliJ IDEA asks Gradle for sources with an artifact resolution query, as this task does.
        Files.writeString(app.resolve("build.gradle.kts"), Files.readString(app.resolve("build.gradle.kts")) + """

                val sourceJars = run {
                    val ids = configurations.runtimeClasspath.get().incoming.resolutionResult.allComponents
                        .map { it.id }.filterIsInstance<ModuleComponentIdentifier>()
                    dependencies.createArtifactResolutionQuery().forComponents(ids)
                        .withArtifacts(JvmLibrary::class.java, SourcesArtifact::class.java).execute()
                        .resolvedComponents.flatMap { it.getArtifacts(SourcesArtifact::class.java) }
                        .filterIsInstance<ResolvedArtifactResult>().map { it.file.name }.sorted()
                }
                tasks.register("sources") {
                    val jars: List<String> = sourceJars
                    doLast { jars.forEach { println("sources " + it) } }
                }
                """);

        BuildResult r = gradle(app, "sources").build();

        assertTrue(r.getOutput().contains("sources decimal-0.9.0-sources.jar"), r.getOutput());
        assertTrue(r.getOutput().contains("sources money-1.4.0-sources.jar"), r.getOutput());
    }

    @Test
    void theConfigurationCacheIsReusedAndAPrunedOutputIsCompiledAgain() throws Exception {
        gradle(app, "run").build();

        BuildResult reused = gradle(app, "run").build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache."), reused.getOutput());
        assertTrue(reused.getOutput().contains("total: 12.50 BRL"), reused.getOutput());

        delete(home.resolve("build"));
        BuildResult again = gradle(app, "run").build();
        assertTrue(again.getOutput().contains("Reusing configuration cache."), again.getOutput());
        assertTrue(again.getOutput().contains("total: 12.50 BRL"), again.getOutput());
        assertEquals(2, compiledJars().size());
    }

    @Test
    void aChangedOutputIsCompiledAgainWithVerify() throws Exception {
        gradle(app, "run").build();
        Path jar;
        try (Stream<Path> s = Files.walk(home.resolve("build"))) {
            jar = s.filter(p -> p.getFileName().toString().equals("money-1.4.0.jar")).findFirst().orElseThrow();
        }
        assertTrue(jar.toFile().setWritable(true));
        Files.write(jar, new byte[] {1, 2, 3});

        BuildResult r = gradle(app, "run", "-Pingot.verify=true").build();

        assertTrue(r.getOutput().contains("ingot: warning: the compiled output of " + MONEY + " 1.4.0"), r.getOutput());
        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
    }

    @Test
    void aCompileErrorInADependencyFailsTheBuildAndNamesTheFile() throws Exception {
        decimal.file("src/main/java/com/acme/decimal/Broken.java", "package com.acme.decimal;\n\nclass Broken { int x = ; }\n");
        decimal.commit("broken");
        decimal.tag("v0.9.1");
        write(app, "ingot.toml", Files.readString(app.resolve("ingot.toml"))
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        String out = gradle(app, "run").buildAndFail().getOutput();

        assertTrue(out.contains("ingot: cannot compile " + DECIMAL + " 0.9.1 (javac --release 17 of "), out);
        assertTrue(out.contains("src/main/java/com/acme/decimal/Broken.java:3: error: "), out);
        assertTrue(out.contains("ingot { source(\"" + DECIMAL + "\") }"), out);
    }

    @Test
    void aPackageWithOnlyKotlinSourcesFailsTheBuildAndSaysWhy() throws Exception {
        // ING-111: it used to compile into an empty jar, and the consumer failed with "package ... does not exist".
        GitFixture table = GitFixture.create(tmp.resolve("table"));
        table.manifest(GitFixture.packageManifest("table"));
        table.file("src/main/kotlin/com/acme/table/Table.kt", "package com.acme.table\n\nclass Table\n");
        table.commit("table");
        table.tag("v1.0.0");
        write(app, "ingot.toml", Files.readString(app.resolve("ingot.toml"))
                + "\"example.com/acme/table\" = { version = \"1.0.0\", git = \"" + table.url() + "\" }\n");

        String out = gradle(app, "run").buildAndFail().getOutput();

        assertTrue(out.contains("ingot: example.com/acme/table 1.0.0 has no Java sources in src/main/java"), out);
        assertTrue(out.contains("1 .kt file in src/main/kotlin"), out);
        assertTrue(out.contains("docs/eligibility.md"), out);
    }

    @Test
    void aConsumerWithItsOwnRepositoriesStillFindsTheCompiledPackages() throws Exception {
        Path empty = tmp.resolve("empty-repo");
        Files.createDirectories(empty);
        Files.writeString(app.resolve("build.gradle.kts"), Files.readString(app.resolve("build.gradle.kts"))
                + "\nrepositories {\n    maven { url = uri(\"" + empty.toUri() + "\") }\n}\n");

        BuildResult r = gradle(app, "run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
    }

    /** A file repository with {@code com.acme:<artifact>:1.0.0}: a jar with one class and its pom. */
    private Path helperRepository() throws Exception {
        Path repo = tmp.resolve("maven-repo");
        Path dir = repo.resolve("com/acme/helper/1.0.0");
        Files.createDirectories(dir);
        Path src = tmp.resolve("helper-src/com/acme/helper/Helper.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.acme.helper; public final class Helper { public static String hi() { return \"hi from helper\"; } }\n");
        Path classes = tmp.resolve("helper-classes");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString()));
        try (java.util.jar.JarOutputStream jar = new java.util.jar.JarOutputStream(Files.newOutputStream(dir.resolve("helper-1.0.0.jar")))) {
            jar.putNextEntry(new java.util.jar.JarEntry("com/acme/helper/Helper.class"));
            jar.write(Files.readAllBytes(classes.resolve("com/acme/helper/Helper.class")));
            jar.closeEntry();
        }
        Files.writeString(dir.resolve("helper-1.0.0.pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>helper</artifactId>
                  <version>1.0.0</version>
                </project>
                """, StandardCharsets.UTF_8);
        return repo;
    }

    @Test
    void aPackageWithAMavenDependencyIsCompiledByTheFirstBuildAndConsumedAsABinaryAfterwards() throws Exception {
        String repo = "dependencyResolutionManagement {\n    repositories {\n        maven { url = uri(\"" + helperRepository().toUri()
                + "\") }\n    }\n}\n";
        decimal.manifest(GitFixture.compiledManifest("decimal", "\"maven:com.acme:helper\" = \"1.0.0\""));
        decimal.file("src/main/java/com/acme/decimal/Greeting.java",
                "package com.acme.decimal; public final class Greeting { public static String text() { return com.acme.helper.Helper.hi(); } }\n");
        decimal.commit("helper");
        decimal.tag("v0.9.2");
        write(app, "ingot.toml", Files.readString(app.resolve("ingot.toml"))
                + "\"" + DECIMAL + "\" = { version = \"0.9.2\", git = \"" + decimal.url() + "\" }\n");
        settings(app, repo);
        write(app, "src/main/java/com/acme/billing/Hello.java",
                "package com.acme.billing; public class Hello { public static void main(String[] a) { System.out.println(com.acme.decimal.Greeting.text()); } }\n");

        // Ingot does not resolve Maven artifacts: the first build compiles decimal and money with
        // the class path Gradle resolves, and stores Ingot's compile of them.
        BuildResult first = gradle(app, "run", "classpath").build();
        assertTrue(first.getOutput().contains("total: 12.50 BRL"), first.getOutput());
        assertEquals(TaskOutcome.SUCCESS, first.task(":ingot:decimal:ingotCompile").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, first.task(":ingot:money:ingotCompile").getOutcome());
        assertEquals(2, compiledJars().size());

        BuildResult second = gradle(app, "run", "classpath").build();
        assertNull(second.task(":ingot:decimal:compileJava"), second.getOutput());
        assertNull(second.task(":ingot:money:compileJava"));
        assertEquals(List.of("decimal-0.9.2.jar", "helper-1.0.0.jar", "money-1.4.0.jar"), names(second),
                "helper comes from its Maven repository through the compiled package's metadata");
        assertTrue(second.getOutput().contains("total: 12.50 BRL"), second.getOutput());

        Path other = consumer("other", repo);
        write(other, "ingot.toml", Files.readString(app.resolve("ingot.toml")).replace("name = \"app\"", "name = \"other\""));
        List<String> stored = compiledJars();
        // ING-74: only a build of this project knows the class path Gradle resolves for decimal here,
        // so the first build compiles it as a project; its ingotCompile finds the output the first
        // project stored under the same effective class path and stores nothing new.
        BuildResult resolve = gradle(other, "run").build();
        assertEquals(TaskOutcome.SUCCESS, resolve.task(":ingot:decimal:ingotCompile").getOutcome());
        assertTrue(resolve.getOutput().contains("total: 12.50 BRL"), resolve.getOutput());
        assertEquals(stored, compiledJars(), "the same class path shares one output, written once");
        BuildResult reuse = gradle(other, "run", "classpath").build();
        assertNull(reuse.task(":ingot:decimal:compileJava"), "the next build consumes the shared output");
        assertNull(reuse.task(":ingot:money:compileJava"));
        assertEquals(List.of("decimal-0.9.2.jar", "helper-1.0.0.jar", "money-1.4.0.jar"), names(reuse));
        assertTrue(classpath(reuse).stream().filter(l -> !l.startsWith("helper")).allMatch(l -> l.contains("ingot-home")),
                classpath(reuse).toString());
    }

    @Test
    void aForkThatProvidesAnArtifactReplacesItInBinaryMode() throws Exception {
        String fork = "example.com/acme/money-fork";
        String ledger = "example.com/acme/ledger";
        GitFixture forkRepo = GitFixture.create(tmp.resolve("fork"));
        forkRepo.manifest("[package]\nname = \"money-fork\"\njava = \"17\"\nprovides = [\"maven:com.acme:money\"]\n");
        forkRepo.file("src/main/java/com/acme/upstream/Upstream.java",
                "package com.acme.upstream; public final class Upstream { public static String who() { return \"the fork\"; } }\n");
        forkRepo.commit("fork");
        forkRepo.tag("v1.0.0");
        GitFixture ledgerRepo = GitFixture.create(tmp.resolve("ledger"));
        ledgerRepo.manifest(GitFixture.compiledManifest("ledger", "\"maven:com.acme:money\" = \"1.0.0\""));
        ledgerRepo.file("src/main/java/com/acme/ledger/Ledger.java",
                "package com.acme.ledger; public final class Ledger { public static String source() { return \"ledger uses \" + com.acme.upstream.Upstream.who(); } }\n");
        ledgerRepo.commit("ledger");
        ledgerRepo.tag("v0.4.0");
        write(app, "ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"" + ledger + "\" = { version = \"0.4.0\", git = \"" + ledgerRepo.url() + "\" }\n"
                + "\"" + fork + "\" = { version = \"1.0.0\", git = \"" + forkRepo.url() + "\" }\n");
        Files.writeString(app.resolve("build.gradle.kts"), Files.readString(app.resolve("build.gradle.kts"))
                .replace("implementation(ingot(\"example.com/acme/money\"))",
                        "implementation(\"com.acme:money:1.0.0\")\n    implementation(\"example.com.acme:ledger:0.4.0\")"));
        write(app, "src/main/java/com/acme/billing/Main.java",
                "package com.acme.billing; public class Main { public static void main(String[] a) { System.out.println(com.acme.ledger.Ledger.source()); } }\n");

        BuildResult r = gradle(app, "classpath", "run").build();

        assertEquals(List.of("ledger-0.4.0.jar", "money-fork-1.0.0.jar"), names(r));
        assertTrue(r.getOutput().contains("ledger uses the fork"), r.getOutput());
        assertNull(r.task(":ingot:ledger:compileJava"), "ledger compiles against the fork without Maven");
    }

    private static void delete(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }
}
