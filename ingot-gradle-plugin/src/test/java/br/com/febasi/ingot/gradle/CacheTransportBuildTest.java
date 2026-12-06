package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.CacheTransport;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-33 acceptance: a clean CI run with a warm cache directory skips fetch and compile. A first
 * build in binary mode fills one Ingot home, the cache directory is exported from it, and a
 * second checkout with an empty home and no reachable git host imports it and builds.
 */
class CacheTransportBuildTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.compiledManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java",
                "package com.acme.decimal;\n\npublic final class Decimal {\n    public static String format(long c) {\n"
                        + "        return c / 100 + \".\" + String.format(\"%02d\", c % 100);\n    }\n}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.0");
        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.compiledManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java",
                "package com.acme.money;\n\npublic record Money(long cents) {\n    public String text() {\n"
                        + "        return com.acme.decimal.Decimal.format(cents) + \" BRL\";\n    }\n}\n");
        money.commit("money");
        money.tag("v1.4.0");
    }

    private Path consumer(String name) throws IOException {
        Path dir = tmp.resolve(name);
        write(dir, "ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        write(dir, "settings.gradle.kts", "plugins {\n    id(\"br.com.febasi.ingot\")\n}\n\nrootProject.name = \"app\"\n");
        write(dir, "build.gradle.kts", "plugins {\n    application\n}\n\ndependencies {\n    implementation(ingot(\"" + MONEY
                + "\"))\n}\n\napplication {\n    mainClass = \"app.Main\"\n}\n");
        write(dir, "src/main/java/app/Main.java", "package app;\n\npublic class Main {\n    public static void main(String[] a) {\n"
                + "        System.out.println(\"total: \" + new com.acme.money.Money(1250).text());\n    }\n}\n");
        return dir;
    }

    private static void write(Path dir, String path, String content) throws IOException {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private static GradleRunner gradle(Path dir, Path home, String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.addAll(List.of("--configuration-cache", "--stacktrace", "--warning-mode=fail", "-Pingot.home=" + home,
                "-Pingot.locked=true"));
        return GradleRunner.create()
                .withProjectDir(dir.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    /** Every file of the home's compiled outputs, with its identity and time: a compile writes new files. */
    private static List<String> outputs(Path home) throws IOException {
        Path build = home.resolve("build");
        try (Stream<Path> s = Files.walk(build)) {
            return s.filter(Files::isRegularFile).map(p -> {
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
                    return build.relativize(p) + " " + a.fileKey() + " " + a.lastModifiedTime().toMillis();
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).sorted().toList();
        }
    }

    @Test
    void aCleanHomeWithAWarmCacheBuildsWithoutGitHostsAndWithoutCompilingAPackage() throws Exception {
        Path main = consumer("main");
        Path mainHome = tmp.resolve("main-home");
        GitRunner git = new GitRunner();
        new Workspace(main, new GitSource(mainHome, git, w -> {})).lock(false, true);
        assertTrue(gradle(main, mainHome, "run").build().getOutput().contains("total: 12.50 BRL"));
        CacheTransport.Exported e = new CacheTransport(new Workspace(main, new GitSource(mainHome, git, w -> {})), w -> {})
                .export(tmp.resolve("cache"), "ingot test", true);
        assertEquals(2, e.sources());
        assertEquals(2, e.outputs());

        // The clean CI run: a fresh checkout, an empty home, and the git hosts gone.
        Path ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        for (String f : List.of("ingot.toml", "ingot.lock", "settings.gradle.kts", "build.gradle.kts", "src/main/java/app/Main.java")) {
            write(ci, f, Files.readString(main.resolve(f)));
        }
        Files.move(tmp.resolve("decimal"), tmp.resolve("decimal-gone"));
        Files.move(tmp.resolve("money"), tmp.resolve("money-gone"));
        Path ciHome = tmp.resolve("ci-home");
        CacheTransport.Imported i = new CacheTransport(new Workspace(ci, new GitSource(ciHome, git, w -> {})), w -> {})
                .importFrom(tmp.resolve("cache"), true, CacheTransport.DEFAULT_CHECKS);
        assertEquals(2, i.sources());
        assertEquals(2, i.outputs());
        List<String> imported = outputs(ciHome);

        BuildResult r = gradle(ci, ciHome, "run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertNull(r.task(":ingot:money:compileJava"));
        assertEquals(imported, outputs(ciHome), "no package was compiled: the build consumed the imported jars");
        assertFalse(Files.exists(ciHome.resolve("git")), "no mirror was created: no git host was asked");
    }
}
