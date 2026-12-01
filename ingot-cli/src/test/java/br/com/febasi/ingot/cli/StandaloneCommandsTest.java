package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-16 through the command line: {@code ingot build}, {@code run}, {@code package} and {@code test}, with their exit codes. */
class StandaloneCommandsTest {
    @TempDir
    Path tmp;

    private Path app;

    private record Run(int code, String out, String err) {}

    private Run run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Main main = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), app);
        int code = main.run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void project() throws Exception {
        GitFixture greeting = GitFixture.create(tmp.resolve("greeting"));
        greeting.manifest(GitFixture.packageManifest("greeting"));
        greeting.file("src/main/java/greeting/Greeting.java",
                "package greeting; public class Greeting { public static String hello() { return \"hello\"; } }\n");
        greeting.commit("greeting");
        greeting.tag("v1.0.0");
        app = tmp.resolve("app");
        Files.createDirectories(app.resolve("src/main/java/app"));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\nmain = \"app.App\"\n\n[dependencies]\n"
                + "\"example.com/acme/greeting\" = { version = \"1.0.0\", git = \"" + greeting.url() + "\" }\n");
        Files.writeString(app.resolve("src/main/java/app/App.java"), """
                package app;
                public class App {
                    public static void main(String[] args) {
                        System.out.println(greeting.Greeting.hello() + " " + String.join(" ", args));
                        System.exit(args.length);
                    }
                }
                """);
    }

    @Test
    void buildThenANoOpBuild() {
        Run first = run("build");
        assertEquals(0, first.code(), first.err());
        assertTrue(first.out().contains("compiled app (1 source)"), first.out());
        assertTrue(Files.isRegularFile(app.resolve("build/libs/app.jar")));
        Run again = run("build", "--locked");
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().contains("app is up to date"), again.out());
    }

    @Test
    void runPassesArgumentsAndReturnsTheProgramsExitCode() {
        Run r = run("run", "--", "a", "b");
        assertEquals(2, r.code(), r.err());
        assertTrue(r.out().contains("hello a b"), r.out());
    }

    @Test
    void packageWritesTheJarAndItsLibraries() {
        Run r = run("package");
        assertEquals(0, r.code(), r.err());
        assertTrue(Files.isRegularFile(app.resolve("build/dist/app.jar")));
        assertTrue(Files.isRegularFile(app.resolve("build/dist/lib/greeting-1.0.0.jar")), r.out());
    }

    /** ING-44 (docs/build-customization.md): the fat jar is the input of a separate shading, ProGuard or signing step. */
    @Test
    void packageFatWritesOneJarThatRunsWithJavaJarAnywhere() throws Exception {
        Run r = run("package", "--fat");
        assertEquals(0, r.code(), r.err());
        Path moved = Files.copy(app.resolve("build/dist/app-all.jar"), tmp.resolve("elsewhere.jar"));

        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", moved.toString(), "x")
                .directory(tmp.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();

        assertEquals(1, p.waitFor(), output);
        assertEquals("hello x", output, "the git package's classes are inside the jar");
    }

    @Test
    void aCompileErrorExitsWithOne() throws Exception {
        Files.writeString(app.resolve("src/main/java/app/Broken.java"), "package app; class Broken { int x = ; }\n");
        Run r = run("build");
        assertEquals(1, r.code());
        assertTrue(r.err().contains("Broken.java:1: error"), r.err());
    }

    @Test
    void testWithoutTestsSucceeds() {
        Run r = run("test");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().contains("no tests"), r.out());
    }

    @Test
    void usageErrorsExitWithTwo() {
        assertEquals(2, run("build", "--fat").code());
        assertEquals(2, run("build", "--tests", "X").code());
        assertEquals(2, run("package", "--", "x").code());
        assertEquals(2, run("run", "--member").code());
    }
}
