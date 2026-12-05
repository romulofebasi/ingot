package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.ManifestSchema;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ingot init} (ING-67, ADR-0029) on a corpus of real-world layouts: Gradle Kotlin and Groovy
 * DSL settings with and without {@code pluginManagement} and {@code plugins}, a computed plugins
 * block that must not be edited, POMs with and without {@code .mvn}, and multi-project builds.
 * Every case runs the command as a user would: a dry run first, then {@code --yes}, then again to
 * show that nothing changes.
 */
@org.junit.jupiter.api.condition.DisabledOnOs(value = org.junit.jupiter.api.condition.OS.WINDOWS,
        disabledReason = "symbolic links, POSIX permissions and a fake git script")
class InitTest {
    @TempDir
    Path tmp;

    private record Run(int code, String out, String err) {}

    private final String version = Main.version();

    private Run run(Path dir, String... args) {
        return run(dir, new br.com.febasi.ingot.source.git.GitRunner(), args);
    }

    private Run run(Path dir, br.com.febasi.ingot.source.git.GitRunner git, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        String[] argv = new String[args.length + 1];
        argv[0] = "init";
        System.arraycopy(args, 0, argv, 1, args.length);
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir, git).run(argv);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private Path project(String name, Map<String, String> files) throws IOException {
        Path dir = tmp.resolve(name);
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path file = dir.resolve(f.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, f.getValue());
        }
        Files.createDirectories(dir);
        return dir;
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file);
    }

    /** Applies, checks that the manifests validate, and runs again to show nothing changes. */
    private Run applyTwice(Path dir, String... options) throws IOException {
        String[] yes = new String[options.length + 1];
        System.arraycopy(options, 0, yes, 0, options.length);
        yes[options.length] = "--yes";
        Run applied = run(dir, yes);
        assertEquals(0, applied.code(), applied.err() + applied.out());
        assertEquals(List.of(), ManifestSchema.validate(read(dir.resolve("ingot.toml"))));
        Map<Path, String> after = snapshot(dir);
        Run again = run(dir, yes);
        assertEquals(0, again.code(), again.err() + again.out());
        assertTrue(again.out().startsWith("nothing to change: "), again.out());
        assertEquals(after, snapshot(dir), "the second run changes nothing");
        return applied;
    }

    private static Map<Path, String> snapshot(Path dir) throws IOException {
        try (var files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).filter(p -> !p.toString().contains("/.git/"))
                    .collect(java.util.stream.Collectors.toMap(p -> p, p -> {
                        try {
                            return Files.readString(p);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }));
        }
    }

    // Gradle, Kotlin DSL

    private static final String KOTLIN_SETTINGS = """
            pluginManagement {
                includeBuild("build-logic")
                repositories {
                    gradlePluginPortal()
                    google()
                }
            }

            plugins {
                id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
            }

            dependencyResolutionManagement {
                repositories {
                    mavenCentral()
                }
            }

            rootProject.name = "billing-service"
            """;

    private static final String KOTLIN_BUILD = """
            plugins {
                java
                application
            }

            java {
                toolchain {
                    languageVersion = JavaLanguageVersion.of(21)
                }
            }

            dependencies {
                implementation("com.github.acme:money-java:v1.4.2") // from JitPack
            }
            """;

    @Test
    void kotlinDslWithPluginManagementGetsThePluginAndMavenCentral() throws Exception {
        Path dir = project("billing", Map.of("settings.gradle.kts", KOTLIN_SETTINGS, "build.gradle.kts", KOTLIN_BUILD));
        Run dry = run(dir);
        assertEquals(0, dry.code(), dry.err());
        assertTrue(dry.out().startsWith("detected: Gradle (Kotlin DSL), settings.gradle.kts\n"), dry.out());
        assertTrue(dry.out().contains("  name    billing-service (rootProject.name in settings.gradle.kts)\n"), dry.out());
        assertTrue(dry.out().contains("  java    21 (the toolchain in build.gradle.kts)\n"), dry.out());
        assertTrue(dry.out().contains("--- a/settings.gradle.kts\n+++ b/settings.gradle.kts\n"), dry.out());
        assertTrue(dry.out().contains("\n+    id(\"br.com.febasi.ingot\") version \"" + version + "\"\n"), dry.out());
        assertTrue(dry.out().contains("\n+        mavenCentral()\n"), dry.out());
        assertTrue(dry.out().contains("--- /dev/null\n+++ b/ingot.toml\n@@ -0,0 +1,"), dry.out());
        assertTrue(dry.out().contains("hint: build.gradle.kts:13 takes com.github.acme:money-java:v1.4.2 from JitPack. With Ingot:\n"
                + "        ingot.toml   \"github.com/acme/money-java\" = \"1.4.2\"\n"), dry.out());
        assertTrue(dry.out().contains("dry run: 2 files would change; run `ingot init --yes`"), dry.out());
        assertTrue(dry.out().contains("\ningot doctor:\n"), "init ends with the offline doctor: " + dry.out());
        assertFalse(Files.exists(dir.resolve("ingot.toml")), "a dry run writes nothing");
        assertEquals(KOTLIN_SETTINGS, read(dir.resolve("settings.gradle.kts")));

        Run applied = applyTwice(dir);
        assertTrue(applied.out().contains("\nwrote ingot.toml\nupdated settings.gradle.kts\n"), applied.out());
        assertEquals("""
                pluginManagement {
                    includeBuild("build-logic")
                    repositories {
                        gradlePluginPortal()
                        google()
                        mavenCentral()
                    }
                }

                plugins {
                    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
                    id("br.com.febasi.ingot") version "%s"
                }

                dependencyResolutionManagement {
                    repositories {
                        mavenCentral()
                    }
                }

                rootProject.name = "billing-service"
                """.formatted(version), read(dir.resolve("settings.gradle.kts")));
        String manifest = read(dir.resolve("ingot.toml"));
        assertTrue(manifest.contains("[package]\nname = \"billing-service\"\njava = \"21\"\n"), manifest);
        assertEquals(KOTLIN_BUILD, read(dir.resolve("build.gradle.kts")), "dependencies are never touched");
        assertFalse(Files.exists(dir.resolve(".gitignore")), "a Gradle build gets no .gitignore entries");
    }

    @Test
    void kotlinSettingsWithoutAPluginsBlockGetANewOneAfterPluginManagement() throws Exception {
        Path dir = project("solo", Map.of("settings.gradle.kts", """
                // The settings of solo.
                pluginManagement {
                    repositories {
                        mavenCentral()
                        gradlePluginPortal()
                    }
                }

                rootProject.name = "solo"
                """, "src/main/java/module-info.java", "/** Solo. */\nmodule com.acme.solo {\n}\n"));
        applyTwice(dir);
        assertEquals("""
                // The settings of solo.
                pluginManagement {
                    repositories {
                        mavenCentral()
                        gradlePluginPortal()
                    }
                }

                plugins {
                    id("br.com.febasi.ingot") version "%s"
                }

                rootProject.name = "solo"
                """.formatted(version), read(dir.resolve("settings.gradle.kts")));
        assertTrue(read(dir.resolve("ingot.toml")).contains("name = \"solo\"\nmodule = \"com.acme.solo\"\njava = \"21\"\n"));
    }

    @Test
    void withoutPluginManagementTheBlockGoesFirstUnlessTheFlagSaysNo() throws Exception {
        String settings = "rootProject.name = \"plain\"\ninclude(\"app\")\n";
        Path dir = project("plain", Map.of("settings.gradle.kts", settings, "app/build.gradle.kts", "plugins { java }\n"));
        run(dir, "--yes", "--single");
        assertEquals("""
                pluginManagement {
                    repositories {
                        mavenCentral()
                        gradlePluginPortal()
                    }
                }

                plugins {
                    id("br.com.febasi.ingot") version "%s"
                }

                rootProject.name = "plain"
                include("app")
                """.formatted(version), read(dir.resolve("settings.gradle.kts")));
        assertFalse(Files.exists(dir.resolve("app/ingot.toml")), "--single proposes no workspace");

        Path other = project("plain-portal", Map.of("settings.gradle.kts", settings));
        run(other, "--yes", "--no-plugin-repository");
        assertEquals("plugins {\n    id(\"br.com.febasi.ingot\") version \"" + version + "\"\n}\n\n" + settings,
                read(other.resolve("settings.gradle.kts")));
    }

    @Test
    void aComputedPluginsBlockIsNotEditedAndTheSnippetIsPrinted() throws Exception {
        String settings = """
                plugins {
                    listOf("conventions", "checks").forEach { id("com.acme.$it") version "2.1.0" }
                }

                rootProject.name = providers.gradleProperty("projectName").get()
                """;
        Path dir = project("computed", Map.of("settings.gradle.kts", settings));
        Run r = run(dir, "--yes");
        assertEquals(1, r.code(), "a build file left for a manual edit fails the command: " + r.out());
        assertTrue(r.out().contains("\napplied 1 file; 1 build file needs the edit shown above by hand\n"), r.out());
        assertTrue(r.out().contains("not edited: settings.gradle.kts, because its plugins block has a line that is not a plain plugin"
                + " declaration"), r.out());
        assertTrue(r.out().contains("\n    plugins {\n        id(\"br.com.febasi.ingot\") version \"" + version + "\"\n    }\n"), r.out());
        assertTrue(r.out().contains("  name    computed (the directory name); computed by the build: rootProject.name ="
                + " providers.gradleProperty(\"projectName\").get() in settings.gradle.kts, so it is not read."), r.out());
        assertEquals(settings, read(dir.resolve("settings.gradle.kts")), "a file of an unknown shape is never edited");
        assertTrue(Files.exists(dir.resolve("ingot.toml")), "the rest is applied");
    }

    @Test
    void aOneLinePluginsBlockIsRefused() throws Exception {
        String settings = "plugins { id(\"com.acme.conventions\") version \"2.1.0\" }\n";
        Path dir = project("oneline", Map.of("settings.gradle.kts", settings));
        Run r = run(dir, "--yes");
        assertEquals(1, r.code());
        assertTrue(r.out().contains("because its plugins block is on one line"), r.out());
        assertEquals(settings, read(dir.resolve("settings.gradle.kts")));
    }

    // Gradle, Groovy DSL, multi-project

    @Test
    void groovyDslMultiProjectBecomesAWorkspace() throws Exception {
        Path dir = project("inventory", Map.of(
                "settings.gradle", """
                        plugins {
                            id 'org.gradle.toolchains.foojay-resolver-convention' version '0.9.0'
                        }

                        rootProject.name = 'inventory'
                        include 'api', ':core'
                        """,
                "build.gradle", "subprojects { apply plugin: 'java' }\n",
                "api/build.gradle", "dependencies { implementation project(':core') }\n",
                "core/build.gradle", "java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }\n"));
        GitFixture repo = GitFixture.create(dir);
        repo.git("remote", "add", "origin", "git@github.com:acme/inventory.git");
        Run dry = run(dir);
        assertTrue(dry.out().contains("detected: Gradle (Groovy DSL), settings.gradle\n"), dry.out());
        assertTrue(dry.out().contains("workspace: the build has 2 subprojects, api, core; each becomes a member"), dry.out());
        assertTrue(dry.out().contains("\n+[workspace]\n+repository = \"github.com/acme/inventory\"\n+members = [\"api\", \"core\"]\n"),
                dry.out());
        assertTrue(dry.out().contains("+++ b/core/ingot.toml\n"), dry.out());

        applyTwice(dir);
        assertEquals("""
                pluginManagement {
                    repositories {
                        mavenCentral()
                        gradlePluginPortal()
                    }
                }

                plugins {
                    id 'org.gradle.toolchains.foojay-resolver-convention' version '0.9.0'
                    id 'br.com.febasi.ingot' version '%s'
                }

                rootProject.name = 'inventory'
                include 'api', ':core'
                """.formatted(version), read(dir.resolve("settings.gradle")));
        assertTrue(read(dir.resolve("core/ingot.toml")).contains("name = \"core\"\njava = \"17\"\n"));
        assertTrue(read(dir.resolve("api/ingot.toml")).contains("name = \"api\"\njava = \"21\"\n"));
        assertEquals(List.of(), ManifestSchema.validate(read(dir.resolve("api/ingot.toml"))));
        PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        assertEquals(0, new Main(sink, sink, Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir).run(new String[] {"lock"}),
                "the proposed workspace locks");
    }

    @Test
    void aComputedIncludeProposesNoWorkspace() throws Exception {
        Path dir = project("dynamic", Map.of("settings.gradle.kts", """
                rootProject.name = "dynamic"
                file("modules").listFiles()!!.forEach { include(it.name) }
                """));
        Run r = run(dir);
        assertTrue(r.out().contains("note: multi-project build: the include in settings.gradle.kts has a computed argument (it.name)."
                + " No workspace is proposed"), r.out());
    }

    @Test
    void gradleSourceDependenciesGetAHint() throws Exception {
        Path dir = project("sourced", Map.of("settings.gradle.kts", """
                rootProject.name = "sourced"
                sourceControl {
                    gitRepository(uri("https://github.com/acme/money-java.git")) {
                        producesModule("com.acme:money")
                    }
                }
                """, "build.gradle.kts", "dependencies { implementation(\"com.acme:money:1.4.2\") }\n"));
        Run r = run(dir);
        assertTrue(r.out().contains("hint: settings.gradle.kts:3 builds com.acme:money from the git repository"
                + " https://github.com/acme/money-java.git (Gradle source dependencies). With Ingot:\n"
                + "        ingot.toml   \"github.com/acme/money-java\" = \"1.4.2\"\n"
                + "        build files  ingot(\"github.com/acme/money-java\") in place of \"com.acme:money:1.4.2\""), r.out());
    }

    // Maven

    private static final String POM = """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>com.acme</groupId>
              <artifactId>Ledger_Service</artifactId>
              <version>1.0.0-SNAPSHOT</version>
              <properties>
                <maven.compiler.release>21</maven.compiler.release>
              </properties>
              <dependencies>
                <!-- From JitPack -->
                <dependency>
                  <groupId>com.github.acme</groupId>
                  <artifactId>money-java</artifactId>
                  <version>1.4.2</version>
                </dependency>
              </dependencies>
            </project>
            """;

    @Test
    void aPomWithoutMvnGetsExtensionsXml() throws Exception {
        Path dir = project("ledger", Map.of("pom.xml", POM));
        Run dry = run(dir);
        assertTrue(dry.out().startsWith("detected: Maven, pom.xml\n"), dry.out());
        assertTrue(dry.out().contains("  name    ledger-service (<artifactId> in pom.xml (\"Ledger_Service\", made a valid package name))"),
                dry.out());
        assertTrue(dry.out().contains("  java    21 (<maven.compiler.release> in pom.xml)\n"), dry.out());
        assertTrue(dry.out().contains("hint: pom.xml:12 takes com.github.acme:money-java:1.4.2 from JitPack."), dry.out());
        applyTwice(dir);
        assertEquals("""
                <?xml version="1.0" encoding="UTF-8"?>
                <extensions>
                  <extension>
                    <groupId>br.com.febasi.ingot</groupId>
                    <artifactId>ingot-maven-extension</artifactId>
                    <version>%s</version>
                  </extension>
                </extensions>
                """.formatted(version), read(dir.resolve(".mvn/extensions.xml")));
        assertTrue(read(dir.resolve(".gitignore")).endsWith("\n/.ingot/\n"));
        assertEquals(POM, read(dir.resolve("pom.xml")), "the POM is never touched");
    }

    @Test
    void anExistingExtensionsXmlIsMergedWithItsIndentation() throws Exception {
        String extensions = """
                <?xml version="1.0" encoding="UTF-8"?>
                <extensions xmlns="http://maven.apache.org/EXTENSIONS/1.1.0">
                    <!-- <artifactId>ingot-maven-extension</artifactId> in a comment does not count -->
                    <extension>
                        <groupId>kr.motd.maven</groupId>
                        <artifactId>os-maven-plugin</artifactId>
                        <version>1.7.1</version>
                    </extension>
                </extensions>
                """;
        String pom = POM.replace("<maven.compiler.release>21</maven.compiler.release>", "<java.version>21</java.version>")
                .replace("  </dependencies>\n", "  </dependencies>\n  <build><plugins><plugin>\n    <artifactId>maven-compiler-plugin</artifactId>\n"
                        + "    <configuration><release>${java.version}</release></configuration>\n  </plugin></plugins></build>\n");
        Path dir = project("merged", Map.of("pom.xml", pom, ".mvn/extensions.xml", extensions, ".gitignore", "target/\n.ingot/\n"));
        Run dry = run(dir);
        assertTrue(dry.out().contains("  java    21 (the default); computed by the build: <release>${java.version} in pom.xml"), dry.out());
        applyTwice(dir);
        assertEquals(extensions.replace("</extensions>", """
                    <extension>
                        <groupId>br.com.febasi.ingot</groupId>
                        <artifactId>ingot-maven-extension</artifactId>
                        <version>%s</version>
                    </extension>
                </extensions>""".formatted(version)), read(dir.resolve(".mvn/extensions.xml")));
        assertEquals("target/\n.ingot/\n", read(dir.resolve(".gitignore")), ".ingot/ is already ignored");
    }

    @Test
    void aMultiModulePomBecomesAWorkspaceAndCredentialsInTheRemoteAreDropped() throws Exception {
        Path dir = project("mono", Map.of(
                "pom.xml", POM.replace("<properties>", "<packaging>pom</packaging>\n  <modules>\n    <module>lib</module>\n"
                        + "    <module>app</module>\n  </modules>\n  <properties>"),
                "lib/pom.xml", "<project><artifactId>money-lib</artifactId></project>\n",
                "app/pom.xml", "<project><artifactId>money-app</artifactId>"
                        + "<properties><maven.compiler.release>25</maven.compiler.release></properties></project>\n"));
        GitFixture repo = GitFixture.create(dir);
        repo.git("remote", "add", "origin", "https://bot:t0ken@github.com/acme/mono.git");
        Run applied = applyTwice(dir);
        assertFalse(applied.out().contains("t0ken"), applied.out());
        assertTrue(read(dir.resolve("ingot.toml")).contains("[workspace]\nrepository = \"github.com/acme/mono\"\nmembers = [\"lib\", \"app\"]\n"));
        assertTrue(read(dir.resolve("lib/ingot.toml")).contains("name = \"money-lib\"\njava = \"21\"\n"));
        assertTrue(read(dir.resolve("app/ingot.toml")).contains("name = \"money-app\"\njava = \"25\"\n"));
    }

    @Test
    void anUnknownExtensionsShapeIsNotEdited() throws Exception {
        Path dir = project("selfclosing", Map.of("pom.xml", POM, ".mvn/extensions.xml", "<extensions/>\n"));
        Run dry = run(dir);
        assertEquals(1, dry.code(), "a dry run with a refused file fails too");
        assertTrue(dry.out().contains("dry run: 2 files would change; 1 build file needs the edit shown above by hand;"), dry.out());
        Run r = run(dir, "--yes");
        assertEquals(1, r.code());
        assertTrue(r.out().contains("not edited: .mvn/extensions.xml, because it has no closing </extensions> tag"), r.out());
        assertTrue(r.out().contains("    <extension>\n      <groupId>br.com.febasi.ingot</groupId>\n"), r.out());
        assertEquals("<extensions/>\n", read(dir.resolve(".mvn/extensions.xml")));
    }

    // Git state, modes and existing manifests

    @Test
    void aTrackedFileWithUncommittedChangesIsNotEditedWithoutForce() throws Exception {
        Path dir = tmp.resolve("dirty");
        GitFixture repo = GitFixture.create(dir);
        repo.file("settings.gradle.kts", "rootProject.name = \"dirty\"\n").commit("settings");
        Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"dirty\"\ninclude(\"x\")\n");
        Files.createDirectories(dir.resolve("x"));
        Run refused = run(dir, "--yes", "--single");
        assertEquals(1, refused.code(), refused.out());
        assertTrue(refused.err().contains("not applied: settings.gradle.kts has uncommitted changes"), refused.err());
        assertFalse(Files.exists(dir.resolve("ingot.toml")), "nothing is written when a file is refused");
        assertFalse(read(dir.resolve("settings.gradle.kts")).contains("br.com.febasi.ingot"));

        Run forced = run(dir, "--yes", "--single", "--force");
        assertEquals(0, forced.code(), forced.err());
        assertTrue(read(dir.resolve("settings.gradle.kts")).contains("id(\"br.com.febasi.ingot\") version \"" + version + "\""));

        Path clean = tmp.resolve("clean");
        GitFixture.create(clean).file("settings.gradle.kts", "rootProject.name = \"clean\"\n").commit("settings");
        assertEquals(0, run(clean, "--yes").code(), "a committed file is edited");
    }

    @Test
    void anExistingManifestGetsOnlyTheBuildSetup() throws Exception {
        Path dir = project("existing", Map.of("ingot.toml", "[package]\nname = \"existing\"\n", "pom.xml", POM));
        Run r = run(dir);
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().contains("note: ingot.toml exists and is kept; only the build files are proposed"), r.out());
        assertTrue(r.out().contains("+++ b/.mvn/extensions.xml"), r.out());
        assertFalse(r.out().contains("+++ b/ingot.toml"), r.out());

        Path standalone = project("standalone", Map.of("ingot.toml", "[package]\nname = \"standalone\"\n",
                "src/main/java/App.java", "class App {}\n"));
        Run again = run(standalone);
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().startsWith("nothing to change: " + standalone + " has an ingot.toml\n"), again.out());
    }

    @Test
    void theModeCanBeChosen() throws Exception {
        Path dir = project("chosen", Map.of("src/main/java/App.java", "class App {}\n"));
        Run r = run(dir, "--mode", "gradle", "--yes");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().startsWith("mode (--mode): Gradle (Kotlin DSL), settings.gradle.kts\n"), r.out());
        assertTrue(read(dir.resolve("settings.gradle.kts")).endsWith("rootProject.name = \"chosen\"\n"));
        assertEquals(2, run(dir, "--mode", "ant").code(), "an unknown mode is a usage error");
    }

    @Test
    void aStandaloneProjectGetsTheManifestAndIgnoresTheIdeFiles() throws Exception {
        Path dir = project("tool", Map.of("src/main/java/App.java", "class App {}\n"));
        Run dry = run(dir);
        assertTrue(dry.out().startsWith("detected: standalone, src/main/java without build files\n"), dry.out());
        assertFalse(Files.exists(dir.resolve("ingot.toml")));
        Run applied = run(dir, "--yes");
        assertTrue(applied.out().contains("\nwrote ingot.toml\nwrote .gitignore\n"), applied.out());
        assertTrue(read(dir.resolve(".gitignore")).contains("/.classpath\n"));
    }
    // Review fixes: files that cannot be edited safely

    @Test
    void aSettingsFileThatIsNotUtf8IsRefusedAndLeftAsItIs() throws Exception {
        Path dir = tmp.resolve("latin1");
        Files.createDirectories(dir);
        byte[] latin1 = "// Configuração\nrootProject.name = \"cafe\"\n".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(dir.resolve("settings.gradle.kts"), latin1);
        Run r = run(dir, "--yes");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("settings.gradle.kts is not UTF-8 text, so ingot init neither reads nor edits it"), r.err());
        assertArrayEquals(latin1, Files.readAllBytes(dir.resolve("settings.gradle.kts")), "the file is byte-identical");
        assertFalse(Files.exists(dir.resolve("ingot.toml")));
    }

    @Test
    void aByteOrderMarkIsKeptAndDoesNotHideTheFirstBlock() throws Exception {
        String settings = "﻿pluginManagement {\n    repositories {\n        gradlePluginPortal()\n    }\n}\n\nrootProject.name = \"bom\"\n";
        Path dir = project("bom", Map.of("settings.gradle.kts", settings));
        applyTwice(dir);
        assertEquals("﻿pluginManagement {\n    repositories {\n        gradlePluginPortal()\n        mavenCentral()\n    }\n}\n\n"
                + "plugins {\n    id(\"br.com.febasi.ingot\") version \"" + version + "\"\n}\n\nrootProject.name = \"bom\"\n",
                read(dir.resolve("settings.gradle.kts")));
    }

    @Test
    void aSymbolicLinkOnTheWayToAFileIsNeverWrittenThrough() throws Exception {
        Path elsewhere = Files.createDirectories(tmp.resolve("elsewhere"));
        Path dir = project("linked", Map.of("pom.xml", POM));
        Files.createSymbolicLink(dir.resolve(".mvn"), elsewhere);
        Run r = run(dir, "--yes");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains(dir.resolve(".mvn") + " is a symbolic link; Ingot does not write through links, so nothing"
                + " was written"), r.err());
        try (var files = Files.list(elsewhere)) {
            assertEquals(0, files.count(), "nothing was written through the link");
        }
        assertFalse(Files.exists(dir.resolve("ingot.toml")));
    }

    @Test
    void aSymbolicLinkMemberProposesNoWorkspace() throws Exception {
        Path outside = project("outside-lib", Map.of("pom.xml", "<project><artifactId>lib</artifactId></project>\n"));
        Path dir = project("linked-mono", Map.of("pom.xml", POM.replace("<properties>", "<packaging>pom</packaging>\n  <modules>\n"
                + "    <module>lib</module>\n  </modules>\n  <properties>")));
        Files.createSymbolicLink(dir.resolve("lib"), outside);
        GitFixture.create(dir).git("remote", "add", "origin", "https://github.com/acme/mono.git");
        Run r = run(dir, "--yes");
        assertTrue(r.out().contains("not proposed: the workspace, because the member directory lib is, or is under, a symbolic link"),
                r.out());
        assertFalse(Files.exists(outside.resolve("ingot.toml")), "nothing is written into the linked directory");
        assertFalse(read(dir.resolve("ingot.toml")).contains("[workspace]"));
    }

    @Test
    void aGitThatCannotTellIfAFileIsDirtyRefusesTheEdit() throws Exception {
        Path git = tmp.resolve("broken-git/git");
        Files.createDirectories(git.getParent());
        Files.writeString(git, """
                #!/bin/sh
                case "$1" in
                  --version) echo 'git version 2.47.0' ;;
                  status) echo 'fatal: unable to read index file' >&2; exit 128 ;;
                  *) exit 1 ;;
                esac
                """);
        Files.setPosixFilePermissions(git, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        String settings = "rootProject.name = \"guarded\"\n";
        Path dir = project("guarded", Map.of("settings.gradle.kts", settings));
        Run r = run(dir, new br.com.febasi.ingot.source.git.GitRunner(git.toString()), "--yes");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains("cannot tell whether settings.gradle.kts has uncommitted changes, so nothing was written: git"
                + " status failed: fatal: unable to read index file. Pass --force"), r.err());
        assertEquals(settings, read(dir.resolve("settings.gradle.kts")));
        assertFalse(Files.exists(dir.resolve("ingot.toml")));
        assertEquals(0, run(dir, new br.com.febasi.ingot.source.git.GitRunner(git.toString()), "--yes", "--force").code());
    }

    @Test
    void aFailedWriteSaysWhichFilesWereWritten() throws Exception {
        Path dir = project("blocked", Map.of("pom.xml", POM, ".mvn", "not a directory\n"));
        Run r = run(dir, "--yes");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.err().contains(". Already written: ingot.toml; not written: .mvn/extensions.xml, .gitignore\n"), r.err());
        assertTrue(Files.exists(dir.resolve("ingot.toml")));
        assertFalse(Files.exists(dir.resolve(".gitignore")));
    }

    @Test
    void newFilesGetTheDefaultPermissionsNotPrivateOnes() throws Exception {
        Path dir = project("modes", Map.of("src/main/java/App.java", "class App {}\n"));
        Path reference = Files.createFile(dir.resolve("reference"));
        run(dir, "--yes");
        assertEquals(Files.getPosixFilePermissions(reference), Files.getPosixFilePermissions(dir.resolve("ingot.toml")));
    }

    @Test
    void aStringTemplateWithBracesAndQuotesIsRead() throws Exception {
        String settings = """
                plugins {
                    id("com.acme.conventions") version "2.1.0"
                }

                println("built by ${"}{"} ${listOf("a").joinToString { "${it}" }}")
                rootProject.name = "templated"
                """;
        Path dir = project("templated", Map.of("settings.gradle.kts", settings));
        Run r = run(dir, "--yes");
        assertEquals(0, r.code(), r.out());
        assertTrue(read(dir.resolve("settings.gradle.kts")).contains(
                "    id(\"com.acme.conventions\") version \"2.1.0\"\n    id(\"br.com.febasi.ingot\") version \"" + version + "\"\n}"));
    }

    @Test
    void noLineIsInsertedInsideAComment() throws Exception {
        String settings = """
                plugins {
                    id("com.acme.conventions") version "2.1.0" /* the house
                    conventions */ }
                rootProject.name = "commented"
                """;
        Path dir = project("commented", Map.of("settings.gradle.kts", settings));
        Run r = run(dir, "--yes", "--no-plugin-repository");
        assertEquals(1, r.code(), r.out());
        assertTrue(r.out().contains("not edited: settings.gradle.kts, because an edit would fall inside a comment"), r.out());
        assertEquals(settings, read(dir.resolve("settings.gradle.kts")));
    }

    @Test
    void aVersionInPluginManagementDoesNotApplyThePlugin() throws Exception {
        String settings = """
                pluginManagement {
                    repositories {
                        mavenCentral()
                    }
                    plugins {
                        id("br.com.febasi.ingot") version "0.9.0"
                    }
                }

                rootProject.name = "defaults"
                """;
        Path dir = project("defaults", Map.of("settings.gradle.kts", settings));
        applyTwice(dir);
        assertTrue(read(dir.resolve("settings.gradle.kts")).contains("}\n\nplugins {\n    id(\"br.com.febasi.ingot\") version \""
                + version + "\"\n}\n\nrootProject.name"), read(dir.resolve("settings.gradle.kts")));
    }
}
