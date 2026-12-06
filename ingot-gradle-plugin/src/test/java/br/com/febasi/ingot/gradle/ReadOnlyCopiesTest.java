package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-89: files Ingot marks read-only (compiled outputs, tree files; the DOS attribute on Windows,
 * mode 0444 elsewhere) are copied by the build into the project: by {@code Copy}, {@code Sync},
 * {@code installDist}, {@code processResources} and a build script's own {@code Files.copy}. Those
 * copies may keep the mark, and a later copy over them or a {@code clean} must still work.
 */
class ReadOnlyCopiesTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private Path home;
    private Path app;

    @BeforeEach
    void graph() throws Exception {
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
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
        decimal.commit("decimal");
        decimal.tag("v0.9.0");

        GitFixture money = GitFixture.create(tmp.resolve("money"));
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
        write("ingot.toml", "[package]\nname = \"app\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        write("build.gradle.kts", """
                import java.nio.file.Files

                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/money"))
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }

                tasks.register<Copy>("copyLibs") {
                    from(configurations.runtimeClasspath)
                    into(layout.buildDirectory.dir("copied"))
                }

                tasks.register<Copy>("copyData") {
                    from("data")
                    into(layout.buildDirectory.dir("data"))
                }

                tasks.register<Sync>("syncLibs") {
                    from(configurations.runtimeClasspath)
                    into(layout.buildDirectory.dir("synced"))
                }

                // A build script's own copy: java.nio, which carries the DOS attributes on Windows.
                tasks.register("ownCopy") {
                    val cp: FileCollection = configurations.runtimeClasspath.get()
                    val out = layout.buildDirectory.dir("own")
                    doLast {
                        val dir = out.get().asFile.toPath()
                        Files.createDirectories(dir)
                        cp.files.forEach { Files.copy(it.toPath(), dir.resolve(it.name)) }
                    }
                }
                """);
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                import com.acme.money.Money;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("total: " + new Money(1250).text());
                    }
                }
                """);
    }

    private void settings(String block) throws IOException {
        write("settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                %s
                rootProject.name = "app"
                """.formatted(block));
    }

    private void write(String path, String content) throws IOException {
        Path p = app.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private BuildResult gradle(String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(app.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all)
                .build();
    }

    /** Whether {@code file} carries Ingot's mark: the DOS attribute where it is used, no write permission elsewhere. */
    private static boolean marked(Path file) throws IOException {
        if (dosMark(file)) {
            return Boolean.TRUE.equals(Files.getAttribute(file, "dos:readonly", LinkOption.NOFOLLOW_LINKS));
        }
        return !Files.isWritable(file);
    }

    /** Whether Ingot's mark is the DOS attribute on the file system of {@code file}, as on Windows. */
    private static boolean dosMark(Path file) {
        var views = file.getFileSystem().supportedFileAttributeViews();
        return views.contains("dos") && !views.contains("posix");
    }

    private static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).sorted().toList();
        }
    }

    /** {@code path=marked} for every file under {@code dir}, for a failure message. */
    private static String marks(Path dir) throws IOException {
        StringBuilder b = new StringBuilder();
        for (Path f : files(dir)) {
            b.append(dir.relativize(f)).append('=').append(marked(f)).append('\n');
        }
        return b.toString();
    }

    @Test
    void copiesOfCompiledOutputsAreCopiedAgainAndCleaned() throws Exception {
        settings("");
        write("data/own.txt", "the build's own read-only file\n");
        Path own = app.resolve("data/own.txt");
        assertTrue(own.toFile().setWritable(false));
        gradle("copyLibs", "syncLibs", "installDist", "ownCopy", "copyData");

        Path build = app.resolve("build");
        String observed = marks(build);
        for (String dir : List.of("copied", "synced", "install/app/lib", "own")) {
            assertTrue(Files.isRegularFile(build.resolve(dir).resolve("money-1.4.0.jar")), dir + "\n" + observed);
        }
        // Gradle's copies of Ingot's files are writable, so a copy over them works.
        for (String dir : List.of("copied", "synced", "install/app/lib")) {
            for (String jar : List.of("money-1.4.0.jar", "decimal-0.9.0.jar")) {
                assertFalse(marked(build.resolve(dir).resolve(jar)), dir + "/" + jar + "\n" + observed);
            }
        }
        // The build's own files keep what Gradle gives them: a copy keeps the source's mode.
        if (!dosMark(own)) {
            assertTrue(marked(build.resolve("data/own.txt")), observed);
        }
        // The cache keeps its mark whatever the copies do.
        for (Path jar : files(home.resolve("build"))) {
            if (jar.toString().endsWith(".jar")) {
                assertTrue(marked(jar), jar.toString());
            }
        }

        // A copy over the earlier copies: what a changed dependency or --rerun does.
        gradle("copyLibs", "--rerun", "syncLibs", "--rerun", "installDist", "--rerun");
        BuildResult clean = gradle("clean");

        // The configuration cache writes its report into build/ after clean ran.
        for (String dir : List.of("copied", "synced", "install", "own", "data", "libs")) {
            assertFalse(Files.exists(build.resolve(dir)), "clean removed " + dir + "\n" + observed + clean.getOutput());
        }
    }

    @Test
    void resourcesCopiedFromATreeAreCopiedAgainAndCleaned() throws Exception {
        settings("ingot {\n    mode = \"source\"\n}\n");
        BuildResult r = gradle("run");
        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());

        Path resources = app.resolve("build/ingot/money/resources/main");
        Path currency = resources.resolve("com/acme/money/currency.txt");
        assertTrue(Files.isRegularFile(currency), marks(app.resolve("build")));
        String observed = marks(resources);
        assertFalse(marked(currency), observed);

        gradle(":ingot:money:processResources", "--rerun");
        assertEquals("BRL\n", Files.readString(currency));
        BuildResult clean = gradle("clean");

        assertFalse(Files.exists(app.resolve("build/ingot")), "clean removed the copies\n" + observed + clean.getOutput());
    }
}
