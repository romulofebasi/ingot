package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.maven.MavenRepositoryFixture;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-16: the standalone build compiles, tests, runs and packages real sample projects in a
 * temporary directory, with git packages from {@link GitFixture} repositories and Maven
 * artifacts (JUnit included) from an in-process Maven repository. Assertions are on produced
 * jars, test reports, exit codes and program output.
 */
class StandaloneBuildTest {
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private MavenRepositoryFixture repo;
    private GitFixture money;
    private Path app;
    private ByteArrayOutputStream out;
    private ByteArrayOutputStream err;

    @BeforeEach
    void samples() throws IOException {
        repo = MavenRepositoryFixture.start(tmp.resolve("served"));
        Path work = tmp.resolve("work");
        repo.artifact("com.example", "decimal", "1.0").jar(Samples.jar(work, Map.of("decimal.Decimal",
                Samples.type("decimal.Decimal", "public static String scale() { return \"2\"; }")), List.of(), Map.of())).publish();
        repo.artifact("com.example", "decimal", "1.1").jar(Samples.jar(work, Map.of("decimal.Decimal",
                Samples.type("decimal.Decimal", "public static String scale() { return \"3\"; }")), List.of(), Map.of())).publish();
        money = GitFixture.create(tmp.resolve("repos").resolve("money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.file("src/main/java/money/Money.java", Samples.type("money.Money", "public static String currency() { return \"BRL\"; }"));
        money.commit("money");
        money.tag("v1.0.0");
        app = tmp.resolve("app");
    }

    @AfterEach
    void stop() {
        repo.close();
    }

    private String repositories() {
        return "\n[maven-repositories]\ncentral = { url = \"" + repo.url() + "\", allow-http = true }\n";
    }

    private String moneyDependency(String extra) {
        return "\"" + MONEY + "\" = { version = \"1.0.0\", git = \"" + money.url() + "\"" + extra + " }";
    }

    private void manifest(Path dir, String pkg, String dependencies, String dev) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("ingot.toml"), "[package]\n" + pkg + "\n\n[dependencies]\n" + dependencies + "\n\n[dev-dependencies]\n"
                + dev + "\n" + repositories());
    }

    private static void write(Path dir, String file, String content) throws IOException {
        Path p = dir.resolve(file);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    /** {@code app.App} prints the currency of {@code money} and the scale of {@code decimal}, then its arguments. */
    private void application() throws IOException {
        manifest(app, "name = \"app\"\nmain = \"app.App\"", moneyDependency("") + "\n\"maven:com.example:decimal\" = \"1.0\"", "");
        write(app, "src/main/java/app/App.java", Samples.type("app.App", """
                public static void main(String[] args) throws Exception {
                    String greeting = new String(App.class.getResourceAsStream("/greeting.txt").readAllBytes()).strip();
                    System.out.println(greeting + " " + money.Money.currency() + " " + decimal.Decimal.scale() + " " + String.join(",", args));
                    if (args.length > 0 && args[0].equals("fail")) {
                        System.exit(3);
                    }
                }"""));
        write(app, "src/main/resources/greeting.txt", "hello\n");
    }

    private StandaloneBuild standalone(Path dir) {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        Path home = tmp.resolve("home");
        Workspace ws = new Workspace(dir, new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(4));
        return new StandaloneBuild(ws, home, Map.of(), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String errors() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private static List<String> entries(Path jar) throws IOException {
        try (JarFile j = new JarFile(jar.toFile()); Stream<java.util.jar.JarEntry> s = j.stream()) {
            return s.map(java.util.jar.JarEntry::getName).toList();
        }
    }

    private static String mainClass(Path jar) throws IOException {
        try (JarFile j = new JarFile(jar.toFile())) {
            return j.getManifest().getMainAttributes().getValue("Main-Class");
        }
    }

    // build ----------------------------------------------------------------------------------------

    @Test
    void buildCompilesAgainstGitPackagesAndMavenArtifactsIntoAReproducibleJar() throws Exception {
        application();
        StandaloneBuild.Built built = standalone(app).build(StandaloneBuild.Options.DEFAULT);
        Path jar = app.resolve("build/libs/app.jar");
        assertEquals(List.of(jar), built.jars());
        assertEquals(1, built.compiled());
        List<String> entries = entries(jar);
        assertTrue(entries.contains("app/App.class"), entries.toString());
        assertTrue(entries.contains("greeting.txt"), entries.toString());
        assertFalse(entries.stream().anyMatch(e -> e.startsWith("money/")), "dependencies are not copied into the jar");
        assertEquals("app.App", mainClass(jar));
        assertTrue(Files.readString(app.resolve("ingot.lock")).contains("com.example:decimal"), "the Maven artifact is locked");

        byte[] first = Files.readAllBytes(jar);
        deleteTree(app.resolve("build"));
        standalone(app).build(StandaloneBuild.Options.DEFAULT);
        assertArrayEquals(first, Files.readAllBytes(jar), "the same inputs give the same bytes");
    }

    @Test
    void aPackageWithAModuleNamesItsAutomaticModuleInItsJars() throws Exception {
        // ING-75: a modular consumer can require the jar by the name [package] module declares.
        manifest(app, "name = \"app\"\nmodule = \"com.acme.app\"\nmain = \"app.App\"", "", "");
        write(app, "src/main/java/app/App.java", Samples.type("app.App", "public static void main(String[] args) {}"));

        standalone(app).build(StandaloneBuild.Options.DEFAULT);
        Path jar = app.resolve("build/libs/app.jar");
        StandaloneBuild.Packaged thin = standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, false);

        for (Path j : List.of(jar, thin.jar())) {
            try (JarFile f = new JarFile(j.toFile())) {
                assertEquals("com.acme.app", f.getManifest().getMainAttributes().getValue("Automatic-Module-Name"), j.toString());
                assertEquals("app.App", f.getManifest().getMainAttributes().getValue("Main-Class"));
            }
            assertEquals("com.acme.app", java.lang.module.ModuleFinder.of(j).findAll().iterator().next().descriptor().name());
        }

        manifest(app, "name = \"app\"\nmodule = \"com.acme.application\"\nmain = \"app.App\"", "", "");
        assertEquals(1, standalone(app).build(StandaloneBuild.Options.DEFAULT).compiled(), "the module name is an input of the jar");
        try (JarFile f = new JarFile(jar.toFile())) {
            assertEquals("com.acme.application", f.getManifest().getMainAttributes().getValue("Automatic-Module-Name"));
        }
    }

    private static java.lang.module.ModuleDescriptor descriptor(Path jar) {
        return java.lang.module.ModuleFinder.of(jar).findAll().iterator().next().descriptor();
    }

    @Test
    void aRootPackageWithAModuleDescriptorCompilesRunsAndPackages() throws Exception {
        // ING-110: the descriptor compiles on the module path, where the root requires a git
        // package by the name its [package] module declares.
        GitFixture units = GitFixture.create(tmp.resolve("repos").resolve("units"));
        units.manifest("[package]\nname = \"units\"\nmodule = \"com.acme.units\"\n");
        units.file("src/main/java/units/Units.java", Samples.type("units.Units", "public static String meter() { return \"m\"; }"));
        units.commit("units");
        units.tag("v1.0.0");
        manifest(app, "name = \"app\"\nmain = \"app.App\"",
                "\"example.com/acme/units\" = { version = \"1.0.0\", git = \"" + units.url() + "\" }", "");
        write(app, "src/main/java/module-info.java", "module com.acme.app {\n    requires com.acme.units;\n}\n");
        write(app, "src/main/java/app/App.java", Samples.type("app.App",
                "public static void main(String[] args) { System.out.println(\"one \" + units.Units.meter()); }"));

        StandaloneBuild.Built built = standalone(app).build(StandaloneBuild.Options.DEFAULT);
        Path jar = app.resolve("build/libs/app.jar");
        assertEquals(1, built.compiled());
        assertEquals("com.acme.app", descriptor(jar).name());
        assertFalse(descriptor(jar).isAutomatic(), "the jar carries its own descriptor");

        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of()), errors());
        assertEquals("one m", output().strip());

        StandaloneBuild.Packaged thin = standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, false);
        assertFalse(descriptor(thin.jar()).isAutomatic());
        assertEquals("one m", java(app, "-jar", thin.jar().toString()));
    }

    @Test
    void aModularMemberRequiresAModularMember() throws Exception {
        // ING-110: a member that is a module requires another member that is one, on the module path.
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        String lib = "example.com/acme/mono/lib";
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\nmembers = [\"lib\", \"cli\"]\n");
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib"));
        mono.file("lib/src/main/java/module-info.java", "module com.acme.lib {\n    exports lib;\n}\n");
        mono.file("lib/src/main/java/lib/Lib.java", Samples.type("lib.Lib", "public static String text() { return \"lib\"; }"));
        mono.file("cli/ingot.toml", "[package]\nname = \"cli\"\nmain = \"cli.Main\"\n\n[dependencies]\n\"" + lib
                + "\" = { version = \"1.0.0\", path = \"lib\", git = \"" + mono.url() + "\" }\n");
        mono.file("cli/src/main/java/module-info.java", "module com.acme.cli {\n    requires com.acme.lib;\n}\n");
        mono.file("cli/src/main/java/cli/Main.java", Samples.type("cli.Main",
                "public static void main(String[] a) { System.out.println(lib.Lib.text() + \" from cli\"); }"));
        mono.commit("mono");
        Path root = mono.directory();

        assertEquals(0, standalone(root).run(StandaloneBuild.Options.DEFAULT, "cli", List.of()), errors());
        assertEquals("lib from cli", output().strip());
        assertEquals("com.acme.cli", descriptor(root.resolve("cli/build/libs/cli.jar")).name());
        assertEquals("com.acme.lib", descriptor(root.resolve("lib/build/libs/lib.jar")).name());
    }

    @Test
    void aModuleThatDoesNotRequireItsDependencyDoesNotReadIt() throws Exception {
        // ING-110: a module reads only what its descriptor requires; a dependency it does not
        // require fails with javac's own message, not with a source path error.
        manifest(app, "name = \"app\"\nmain = \"app.App\"", moneyDependency(""), "");
        write(app, "src/main/java/module-info.java", "module com.acme.app {}\n");
        write(app, "src/main/java/app/App.java", Samples.type("app.App",
                "public static void main(String[] args) { System.out.println(money.Money.currency()); }"));
        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));
        assertTrue(e.getMessage().contains("package money is not visible"), e.getMessage());
        // The package is in money-1.0.0.jar on the class path, the automatic module "money".
        assertTrue(e.getMessage().contains("package money is in money-1.0.0.jar, the automatic module money: add requires money;"),
                e.getMessage());
    }

    /** A git package {@code example.com/<owner>/<name>} 1.0.0 named {@code name}, with {@code module} unless null, and one class. */
    private GitFixture modulePackage(String owner, String name, String module, String type, String body) {
        GitFixture f = GitFixture.create(tmp.resolve("repos").resolve(owner).resolve(name));
        f.manifest("[package]\nname = \"" + name + "\"\n" + (module == null ? "" : "module = \"" + module + "\"\n"));
        f.file("src/main/java/" + type.replace('.', '/') + ".java", Samples.type(type, body));
        f.commit(name);
        f.tag("v1.0.0");
        return f;
    }

    private static String dependency(String path, GitFixture f) {
        return "\"" + path + "\" = { version = \"1.0.0\", git = \"" + f.url() + "\" }";
    }

    private void modularApp(String dependencies, String descriptor, String main) throws IOException {
        manifest(app, "name = \"app\"\nmain = \"app.App\"", dependencies, "");
        write(app, "src/main/java/module-info.java", descriptor);
        write(app, "src/main/java/app/App.java", Samples.type("app.App",
                "public static void main(String[] args) { System.out.println(" + main + "); }"));
    }

    @Test
    void aModuleRequiresOneOfTwoAutomaticModulesThatSplitAPackage() throws Exception {
        // Review of ING-110: with every jar on the module path, javac failed with "reads package
        // shared from both". Only what the descriptor requires is a module; the rest stays on the class path.
        GitFixture a = modulePackage("acme", "a", "com.acme.a", "shared.A", "public static String a() { return \"a\"; }");
        GitFixture b = modulePackage("acme", "b", "com.acme.b", "shared.B", "public static String b() { return \"b\"; }");
        modularApp(dependency("example.com/acme/a", a) + "\n" + dependency("example.com/acme/b", b),
                "module com.acme.app {\n    requires com.acme.a;\n}\n", "shared.A.a()");

        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of()), errors());
        assertEquals("a", output().strip());
    }

    @Test
    void twoPackagesWhoseJarsShareAFileNameDoNotBreakAModuleThatRequiresNeither() throws Exception {
        // Both jars are util-1.0.0.jar in the output cache, so both would be the automatic module "util".
        GitFixture x = modulePackage("x", "util", null, "x.X", "public static String x() { return \"x\"; }");
        GitFixture y = modulePackage("y", "util", null, "y.Y", "public static String y() { return \"y\"; }");
        modularApp(dependency("example.com/x/util", x) + "\n" + dependency("example.com/y/util", y),
                "module com.acme.app {}\n", "\"alone\"");

        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of()), errors());
        assertEquals("alone", output().strip());
    }

    @Test
    void requiringANameTwoJarsShareSaysWhichAndHowToRenameThem() throws Exception {
        GitFixture x = modulePackage("x", "util", null, "x.X", "");
        GitFixture y = modulePackage("y", "util", null, "y.Y", "");
        modularApp(dependency("example.com/x/util", x) + "\n" + dependency("example.com/y/util", y),
                "module com.acme.app {\n    requires util;\n}\n", "\"never\"");

        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));

        assertTrue(e.getMessage().contains("two jars of the compile class path are the module util"), e.getMessage());
        assertTrue(e.getMessage().contains("[package] module"), e.getMessage());
    }

    @Test
    void aMavenJarWhoseFileNameIsNoModuleNameStaysOnTheClassPath() throws Exception {
        // "native" is a keyword, so native-utils-1.0.jar has no automatic module name.
        repo.artifact("com.example", "native-utils", "1.0").jar(Samples.jar(tmp.resolve("work"),
                Map.of("nat.Utils", Samples.type("nat.Utils", "")), List.of(), Map.of())).publish();
        modularApp("\"maven:com.example:native-utils\" = \"1.0\"", "module com.acme.app {}\n", "\"plain\"");

        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of()), errors());
        assertEquals("plain", output().strip());
    }

    @Test
    void aMissingRequiredModuleNamesTheModulesThereAre() throws Exception {
        GitFixture a = modulePackage("acme", "a", "com.acme.a", "shared.A", "");
        modularApp(dependency("example.com/acme/a", a), "module com.acme.app {\n    requires com.acme.missing;\n}\n", "\"never\"");

        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));

        assertTrue(e.getMessage().contains("module not found: com.acme.missing"), e.getMessage());
        assertTrue(e.getMessage().contains("com.acme.a"), "the hint lists the modules on the path: " + e.getMessage());
        assertTrue(e.getMessage().contains("[package] module"), e.getMessage());
    }

    @Test
    void aDescriptorOutsideSrcMainJavaIsAnError() throws Exception {
        manifest(app, "name = \"app\"", "", "");
        write(app, "src/main/java/app/module-info.java", "module com.acme.app {}\n");
        write(app, "src/main/java/app/App.java", Samples.type("app.App", ""));

        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));

        assertTrue(e.getMessage().contains("src/main/java/app/module-info.java"), e.getMessage());
        assertTrue(e.getMessage().contains("only src/main/java/module-info.java"), e.getMessage());
    }

    @Test
    void aModuleWithALinkedSourceIsAnError() throws Exception {
        manifest(app, "name = \"app\"", "", "");
        write(app, "src/main/java/module-info.java", "module com.acme.app {}\n");
        write(app, "elsewhere/Linked.java", Samples.type("app.Linked", ""));
        Files.createDirectories(app.resolve("src/main/java/app"));
        try {
            Files.createSymbolicLink(app.resolve("src/main/java/app/Linked.java"), app.resolve("elsewhere/Linked.java"));
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.abort("this system cannot create symbolic links: " + e.getMessage());
        }
        write(app, "src/main/java/app/App.java", Samples.type("app.App", "static Linked l;"));

        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));

        assertTrue(e.getMessage().contains("src/main/java/app/Linked.java is a link"), e.getMessage());
    }

    @Test
    void anUnchangedBuildIsSkippedAndEveryInputChangeCompilesAgain() throws Exception {
        application();
        standalone(app).build(StandaloneBuild.Options.DEFAULT);
        Path jar = app.resolve("build/libs/app.jar");
        FileTime stamp = FileTime.fromMillis(1_000_000_000L);
        Files.setLastModifiedTime(jar, stamp);

        StandaloneBuild.Built again = standalone(app).build(StandaloneBuild.Options.DEFAULT);
        assertEquals(0, again.compiled(), output());
        assertEquals(1, again.upToDate());
        assertTrue(output().contains("app is up to date"), output());
        assertEquals(stamp, Files.getLastModifiedTime(jar), "a skipped build leaves the jar alone");

        write(app, "src/main/resources/greeting.txt", "hi\n");
        assertEquals(1, standalone(app).build(StandaloneBuild.Options.DEFAULT).compiled(), "a resource changed");
        write(app, "src/main/java/app/Extra.java", Samples.type("app.Extra", ""));
        assertEquals(1, standalone(app).build(StandaloneBuild.Options.DEFAULT).compiled(), "a source was added");
        manifest(app, "name = \"app\"\nmain = \"app.App\"", moneyDependency("") + "\n\"maven:com.example:decimal\" = \"1.1\"", "");
        assertEquals(1, standalone(app).build(StandaloneBuild.Options.DEFAULT).compiled(), "the class path changed");
        assertEquals(0, standalone(app).build(StandaloneBuild.Options.DEFAULT).compiled(), "and nothing since");
    }

    @Test
    void aCompileErrorFailsWithJavacsMessageAndTheNextBuildTriesAgain() throws Exception {
        application();
        write(app, "src/main/java/app/Broken.java", "package app; class Broken { int x = \"no\"; }\n");
        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));
        assertTrue(e.getMessage().contains("src/main/java/app/Broken.java:1: error: incompatible types"), e.getMessage());
        Files.delete(app.resolve("src/main/java/app/Broken.java"));
        assertEquals(1, standalone(app).build(StandaloneBuild.Options.DEFAULT).compiled());
    }

    @Test
    void annotationProcessorsDoNotRunAndTheErrorSaysSo() throws Exception {
        repo.artifact("com.example", "lombokish", "1.0").jar(Samples.jar(tmp.resolve("work"), Map.of(), List.of(),
                Map.of("META-INF/services/javax.annotation.processing.Processor", "com.example.Processor\n"))).publish();
        manifest(app, "name = \"app\"", "\"maven:com.example:lombokish\" = \"1.0\"", "");
        write(app, "src/main/java/app/App.java", "package app; class App { Generated g; }\n");
        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));
        assertTrue(e.getMessage().contains("lombokish-1.0.jar declares annotation processors"), e.getMessage());
        assertTrue(e.getMessage().contains("docs/manifest.md#annotation-processors"), e.getMessage());
    }

    // class paths by kind ----------------------------------------------------------------------------

    @Test
    void compileOnlyIsAbsentAtRunTimeAndRuntimeOnlyIsAbsentAtCompileTime() throws Exception {
        Path work = tmp.resolve("work");
        repo.artifact("com.example", "api", "1.0").jar(Samples.jar(work, Map.of("api.Api", Samples.type("api.Api", "")), List.of(),
                Map.of())).publish();
        repo.artifact("com.example", "impl", "1.0").jar(Samples.jar(work, Map.of("impl.Impl", Samples.type("impl.Impl", "")), List.of(),
                Map.of())).publish();
        manifest(app, "name = \"app\"\nmain = \"app.App\"", moneyDependency(", kind = \"compile-only\"")
                + "\n\"maven:com.example:api\" = { version = \"1.0\", kind = \"compile-only\" }"
                + "\n\"maven:com.example:impl\" = { version = \"1.0\", kind = \"runtime-only\" }", "");
        write(app, "src/main/java/app/App.java", Samples.type("app.App", """
                static boolean present(String name) {
                    try { Class.forName(name); return true; } catch (ClassNotFoundException e) { return false; }
                }
                static void compiledAgainst(api.Api api, money.Money money) {
                }
                public static void main(String[] args) {
                    System.out.println("api=" + present("api.Api") + " money=" + present("money.Money") + " impl=" + present("impl.Impl"));
                }"""));
        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of()), errors());
        assertTrue(output().contains("api=false money=false impl=true"), output());

        write(app, "src/main/java/app/UsesImpl.java", "package app; class UsesImpl { impl.Impl i; }\n");
        IngotException e = assertThrows(IngotException.class, () -> standalone(app).build(StandaloneBuild.Options.DEFAULT));
        assertTrue(e.getMessage().contains("package impl does not exist"), e.getMessage());
    }

    // run ------------------------------------------------------------------------------------------

    @Test
    void runStartsTheMainClassWithArgumentsAndReturnsItsExitCode() throws Exception {
        application();
        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of("a", "b")), errors());
        assertEquals("hello BRL 2 a,b", output().strip(), "the program's standard output is its own; build progress goes to stderr");
        assertEquals(3, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of("fail")));
    }

    @Test
    void runPassesArgumentsUnchangedWhateverTheyHold() throws Exception {
        // ING-66: on Windows a command line is one string; quotes, a trailing backslash or an
        // option-like argument must reach the program exactly as given.
        application();
        List<String> args = List.of("x y", "say \"hi\"", "", "-cp", "@file", "C:\\dir\\", "line\nbreak", "tab\there", "#hash");
        assertEquals(0, standalone(app).run(StandaloneBuild.Options.DEFAULT, null, args), errors());
        assertEquals("hello BRL 2 " + String.join(",", args), output().strip());
        assertFalse(Files.exists(app.resolve("build/.ingot/run.args")), "the argument file is deleted once the program ends");
    }

    @Test
    void runWithoutAMainClassSaysHowToDeclareIt() throws Exception {
        manifest(app, "name = \"app\"", "", "");
        write(app, "src/main/java/app/Lib.java", Samples.type("app.Lib", ""));
        IngotException e = assertThrows(IngotException.class, () -> standalone(app).run(StandaloneBuild.Options.DEFAULT, null, List.of()));
        assertTrue(e.getMessage().contains("main = \"com.example.Main\""), e.getMessage());
    }

    // package --------------------------------------------------------------------------------------

    @Test
    void packagePrintsItsPathsWithSlashesOnEverySystem() throws Exception {
        // ING-66: Windows relativizes to build\dist\app.jar; the CLI prints build/dist/app.jar everywhere.
        application();
        standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, false);
        assertTrue(output().contains("wrote build/dist/app.jar and 2 libraries in build/dist/lib"), output());
        assertEquals("build/dist/app.jar", StandaloneBuild.shown("build\\dist\\app.jar"));
    }

    @Test
    void packageWritesARunnableThinJarWithLibAndARunnableFatJar() throws Exception {
        application();
        StandaloneBuild.Packaged thin = standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, false);
        assertEquals(app.resolve("build/dist/app.jar"), thin.jar());
        assertEquals(2, thin.libraries(), "money and decimal");
        assertEquals("hello BRL 2 x", java(app, "-jar", thin.jar().toString(), "x"));

        StandaloneBuild.Packaged fat = standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, true);
        assertEquals(app.resolve("build/dist/app-all.jar"), fat.jar());
        List<String> entries = entries(fat.jar());
        assertTrue(entries.containsAll(List.of("app/App.class", "money/Money.class", "decimal/Decimal.class", "greeting.txt")),
                entries.toString());
        Path moved = tmp.resolve("elsewhere.jar");
        Files.copy(fat.jar(), moved);
        assertEquals("hello BRL 2 y", java(tmp, "-jar", moved.toString(), "y"), "a fat jar runs alone");
    }

    /**
     * ING-89: the libraries of a distribution are copies of jars Ingot marks read-only (compiled
     * outputs under {@code INGOT_HOME/build}; the DOS attribute on Windows, which a copy keeps
     * there). The copies are writable, so packaging again replaces {@code build/dist}.
     */
    @Test
    void packagedLibrariesAreWritableAndPackagingAgainReplacesThem() throws Exception {
        application();
        StandaloneBuild.Packaged thin = standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, false);
        List<Path> cached;
        try (Stream<Path> s = Files.walk(tmp.resolve("home/build"))) {
            cached = s.filter(f -> f.toString().endsWith(".jar") && !f.toString().endsWith("-sources.jar")).toList();
        }
        assertFalse(cached.isEmpty(), "the libraries come from the output cache");
        for (Path jar : cached) {
            assertTrue(marked(jar), jar + " is marked read-only in the cache");
        }
        List<Path> libraries;
        try (Stream<Path> s = Files.list(thin.lib())) {
            libraries = s.toList();
        }
        assertEquals(2, libraries.size(), libraries.toString());
        for (Path jar : libraries) {
            assertFalse(marked(jar), jar + " is writable");
        }

        StandaloneBuild.Packaged again = standalone(app).pack(StandaloneBuild.Options.DEFAULT, null, false);

        assertEquals(2, again.libraries());
        assertEquals("hello BRL 2 x", java(app, "-jar", again.jar().toString(), "x"));
    }

    /** Whether {@code file} carries Ingot's mark: the DOS attribute where it stands in for POSIX modes, no write permission elsewhere. */
    private static boolean marked(Path file) throws IOException {
        var views = file.getFileSystem().supportedFileAttributeViews();
        if (views.contains("dos") && !views.contains("posix")) {
            return Boolean.TRUE.equals(Files.getAttribute(file, "dos:readonly", java.nio.file.LinkOption.NOFOLLOW_LINKS));
        }
        return !Files.isWritable(file);
    }

    private static String java(Path dir, String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of(Processes.java().toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertEquals(0, p.waitFor(), text);
        return text;
    }

    // test -----------------------------------------------------------------------------------------

    private void tests(String... classes) throws IOException {
        application();
        manifest(app, "name = \"app\"\nmain = \"app.App\"", moneyDependency("") + "\n\"maven:com.example:decimal\" = \"1.0\"",
                Samples.JUNIT);
        for (String c : classes) {
            write(app, "src/test/java/app/" + c.substring(0, c.indexOf(' ')) + ".java", "package app;\n"
                    + "import org.junit.jupiter.api.Test;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\n"
                    + "class " + c + "\n");
        }
    }

    @Test
    void testRunsJUnitAndReportsPassAndFailInTheExitCode() throws Exception {
        Samples.publishJunit(repo, tmp.resolve("work"));
        tests("MoneyTest { @Test void currency() { assertEquals(\"BRL\", money.Money.currency()); } }",
                "BrokenTest { @Test void scale() { assertEquals(\"9\", decimal.Decimal.scale()); } }");
        assertEquals(1, standalone(app).test(StandaloneBuild.Options.DEFAULT, StandaloneBuild.TestFilter.ALL), output());
        assertTrue(output().contains("2 tests found"), output());
        assertTrue(output().contains("1 tests failed"), output());
        try (Stream<Path> reports = Files.list(app.resolve("build/test-results"))) {
            assertTrue(reports.anyMatch(r -> r.getFileName().toString().endsWith(".xml")), "a JUnit XML report");
        }

        StandaloneBuild.TestFilter money = new StandaloneBuild.TestFilter(List.of("Money*"), List.of(), List.of());
        assertEquals(0, standalone(app).test(StandaloneBuild.Options.DEFAULT, money), output());
        assertTrue(output().contains("1 tests successful"), output());

        StandaloneBuild.TestFilter none = new StandaloneBuild.TestFilter(List.of("Nothing*"), List.of(), List.of());
        assertEquals(1, standalone(app).test(StandaloneBuild.Options.DEFAULT, none));
        assertTrue(errors().contains("no test of app matched the filters"), errors());
    }

    @Test
    void testWithoutTheConsoleLauncherSaysWhichArtifactToAdd() throws Exception {
        repo.artifact("test.junit", "junit", "1").jar(Samples.jar(tmp.resolve("work"), Map.of(), List.of(), Map.of())).publish();
        tests("EmptyTest { }");
        IngotException e = assertThrows(IngotException.class,
                () -> standalone(app).test(StandaloneBuild.Options.DEFAULT, StandaloneBuild.TestFilter.ALL));
        assertTrue(e.getMessage().contains("\"maven:org.junit.platform:junit-platform-console\""), e.getMessage());
    }

    // workspaces -----------------------------------------------------------------------------------

    @Test
    void aWorkspaceBuildsEveryMemberAfterTheMembersItRequires() throws Exception {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        String lib = "example.com/acme/mono/lib";
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\nmembers = [\"lib\", \"cli\"]\n"
                + repositories());
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib", "\"maven:com.example:decimal\" = \"1.0\""));
        mono.file("lib/src/main/java/lib/Lib.java", Samples.type("lib.Lib",
                "public static String text() { return \"lib \" + decimal.Decimal.scale(); }"));
        mono.file("cli/ingot.toml", "[package]\nname = \"cli\"\nmain = \"cli.Main\"\n\n[dependencies]\n\"" + lib
                + "\" = { version = \"1.0.0\", path = \"lib\", git = \"" + mono.url() + "\" }\n" + moneyDependency("") + "\n");
        mono.file("cli/src/main/java/cli/Main.java", Samples.type("cli.Main",
                "public static void main(String[] a) { System.out.println(lib.Lib.text() + \" \" + money.Money.currency()); }"));
        mono.commit("mono");
        Path root = mono.directory();

        StandaloneBuild.Built built = standalone(root).build(StandaloneBuild.Options.DEFAULT);
        assertEquals(List.of(root.resolve("lib/build/libs/lib.jar"), root.resolve("cli/build/libs/cli.jar")), built.jars());
        assertEquals(2, built.compiled());
        assertFalse(Files.exists(root.resolve("build")), "a workspace root without sources builds nothing itself");

        assertEquals(0, standalone(root).run(StandaloneBuild.Options.DEFAULT, "cli", List.of()), errors());
        assertTrue(output().contains("lib 2 BRL"), output());
        assertTrue(errors().contains("lib is up to date") && errors().contains("cli is up to date"), errors());

        mono.file("lib/src/main/java/lib/Lib.java", Samples.type("lib.Lib",
                "public static String text() { return \"lib2 \" + decimal.Decimal.scale(); }"));
        assertEquals(0, standalone(root).run(StandaloneBuild.Options.DEFAULT, null, List.of()), errors());
        assertTrue(output().contains("lib2 2 BRL"), output());
        assertTrue(errors().contains("compiled cli"), "a changed member compiles its dependents again: " + errors());
    }

    @Test
    void memberKindsSelectTheClassPathsToo() throws Exception {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        String prefix = "example.com/acme/mono/";
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\n"
                + "members = [\"api\", \"impl\", \"app\"]\n");
        mono.file("api/ingot.toml", GitFixture.packageManifest("api"));
        mono.file("api/src/main/java/api/Api.java", Samples.type("api.Api", ""));
        mono.file("impl/ingot.toml", GitFixture.packageManifest("impl"));
        mono.file("impl/src/main/java/impl/Impl.java", Samples.type("impl.Impl", ""));
        mono.file("app/ingot.toml", "[package]\nname = \"app\"\nmain = \"app.App\"\n\n[dependencies]\n"
                + "\"" + prefix + "api\" = { version = \"1.0.0\", path = \"api\", git = \"" + mono.url() + "\", kind = \"compile-only\" }\n"
                + "\"" + prefix + "impl\" = { version = \"1.0.0\", path = \"impl\", git = \"" + mono.url() + "\", kind = \"runtime-only\" }\n");
        mono.file("app/src/main/java/app/App.java", Samples.type("app.App", """
                static boolean present(String name) {
                    try { Class.forName(name); return true; } catch (ClassNotFoundException e) { return false; }
                }
                static void compiledAgainst(api.Api api) {
                }
                public static void main(String[] args) {
                    System.out.println("api=" + present("api.Api") + " impl=" + present("impl.Impl"));
                }"""));
        mono.commit("mono");
        assertEquals(0, standalone(mono.directory()).run(StandaloneBuild.Options.DEFAULT, "app", List.of()), errors());
        assertEquals("api=false impl=true", output().strip());

        mono.file("app/src/main/java/app/UsesImpl.java", "package app; class UsesImpl { impl.Impl i; }\n");
        IngotException e = assertThrows(IngotException.class, () -> standalone(mono.directory()).build(StandaloneBuild.Options.DEFAULT));
        assertTrue(e.getMessage().contains("package impl does not exist"), e.getMessage());
    }

    @Test
    void membersInACycleAreAnError() throws Exception {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        String prefix = "example.com/acme/mono/";
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\nmembers = [\"a\", \"b\"]\n");
        mono.file("a/ingot.toml", GitFixture.packageManifest("a", "\"" + prefix + "b\" = { version = \"1.0.0\", path = \"b\", git = \""
                + mono.url() + "\" }"));
        mono.file("b/ingot.toml", GitFixture.packageManifest("b", "\"" + prefix + "a\" = { version = \"1.0.0\", path = \"a\", git = \""
                + mono.url() + "\" }"));
        mono.commit("mono");
        IngotException e = assertThrows(IngotException.class, () -> standalone(mono.directory()).build(StandaloneBuild.Options.DEFAULT));
        assertTrue(e.getMessage().contains("cycle"), e.getMessage());
    }

    @Test
    void classPatternsMatchSimpleOrQualifiedNames() {
        assertTrue("com.acme.MoneyTest".matches(StandaloneBuild.classPattern("Money*")));
        assertFalse("com.acme.BrokenTest".matches(StandaloneBuild.classPattern("Money*")));
        assertTrue("com.acme.MoneyTest".matches(StandaloneBuild.classPattern("com.acme.*Test")));
        assertFalse("org.acme.MoneyTest".matches(StandaloneBuild.classPattern("com.acme.*Test")));
        assertTrue("MoneyTest".matches(StandaloneBuild.classPattern("*Test")));
        assertNotNull(StandaloneBuild.classPattern(""));
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
