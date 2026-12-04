package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.nio.file.attribute.PosixFilePermission;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-16: how a binary without ingot-build (the native image) finds the JVM jars it hands standalone commands to. */
class JvmDelegateTest {
    private static final String USER = System.getProperty("user.name");

    private static final boolean WINDOWS_HOST = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    @TempDir
    Path tmp;

    @Test
    void theJarsAreInLibNextToTheBinaryOrInAnInstalledLibIngot() throws Exception {
        Path archive = tmp.resolve("ingot-0.7.0-macos-arm64");
        Files.createDirectories(archive.resolve("lib"));
        assertEquals(Optional.empty(), JvmDelegate.lib(archive), "a lib/ without ingot-build is not Ingot's");
        Files.writeString(archive.resolve("lib/ingot-build-0.7.0.jar"), "");
        assertEquals(Optional.of(archive.resolve("lib")), JvmDelegate.lib(archive));

        Path prefix = tmp.resolve("prefix");
        Files.createDirectories(prefix.resolve("bin"));
        Files.createDirectories(prefix.resolve("lib/ingot"));
        Files.writeString(prefix.resolve("lib/ingot/ingot-build-0.7.0.jar"), "");
        assertEquals(Optional.of(prefix.resolve("lib/ingot")), JvmDelegate.lib(prefix.resolve("bin")));
    }

    @Test
    void withoutTheJarsTheErrorSaysWhereTheyAreExpected() {
        IngotException e = assertThrows(IngotException.class, () -> new JvmDelegate(Map.of()).run(tmp, List.of("build")));
        assertTrue(e.getMessage().contains("lib/ or ../lib/ingot"), e.getMessage());
    }

    @Test
    void aDelegatedJvmNeverDelegatesAgain() {
        IngotException e = assertThrows(IngotException.class,
                () -> new JvmDelegate(Map.of(), false, true).run(tmp, List.of("build")));
        assertTrue(e.getMessage().contains("needs ingot-build"), e.getMessage());
    }

    // ING-66: the JDK on Windows ------------------------------------------------------------------

    @Test
    void theJdkIsJavaHomeThenPathAndJavaExeOnWindows() throws Exception {
        Path home = jdk(tmp.resolve("home"), "java");
        Path onPath = jdk(tmp.resolve("path"), "java");
        if (!WINDOWS_HOST) {
            assertEquals(home.resolve("bin/java"), JvmDelegate.java(Map.of("JAVA_HOME", home.toString(), "PATH", onPath + "/bin"), false));
            assertEquals(onPath.resolve("bin/java"), JvmDelegate.java(Map.of("PATH", "relative/bin:" + onPath + "/bin"), false),
                    "a relative PATH entry depends on the directory Ingot runs in, so it is skipped");
        }

        Path windowsHome = jdk(tmp.resolve("windows home"), "java.exe");
        Path windowsPath = jdk(tmp.resolve("windows path"), "java.exe");
        assertEquals(windowsHome.resolve("bin/java.exe"), JvmDelegate.java(Map.of("Java_Home", windowsHome.toString()), true),
                "Windows variable names ignore case");
        assertEquals(windowsPath.resolve("bin/java.exe"),
                JvmDelegate.java(Map.of("Path", "C;\"" + windowsPath.resolve("bin") + "\";" + home.resolve("bin")), true),
                "Windows spells it Path, separates entries with ; and may quote one");
        assertThrows(IngotException.class, () -> JvmDelegate.java(Map.of("PATH", home.resolve("bin").toString()), true),
                "a java without .exe is not a Windows launcher");
        IngotException e = assertThrows(IngotException.class, () -> JvmDelegate.java(Map.of(), WINDOWS_HOST));
        assertTrue(e.getMessage().contains("JAVA_HOME"), e.getMessage());
    }

    @Test
    void theClassPathWildcardIsAStringNeverAPath() {
        // Path.of("*") throws on Windows; the launcher expands the wildcard itself.
        assertEquals("C:\\Program Files\\ingot\\lib\\*", JvmDelegate.wildcardClassPath("C:\\Program Files\\ingot\\lib", '\\'));
        assertEquals("C:\\ingot\\lib\\*", JvmDelegate.wildcardClassPath("C:\\ingot\\lib\\", '\\'));
        assertEquals("/opt/ingot/lib/*", JvmDelegate.wildcardClassPath("/opt/ingot/lib", '/'));
    }

    @Test
    void variableNamesIgnoreCaseOnlyOnWindows() {
        assertEquals("x", JvmDelegate.variable(Map.of("Path", "x"), "PATH", true));
        assertNull(JvmDelegate.variable(Map.of("Path", "x"), "PATH", false));
        assertEquals("exact", JvmDelegate.variable(Map.of("PATH", "exact", "path", "other"), "PATH", true));
    }

    private static Path jdk(Path home, String launcher) throws Exception {
        Path java = Files.createDirectories(home.resolve("bin")).resolve(launcher);
        Files.writeString(java, "");
        if (!WINDOWS_HOST) {
            Files.setPosixFilePermissions(java, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
        }
        return home;
    }

    // ING-66: the arguments reach the JVM unchanged ------------------------------------------------

    @Test
    void argumentsRoundTripThroughTheArgumentsFileWhichIsReadOnce() throws Exception {
        List<String> args = List.of("-C", "C:\\Users\\Jos\u00e9 Silva\\app\\", "run", "--", "say \"hi\"", "", "a\\\"b", "line\nbreak",
                "%PATH%", "^&|<>", "\u4e2d\u6587");
        assertEquals(args, JvmDelegate.decode(JvmDelegate.encode(args)));

        Path file = Files.write(tmp.resolve(JvmDelegate.ARGS_PREFIX + "1.bin"), JvmDelegate.encode(args));
        assertArrayEquals(args.toArray(String[]::new), JvmDelegate.delegatedArgs(file.toString(), tmp, USER));
        assertFalse(Files.exists(file), "the file is deleted once read, so nothing can replay it");
        assertThrows(IngotException.class, () -> JvmDelegate.delegatedArgs(file.toString(), tmp, USER));
        assertNull(JvmDelegate.delegatedArgs(null, tmp, USER), "a JVM that was not delegated reads no file");
    }

    @Test
    void onlyAnIngotArgumentsFileInTheTemporaryDirectoryIsRead() throws Exception {
        List<String> args = List.of("build");
        Path other = Files.write(tmp.resolve("notes.bin"), JvmDelegate.encode(args));
        assertThrows(IngotException.class, () -> JvmDelegate.delegatedArgs(other.toString(), tmp, USER));
        assertTrue(Files.exists(other), "a file that is not Ingot's is never deleted");

        Path elsewhere = Files.createDirectories(tmp.resolve("elsewhere"));
        Path misplaced = Files.write(elsewhere.resolve(JvmDelegate.ARGS_PREFIX + "2.bin"), JvmDelegate.encode(args));
        assertThrows(IngotException.class, () -> JvmDelegate.delegatedArgs(misplaced.toString(), tmp, USER));

        if (!WINDOWS_HOST) {
            Path foreign = Files.write(tmp.resolve(JvmDelegate.ARGS_PREFIX + "3.bin"), JvmDelegate.encode(args));
            IngotException e = assertThrows(IngotException.class, () -> JvmDelegate.delegatedArgs(foreign.toString(), tmp, "someone-else"));
            assertTrue(e.getMessage().contains("another user"), e.getMessage());
        }
        assertTrue(JvmDelegate.ownedBy("alice", "alice"));
        assertFalse(JvmDelegate.ownedBy("Alice", "alice"));
    }

    @Test
    void theDelegatedJvmGetsItsArgumentsFileAsAPropertySoItsChildrenNeverSeeIt() {
        Path args = tmp.resolve(JvmDelegate.ARGS_PREFIX + "4.bin");
        ProcessBuilder pb = JvmDelegate.command(tmp.resolve("java"), tmp.resolve("lib"), args);
        assertTrue(pb.command().contains("-D" + JvmDelegate.ARGS + "=" + args), pb.command().toString());
        assertEquals(Main.class.getName(), pb.command().getLast(), "no argument of the command is on the command line");
        assertTrue(pb.environment().keySet().stream().noneMatch(k -> k.startsWith("INGOT_DELEGATED")), pb.environment().keySet().toString());
    }

    @Test
    void aBrokenArgumentsFileIsAnErrorNotOtherArguments() throws Exception {
        assertThrows(IngotException.class, () -> JvmDelegate.decode("build".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IngotException.class, () -> JvmDelegate.encode(List.of("a\0b")));
        IngotException e = assertThrows(IngotException.class,
                () -> JvmDelegate.delegatedArgs(tmp.resolve(JvmDelegate.ARGS_PREFIX + "missing").toString(), tmp, USER));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
    }

    // ING-66: nothing the JVM started outlives it ----------------------------------------------------

    @Test
    void stoppingAJvmEndsTheProcessesItStarted() throws Exception {
        Process parent = new ProcessBuilder(javaOfThisJvm(), "-cp", System.getProperty("java.class.path"), Parent.class.getName())
                .redirectErrorStream(true).start();
        long childPid;
        try (BufferedReader out = new BufferedReader(new InputStreamReader(parent.getInputStream(), StandardCharsets.UTF_8))) {
            childPid = Long.parseLong(out.readLine().strip());
        }
        ProcessHandle child = ProcessHandle.of(childPid).orElseThrow();
        assertTrue(child.isAlive());

        JvmDelegate.stop(parent.toHandle(), 100);

        assertTrue(parent.toHandle().onExit().get(30, java.util.concurrent.TimeUnit.SECONDS) != null);
        child.onExit().get(30, java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(child.isAlive(), "the grandchild of the stopped process is gone too");
    }

    private static String javaOfThisJvm() {
        return ProcessHandle.current().info().command().orElseThrow();
    }

    /** Starts a child JVM that sleeps, prints its process id and sleeps itself. */
    public static final class Parent {
        public static void main(String[] args) throws Exception {
            Process child = new ProcessBuilder(javaOfThisJvm(), "-cp", System.getProperty("java.class.path"), Sleeper.class.getName())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            System.out.println(child.pid());
            System.out.flush();
            Thread.sleep(Duration.ofMinutes(5));
        }
    }

    /** Sleeps; never ends by itself within a test run. */
    public static final class Sleeper {
        public static void main(String[] args) throws Exception {
            Thread.sleep(Duration.ofMinutes(5));
        }
    }
}
