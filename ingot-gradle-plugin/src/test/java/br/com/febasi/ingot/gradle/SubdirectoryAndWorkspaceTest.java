package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-21 (ADR-0016) through Gradle TestKit: packages from repository subdirectories, each with
 * its own module coordinate, and a workspace whose members are projects of the build.
 */
class SubdirectoryAndWorkspaceTest {
    private static final String MONO = "example.com/acme/mono";
    private static final String DECIMAL = MONO + "/decimal";
    private static final String MONEY = MONO + "/money";

    @TempDir
    Path tmp;

    private GitFixture mono;
    private Path home;

    @BeforeEach
    void monorepo() {
        mono = GitFixture.create(tmp.resolve("mono"));
        mono.manifest(GitFixture.compiledManifest("mono"));
        mono.file("src/main/java/com/acme/Root.java", "package com.acme; public class Root {}\n");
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
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", path = \"decimal\", git = \"" + mono.url() + "\" }"));
        mono.file("money/src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL";
                    }
                }
                """);
        mono.commit("mono");
        mono.tag("v1.0.0").tag("decimal/v0.9.0").tag("money/v2.0.0");
        home = tmp.resolve("ingot-home");
    }

    private static void write(Path dir, String path, String content) throws Exception {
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

    private static final String MAIN = """
            package com.acme.billing;

            import com.acme.money.Money;

            public class Main {
                public static void main(String[] args) {
                    System.out.println("total: " + new Money(1250).text());
                }
            }
            """;

    @Test
    void packagesFromSubdirectoriesOfOneRepositoryBuildWithTheirOwnCoordinates() throws Exception {
        Path app = tmp.resolve("app");
        write(app, "ingot.toml", GitFixture.compiledManifest("billing",
                "\"" + MONEY + "\" = { version = \"2.0.0\", path = \"money\", git = \"" + mono.url() + "\" }",
                "\"" + MONO + "\" = { version = \"1.0.0\", git = \"" + mono.url() + "\" }"));
        write(app, "settings.gradle.kts", "plugins {\n    id(\"br.com.febasi.ingot\")\n}\n\nrootProject.name = \"billing\"\n");
        write(app, "build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/mono/money"))
                    implementation(ingot("example.com/acme/mono"))
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }

                tasks.register("coordinates") {
                    val lines = listOf("example.com/acme/mono", "example.com/acme/mono/money", "example.com/acme/mono/decimal")
                        .map { it + " " + ingot.coordinate(it) }
                    doLast { lines.forEach { println("coordinate " + it) } }
                }
                """);
        write(app, "src/main/java/com/acme/billing/Main.java", MAIN);

        BuildResult r = gradle(app, "run", "coordinates").build();
        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertTrue(r.getOutput().contains("coordinate example.com/acme/mono example.com.acme:mono"), r.getOutput());
        assertTrue(r.getOutput().contains("coordinate example.com/acme/mono/money example.com.acme.mono:money"), r.getOutput());
        assertTrue(r.getOutput().contains("coordinate example.com/acme/mono/decimal example.com.acme.mono:decimal"), r.getOutput());

        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(MONO, DECIMAL, MONEY), lock.entries().stream().map(LockEntry::path).toList());
        assertEquals("money/v2.0.0", lock.find(MONEY).orElseThrow().tag());
        assertEquals("decimal", lock.find(DECIMAL).orElseThrow().subdir());

        BuildResult source = gradle(app, "run", "-Pingot.mode=source").build();
        assertTrue(source.getOutput().contains("total: 12.50 BRL"), source.getOutput());
    }

    @Test
    void workspaceMembersAreProjectsOfTheBuild() throws Exception {
        Path ws = tmp.resolve("ws");
        write(ws, "ingot.toml", "[package]\nname = \"ws\"\njava = \"17\"\n\n[workspace]\nrepository = \"example.com/acme/ws\"\n"
                + "members = [\"money\", \"tools/app\"]\n");
        write(ws, "settings.gradle.kts", "plugins {\n    id(\"br.com.febasi.ingot\")\n}\n\nrootProject.name = \"ws\"\n");
        write(ws, "money/ingot.toml", GitFixture.compiledManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", path = \"decimal\", git = \"" + mono.url() + "\" }"));
        write(ws, "money/build.gradle.kts", """
                plugins {
                    `java-library`
                }

                dependencies {
                    api(ingot("example.com/acme/mono/decimal"))
                }
                """);
        write(ws, "money/src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL (workspace)";
                    }
                }
                """);
        // The version is one no tag has: inside the workspace the member itself is used.
        write(ws, "tools/app/ingot.toml", GitFixture.compiledManifest("app",
                "\"example.com/acme/ws/money\" = { version = \"7.0.0\", path = \"money\" }"));
        write(ws, "tools/app/build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/ws/money"))
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }

                tasks.register("where") {
                    val money = ingot.projectPath("example.com/acme/ws/money")
                    doLast { println("member " + money) }
                }
                """);
        write(ws, "tools/app/src/main/java/com/acme/billing/Main.java", MAIN);

        BuildResult r = gradle(ws, ":tools:app:run", ":tools:app:where").build();
        assertTrue(r.getOutput().contains("total: 12.50 BRL (workspace)"), r.getOutput());
        assertTrue(r.getOutput().contains("member :money"), r.getOutput());

        Lockfile lock = Lockfile.read(ws).orElseThrow();
        assertEquals(List.of(DECIMAL), lock.entries().stream().map(LockEntry::path).toList());
        assertFalse(Files.exists(ws.resolve("money/ingot.lock")));
    }
}
