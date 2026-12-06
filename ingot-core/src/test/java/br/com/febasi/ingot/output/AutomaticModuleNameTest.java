package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-75: a package that names its JPMS module ({@code [package] module}) and has no
 * {@code module-info.java} is compiled into a jar whose manifest names it as
 * {@code Automatic-Module-Name}, so a modular consumer can {@code requires} it.
 */
class AutomaticModuleNameTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String JDK = "Test JDK 25.0.1";
    private static final String PLAIN_MANIFEST = "Manifest-Version: 1.0\r\nCreated-By: Ingot\r\n\r\n";
    private static final String DECIMAL_SOURCE = """
            package com.acme.decimal;

            public final class Decimal {
                private Decimal() {}

                public static String format(long cents) {
                    return cents / 100 + "." + String.format("%02d", cents % 100);
                }
            }
            """;

    @TempDir
    Path tmp;

    /** A decimal package released as v1.0.0 with the given {@code [package]} lines and files. */
    private GitFixture decimal(String packageLines, Map<String, String> files) throws IOException {
        GitFixture repo = GitFixture.create(tmp.resolve("decimal"));
        repo.manifest("[package]\nname = \"decimal\"\njava = \"17\"\n" + packageLines + "\n[dependencies]\n");
        repo.file("src/main/java/com/acme/decimal/Decimal.java", DECIMAL_SOURCE);
        for (Map.Entry<String, String> f : files.entrySet()) {
            repo.file(f.getKey(), f.getValue());
        }
        repo.commit("decimal");
        repo.tag("v1.0.0");
        return repo;
    }

    /** The output of decimal as a project that requires it plans it. */
    private Output output(OutputCache cache, GitFixture decimal, String project) throws IOException {
        Path dir = tmp.resolve(project);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"" + project + "\"\n\n[dependencies]\n\"" + DECIMAL
                + "\" = { version = \"1.0.0\", git = \"" + decimal.url() + "\" }\n");
        Workspace.LockResult r = new Workspace(dir, new GitSource(tmp.resolve("home"), new GitRunner(), w -> {}))
                .lock(false, true);
        return cache.plan(r.resolution(), r.sources()).get(DECIMAL);
    }

    private OutputCache cache() {
        return new OutputCache(tmp.resolve("home"), JDK, w -> {});
    }

    /** The jar of decimal as binary mode compiles it. */
    private Path compiled(GitFixture decimal) throws IOException {
        OutputCache cache = cache();
        Output o = output(cache, decimal, "app");
        cache.ensure(o, Map.of(DECIMAL, o));
        return cache.jar(o);
    }

    private static String manifestText(byte[] jar) throws IOException {
        try (JarInputStream in = new JarInputStream(new java.io.ByteArrayInputStream(jar))) {
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            in.getManifest().write(text);
            return text.toString(StandardCharsets.UTF_8);
        }
    }

    private static String automaticName(Path jar) throws IOException {
        try (JarFile j = new JarFile(jar.toFile())) {
            return j.getManifest().getMainAttributes().getValue("Automatic-Module-Name");
        }
    }

    private static byte[] manifestEntry(Path jar) throws IOException {
        try (JarFile j = new JarFile(jar.toFile())) {
            return j.getInputStream(j.getEntry(JarFile.MANIFEST_NAME)).readAllBytes();
        }
    }

    /** Compiles a modular application that requires {@code module} against {@code jar} on the module path. */
    private int compileModularConsumer(Path jar, String module) throws IOException {
        Path src = tmp.resolve("consumer/src");
        Files.createDirectories(src.resolve("app"));
        Files.writeString(src.resolve("module-info.java"), "module app {\n    requires " + module + ";\n}\n");
        Files.writeString(src.resolve("app/App.java"), """
                package app;

                public final class App {
                    public static String text() {
                        return com.acme.decimal.Decimal.format(1250);
                    }
                }
                """);
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int code = ToolProvider.getSystemJavaCompiler().run(null, null, errors, "--module-path", jar.toString(), "-d",
                tmp.resolve("consumer/classes").toString(), src.resolve("module-info.java").toString(),
                src.resolve("app/App.java").toString());
        assertTrue(code == 0, errors.toString(StandardCharsets.UTF_8));
        return code;
    }

    @Test
    void aPackageWithAModuleAndNoModuleInfoNamesItsAutomaticModuleAndAModularConsumerRequiresIt() throws Exception {
        Path jar = compiled(decimal("module = \"com.acme.decimal\"\n", Map.of()));

        assertEquals("com.acme.decimal", automaticName(jar));
        assertEquals("Manifest-Version: 1.0\r\nCreated-By: Ingot\r\nAutomatic-Module-Name: com.acme.decimal\r\n\r\n",
                new String(manifestEntry(jar), StandardCharsets.UTF_8), "the attributes come in a fixed order");
        ModuleReference found = ModuleFinder.of(jar).findAll().iterator().next();
        assertEquals("com.acme.decimal", found.descriptor().name());
        assertTrue(found.descriptor().isAutomatic());
        assertEquals(0, compileModularConsumer(jar, "com.acme.decimal"));
    }

    @Test
    void theSameInputsGiveTheSameBytes() throws Exception {
        GitFixture repo = decimal("module = \"com.acme.decimal\"\n", Map.of());
        OutputCache cache = cache();
        Output o = output(cache, repo, "app");

        JavaCompilation.Jars first = JavaCompilation.compile(o, List.of());
        JavaCompilation.Jars second = JavaCompilation.compile(o, List.of());

        assertArrayEquals(first.jar(), second.jar());
        assertTrue(manifestText(first.jar()).contains("Automatic-Module-Name: com.acme.decimal"), manifestText(first.jar()));
        assertTrue(!manifestText(first.sources()).contains("Automatic-Module-Name"), "the sources jar is not a module");
    }

    @Test
    void aLongModuleNameIsWrappedAsTheJarSpecificationRequires() throws Exception {
        String name = "com.acme." + "segment.".repeat(20) + "money";
        byte[] manifest = JavaCompilation.manifest(name);

        for (String line : new String(manifest, StandardCharsets.US_ASCII).split("\r\n")) {
            assertTrue(line.length() <= 72, line);
        }
        java.util.jar.Manifest read = new java.util.jar.Manifest(new java.io.ByteArrayInputStream(manifest));
        assertEquals(name, read.getMainAttributes().getValue("Automatic-Module-Name"));
        Path jar = tmp.resolve("long.jar");
        Files.write(jar, JavaCompilation.zip(new java.util.TreeMap<>(Map.of("com/acme/money/M.class", new byte[0])), manifest));
        assertEquals(name, automaticName(jar));
    }

    @Test
    void aPackageWithoutAModuleKeepsThePlainManifest() throws Exception {
        Path jar = compiled(decimal("", Map.of()));

        assertNull(automaticName(jar));
        assertEquals(PLAIN_MANIFEST, new String(manifestEntry(jar), StandardCharsets.UTF_8));
    }

    @Test
    void aPackageWithItsOwnModuleInfoIsUnchanged() throws Exception {
        Path jar = compiled(decimal("module = \"com.acme.decimal\"\n", Map.of("src/main/java/module-info.java",
                "module com.acme.decimal {\n    exports com.acme.decimal;\n}\n")));

        assertNull(automaticName(jar), "an explicit module needs no automatic name");
        assertEquals(PLAIN_MANIFEST, new String(manifestEntry(jar), StandardCharsets.UTF_8));
        try (JarFile j = new JarFile(jar.toFile()); Stream<java.util.jar.JarEntry> s = j.stream()) {
            assertTrue(s.anyMatch(e -> e.getName().equals("module-info.class")));
        }
        ModuleReference found = ModuleFinder.of(jar).findAll().iterator().next();
        assertTrue(!found.descriptor().isAutomatic());
        assertEquals(0, compileModularConsumer(jar, "com.acme.decimal"));
    }

    @Test
    void theModuleNameTravelsInTheRecordTheGradleTaskReads() throws Exception {
        Output o = output(cache(), decimal("module = \"com.acme.decimal\"\n", Map.of()), "app");

        assertEquals("com.acme.decimal", o.moduleName());
        Output again = Output.decode(o.encode());
        assertEquals(o, again);
        assertArrayEquals(JavaCompilation.compile(o, List.of()).jar(), JavaCompilation.compile(again, List.of()).jar());
    }

    @Test
    void aPrebuiltJarNamesTheModuleToo() throws Exception {
        GitFixture repo = decimal("module = \"com.acme.decimal\"\n", Map.of());

        Prebuilt.Published p = Prebuilt.build(DECIMAL, "1.0.0", "17", "com.acme.decimal", repo.directory(), List.of(), Map.of(), cache());
        Prebuilt.Published plain = Prebuilt.build(DECIMAL, "1.0.0", "17", null, repo.directory(), List.of(), Map.of(), cache());

        assertTrue(manifestText(p.jar()).contains("Automatic-Module-Name: com.acme.decimal"), manifestText(p.jar()));
        assertNotEquals(p.statement().jar(), plain.statement().jar(), "the attribute is part of the jar digest");
        assertEquals(p.statement().sources(), plain.statement().sources());
    }
}
