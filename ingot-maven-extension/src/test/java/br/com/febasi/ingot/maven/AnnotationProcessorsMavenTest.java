package br.com.febasi.ingot.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.ProcessorFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-43 (ADR-0020) in Maven: lib declares the test processor {@link ProcessorFixture}, served by
 * an in-process Maven repository, and calls the class it generates; the consumer module calls
 * that generated class too. Without consent the build fails; with it the synthesized module runs
 * the processor, whose jar is pinned in ingot.lock and refused when its bytes differ.
 */
class AnnotationProcessorsMavenTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String GEN = ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT;

    @TempDir
    Path tmp;

    private MavenRepositoryFixture repository;
    private GitFixture lib;
    private Path app;
    private Path home;

    private record Run(int exit, String output) {}

    @BeforeEach
    void graph() throws Exception {
        repository = MavenRepositoryFixture.start(tmp.resolve("served"));
        repository.artifact(ProcessorFixture.GROUP, ProcessorFixture.ARTIFACT, "1.0.0").jar(ProcessorFixture.jar("1.0.0")).publish();
        lib = GitFixture.create(tmp.resolve("lib"));
        lib.manifest("[package]\nname = \"lib\"\njava = \"17\"\n\n[build]\nannotation-processors = [\"" + ProcessorFixture.coordinate("1.0.0")
                + "\"]\nprocessor-options = { \"gen.greeting\" = \"hi\" }\n");
        lib.file("src/main/java/com/acme/lib/Lib.java", """
                package com.acme.lib;

                public final class Lib {
                    private Lib() {}

                    public static String text() {
                        return "lib says " + LibGen.describe();
                    }
                }
                """);
        lib.commit("lib");
        lib.tag("v1.0.0");

        home = tmp.resolve("ingot-home");
        app = tmp.toRealPath().resolve("app");
        write(".mvn/extensions.xml", """
                <extensions>
                  <extension>
                    <groupId>br.com.febasi.ingot</groupId>
                    <artifactId>ingot-maven-extension</artifactId>
                    <version>%s</version>
                  </extension>
                </extensions>
                """.formatted(System.getProperty("ingot.extensionVersion")));
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>billing</artifactId>
                  <version>1.0.0</version>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>
                  <repositories>
                    <repository>
                      <id>fixture</id>
                      <url>%s</url>
                    </repository>
                  </repositories>
                  <dependencies>
                    <dependency>
                      <groupId>example.com.acme</groupId>
                      <artifactId>lib</artifactId>
                      <version>1.0.0</version>
                    </dependency>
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
                """.formatted(repository.url()));
        // The consumer uses the generated class itself: it is part of lib's API.
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(com.acme.lib.Lib.text());
                        System.out.println("app sees " + com.acme.lib.LibGen.describe());
                    }
                }
                """);
    }

    @AfterEach
    void stop() {
        repository.close();
    }

    private void manifest(boolean allow) throws Exception {
        write("ingot.toml", "[package]\nname = \"billing\"\njava = \"17\"\n\n[dependencies]\n\"" + LIB + "\" = { version = \"1.0.0\", git = \""
                + lib.url() + "\" }\n" + (allow ? "\n[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN + "\"]\n" : ""));
    }

    private void write(String path, String content) throws Exception {
        Path p = app.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private Run maven(String... args) throws Exception {
        Path settings = tmp.resolve("settings.xml");
        if (!Files.exists(settings)) {
            Files.writeString(settings, "<settings/>\n", StandardCharsets.UTF_8);
        }
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("ingot.mavenHome"), "bin",
                System.getProperty("os.name", "").startsWith("Windows") ? "mvn.cmd" : "mvn").toString());
        command.addAll(List.of("--batch-mode", "--no-transfer-progress", "--errors", "-s", settings.toString(),
                "-Dmaven.repo.local=" + System.getProperty("ingot.mavenRepository"), "-Dingot.home=" + home));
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

    private List<ProcessorLockEntry> pinned() {
        return Lockfile.read(app).orElseThrow().processors();
    }

    @Test
    void withoutConsentTheBuildFailsAndNamesThePackageAndItsProcessors() throws Exception {
        manifest(false);

        Run r = maven("package");

        assertTrue(r.exit() != 0, r.output());
        assertTrue(r.output().contains("annotation processors that ingot.toml does not allow"), r.output());
        assertTrue(r.output().contains(LIB + " 1.0.0 declares " + ProcessorFixture.coordinate("1.0.0")), r.output());
        assertTrue(r.output().contains("\"" + LIB + "\" = [\"maven:" + GEN + "\"]"), r.output());
    }

    @Test
    void withConsentTheProcessorRunsPinnedAndTheConsumerUsesWhatItGenerated() throws Exception {
        manifest(true);

        Run r = maven("package");

        assertEquals(0, r.exit(), r.output());
        assertTrue(r.output().contains("lib says hi from Lib by gen 1.0.0"), r.output());
        assertTrue(r.output().contains("app sees hi from Lib by gen 1.0.0"), r.output());
        assertEquals(List.of(LIB + " " + GEN + ":1.0.0"), pinned().stream().map(p -> p.pkg() + " " + p.gav()).toList());

        Run locked = maven("package", "-Dingot.locked=true");
        assertEquals(0, locked.exit(), locked.output());
    }

    @Test
    void aProcessorJarWhoseHashDiffersFromTheLockIsRefused() throws Exception {
        manifest(true);
        Run pinning = maven("package");
        assertEquals(0, pinning.exit(), pinning.output());
        Path lock = app.resolve("ingot.lock");
        String pinned = pinned().get(0).hash();
        String forged = "sha256:" + "0".repeat(64);
        Files.writeString(lock, Files.readString(lock).replace(pinned, forged));

        Run r = maven("package");

        assertTrue(r.exit() != 0, r.output());
        assertTrue(r.output().contains("the annotation processor jar " + GEN + ":1.0.0 of " + LIB + " has " + pinned), r.output());
        assertTrue(r.output().contains("pins " + forged), r.output());
        assertTrue(Files.readString(lock).contains(forged), "a refused jar never changes the lock");
    }

    @Test
    void aPackageWithoutProcessorsNeverRunsAProcessorFromItsClassPath() throws Exception {
        // plain has the processor jar as an ordinary dependency and declares no processors: even a
        // build that asks every module for -proc:full (as a future default might) runs nothing.
        GitFixture plain = GitFixture.create(tmp.resolve("plain"));
        plain.manifest(GitFixture.compiledManifest("plain", "\"maven:" + GEN + "\" = \"1.0.0\""));
        plain.file("src/main/java/com/acme/plain/Plain.java", "package com.acme.plain; public final class Plain {}\n");
        plain.commit("plain");
        plain.tag("v1.0.0");
        write("ingot.toml", "[package]\nname = \"billing\"\njava = \"17\"\n\n[dependencies]\n\"example.com/acme/plain\" = { version = \"1.0.0\", git = \""
                + plain.url() + "\" }\n");
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("plain " + com.acme.plain.Plain.class.getSimpleName());
                    }
                }
                """);
        write("pom.xml", Files.readString(app.resolve("pom.xml")).replace("<artifactId>lib</artifactId>", "<artifactId>plain</artifactId>"));

        Run r = maven("package", "-Dmaven.compiler.proc=full");

        assertEquals(0, r.exit(), r.output());
        Path classes = app.resolve(".ingot/maven/plain/target/classes/com/acme/plain");
        assertTrue(Files.isRegularFile(classes.resolve("Plain.class")), r.output());
        assertFalse(Files.exists(classes.resolve("PlainGen.class")), "a class path processor ran");
    }
}
