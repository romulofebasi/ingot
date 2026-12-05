package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-57: on macOS the git on PATH is usually {@code /usr/bin/git}, a shim that runs
 * {@code xcrun} on every call. Ingot runs the git the shim would run, and only that one: any
 * doubt keeps the git on PATH. The machine is faked: a shim, a PATH, {@code xcrun} and
 * {@code xcode-select} are scripts in a temporary directory, and file owners come from a map,
 * so every rule runs on any POSIX system.
 */
@DisabledOnOs(OS.WINDOWS)
class GitExecutableTest {
    private static final String MAC = "Mac OS X";

    @TempDir
    Path tmp;

    private Path shim;
    private Path pathDir;
    private Path developer;
    private Path commandLineTools;
    private Path candidate;
    private Path xcrun;
    private Path xcodeSelect;
    private Path xcrunRan;
    private final Map<Path, String> owners = new HashMap<>();
    private Duration timeout = Duration.ofSeconds(5);

    @BeforeEach
    void macWithTheShimOnPath() throws IOException {
        shim = script(tmp.resolve("usr/bin/git"), "echo shim");
        pathDir = Files.createDirectories(tmp.resolve("path"));
        Files.createSymbolicLink(pathDir.resolve("git"), shim);
        developer = tmp.resolve("Xcode.app/Contents/Developer");
        candidate = script(developer.resolve("usr/bin/git"), "echo real");
        commandLineTools = tmp.resolve("CommandLineTools");
        xcrunRan = tmp.resolve("xcrun-ran");
        xcrun = script(tmp.resolve("tools/xcrun"), "touch '" + xcrunRan + "'\nprintf '%s\\n' '" + candidate + "'");
        xcodeSelect = script(tmp.resolve("tools/xcode-select"), "printf '%s\\n' '" + developer + "'");
    }

    @Test
    void runsTheGitOfTheActiveDeveloperDirectoryBehindTheShim() throws IOException {
        String chosen = choose(env());

        assertEquals(candidate.toRealPath().toString(), chosen);
        assertEquals("real", new GitRunner(chosen).check(null, List.of()).out().strip());
    }

    @Test
    void acceptsTheCommandLineTools() throws IOException {
        candidate = script(commandLineTools.resolve("usr/bin/git"), "echo clt");
        xcrun("printf '%s\\n' '" + candidate + "'");

        assertEquals(candidate.toRealPath().toString(), choose(env()));
    }

    /** An Xcode copied by hand belongs to the user who copied it; the shim runs it too. */
    @Test
    void acceptsADeveloperDirectoryThatBelongsToTheUser() throws IOException {
        ownDeveloperDirectory("me");

        assertEquals(candidate.toRealPath().toString(), choose(env()));
    }

    /** On a machine with several admins, another one could copy an Xcode of their own into /Applications. */
    @Test
    void refusesADeveloperDirectoryOfAnotherUser() throws IOException {
        ownDeveloperDirectory("dev");

        assertEquals("git", choose(env()));
    }

    @Test
    void aChosenGitThatDisappearsFallsBackToPath() throws IOException {
        GitRunner runner = new GitRunner(new GitExecutable.Cache(() -> host(MAC, env()), () -> List.of("same")));
        assertEquals("real", runner.check(null, List.of("--version")).out().strip());

        Files.delete(candidate);

        assertTrue(runner.check(null, List.of("--version")).out().startsWith("git version"));
    }

    @Test
    void aChosenGitThatMovedIsChosenAgain() throws IOException {
        GitRunner runner = new GitRunner(new GitExecutable.Cache(() -> host(MAC, env()), () -> List.of("same")));
        assertEquals("real", runner.check(null, List.of("--version")).out().strip());

        Files.delete(candidate);
        Path moved = script(developer.resolve("usr/bin/git-moved"), "echo moved");
        xcrun("printf '%s\\n' '" + moved + "'");

        assertEquals("moved", runner.check(null, List.of("--version")).out().strip());
    }

    /** Chosen again, the same file passes every check; it still cannot start, so PATH is kept. */
    @Test
    void aChosenGitThatStillCannotStartIsDropped() throws IOException {
        GitExecutable.Cache cache = new GitExecutable.Cache(() -> host(MAC, env()), () -> List.of("same"));
        String chosen = cache.get();
        assertEquals(candidate.toRealPath().toString(), chosen);

        assertEquals("git", cache.failed(chosen));
        assertEquals("git", cache.get());
        assertEquals(null, cache.failed("git"));
    }

    @Test
    void aChangedKeyChoosesAgain() throws IOException {
        AtomicReference<String> key = new AtomicReference<>("a");
        GitExecutable.Cache cache = new GitExecutable.Cache(() -> host(MAC, env()), () -> List.of(key.get()));
        cache.get();
        Files.delete(xcrunRan);

        cache.get();
        assertFalse(Files.exists(xcrunRan), "the same key reuses the choice");
        key.set("b");
        cache.get();
        assertTrue(Files.exists(xcrunRan), "a new key chooses again");
    }

    @Test
    void aRunnerSaysWhichGitItStartsAndWhy() throws IOException {
        GitRunner shimmed = new GitRunner(new GitExecutable.Cache(() -> host(MAC, env()), () -> List.of("same")));
        assertEquals(new GitRunner.Executable(candidate.toRealPath().toString(), "the git the shim runs"), shimmed.executable());
        Map<String, String> refused = env();
        refused.put("INGOT_GIT", "relative/git");
        GitRunner overridden = new GitRunner(new GitExecutable.Cache(() -> host(MAC, refused), () -> List.of("same")));
        assertThrows(IngotException.class, overridden::executable, "an INGOT_GIT Ingot refuses is reported, not run");
        assertEquals(new GitRunner.Executable("/opt/git", "given to this runner"), new GitRunner("/opt/git").executable());
    }

    @Test
    void onWindowsTheOverrideMustBeAnExe() throws IOException {
        for (String name : List.of("git.exe", "GIT.EXE")) {
            Path exe = script(tmp.resolve("win-" + name + "/" + name), "echo exe");
            Map<String, String> env = env();
            env.put("INGOT_GIT", exe.toString());
            assertEquals(exe.toRealPath().toString(), GitExecutable.choose(host("Windows 11", env)).executable());
        }
        for (String name : List.of("git.cmd", "git.bat", "git.BAT", "git", "git.ps1", "git.com", "git.exe.cmd")) {
            Path other = script(tmp.resolve("win-" + name + "/" + name), "echo other");
            Map<String, String> env = env();
            env.put("INGOT_GIT", other.toString());
            IngotException e = assertThrows(IngotException.class, () -> GitExecutable.choose(host("Windows 11", env)), name);
            assertTrue(e.getMessage().contains(".exe"), e.getMessage());
        }
    }

    @Test
    void anInterruptKillsWhatXcrunStarted() throws Exception {
        Path pid = tmp.resolve("child.pid");
        xcrun("sleep 30 &\necho $! > '" + pid + "'\nwait");
        Thread chooser = br.com.febasi.ingot.parallel.Threads.start(() -> GitExecutable.choose(host(MAC, env())));
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while ((!Files.exists(pid) || Files.readString(pid).isBlank()) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        ProcessHandle child = ProcessHandle.of(Long.parseLong(Files.readString(pid).strip())).orElseThrow();
        try {
            chooser.interrupt();
            chooser.join(10_000);
            child.onExit().completeOnTimeout(child, 5, TimeUnit.SECONDS).join();

            assertFalse(child.isAlive(), "the child of xcrun outlived the interrupted choice");
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void keepsPathOffMacOs() {
        assertEquals("git", GitExecutable.choose(host("Linux", env())).executable());
        assertFalse(Files.exists(xcrunRan));
    }

    @Test
    void keepsAGitOnPathThatIsNotTheShim() throws IOException {
        Path brew = script(tmp.resolve("brew/bin/git"), "echo brew");

        assertEquals("git", choose(env(brew.getParent() + ":" + pathDir)));
        assertFalse(Files.exists(xcrunRan), "xcrun must not run for a git the user chose");
    }

    @Test
    void keepsPathWhenARelativeEntryComesFirst() {
        assertEquals("git", choose(env("bin:" + pathDir)));
        assertEquals("git", choose(env(":" + pathDir)));
        assertFalse(Files.exists(xcrunRan));
    }

    @Test
    void keepsPathWithoutAGitOnIt() throws IOException {
        assertEquals("git", choose(env(Files.createDirectories(tmp.resolve("empty")).toString())));
    }

    @Test
    void refusesAWorldWritableGit() throws IOException {
        Files.setPosixFilePermissions(candidate, PosixFilePermissions.fromString("rwxr-xrwx"));

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesAGroupWritableGit() throws IOException {
        Files.setPosixFilePermissions(candidate, PosixFilePermissions.fromString("rwxrwxr-x"));

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesAWritableDirectoryOnTheWay() throws IOException {
        Files.setPosixFilePermissions(candidate.getParent(), PosixFilePermissions.fromString("rwxr-xrwx"));

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesAGitOfAnotherOwner() throws IOException {
        owners.put(candidate.toRealPath(), "mallory");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesADirectoryOnTheWayOfAnotherOwner() throws IOException {
        owners.put(candidate.getParent().toRealPath(), "mallory");

        assertEquals("git", choose(env()));
    }

    /** The relative path leads to the right file from the test's working directory, and is still refused. */
    @Test
    void refusesARelativePath() throws IOException {
        Path relative = Path.of("").toAbsolutePath().relativize(candidate.toRealPath());
        assertTrue(Files.isExecutable(relative));
        xcrun("printf '%s\\n' '" + relative + "'");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesAMissingGit() throws IOException {
        xcrun("printf '%s\\n' '" + developer.resolve("usr/bin/git-missing") + "'");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesADirectory() throws IOException {
        xcrun("printf '%s\\n' '" + developer.resolve("usr/bin") + "'");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesAGitThatIsNotExecutable() throws IOException {
        Files.setPosixFilePermissions(candidate, PosixFilePermissions.fromString("rw-r--r--"));

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesAGitOutsideTheDeveloperDirectory() throws IOException {
        Path elsewhere = script(tmp.resolve("elsewhere/git"), "echo elsewhere");
        xcrun("printf '%s\\n' '" + elsewhere + "'");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesALinkThatLeavesTheDeveloperDirectory() throws IOException {
        Path elsewhere = script(tmp.resolve("elsewhere/git"), "echo elsewhere");
        Path link = developer.resolve("usr/bin/git-link");
        Files.createSymbolicLink(link, elsewhere);
        xcrun("printf '%s\\n' '" + link + "'");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesWhenXcrunFails() throws IOException {
        xcrun("printf '%s\\n' '" + candidate + "'\nexit 1");

        assertEquals("git", choose(env()));
    }

    @Test
    void refusesWhenXcrunHangs() throws IOException {
        xcrun("sleep 20\nprintf '%s\\n' '" + candidate + "'");
        timeout = Duration.ofMillis(300);
        long start = System.nanoTime();

        assertEquals("git", choose(env()));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(10)) < 0);
    }

    @Test
    void refusesWhenTheDeveloperDirectoryIsUnknown() throws IOException {
        script(xcodeSelect, "exit 2");

        assertEquals("git", choose(env()));
    }

    @Test
    void theOptOutKeepsPath() {
        Map<String, String> env = env();
        env.put("INGOT_GIT", "path");

        assertEquals("git", choose(env));
        assertFalse(Files.exists(xcrunRan));
    }

    @Test
    void theOverrideRunsTheGitTheUserNamed() throws IOException {
        Path mine = script(tmp.resolve("home/bin/git"), "echo mine");
        owners.put(mine.toRealPath(), "me");
        Map<String, String> env = env();
        env.put("INGOT_GIT", mine.toString());

        assertEquals(mine.toRealPath().toString(), GitExecutable.choose(host("Linux", env)).executable());
        assertEquals(mine.toRealPath().toString(), choose(env));
        assertFalse(Files.exists(xcrunRan));
    }

    @Test
    void theOverrideAcceptsAGitOwnedByRoot() throws IOException {
        Path system = script(tmp.resolve("opt/bin/git"), "echo opt");
        Map<String, String> env = env();
        env.put("INGOT_GIT", system.toString());

        assertEquals(system.toRealPath().toString(), choose(env));
    }

    @Test
    void theOverrideRefusesWhatItCannotTrust() throws IOException {
        Path other = script(tmp.resolve("other/git"), "echo other");
        owners.put(other.toRealPath(), "mallory");
        Path writable = script(tmp.resolve("writable/git"), "echo writable");
        Files.setPosixFilePermissions(writable, PosixFilePermissions.fromString("rwxrwxrwx"));
        Path writableDir = script(tmp.resolve("open/git"), "echo open");
        Files.setPosixFilePermissions(writableDir.getParent(), PosixFilePermissions.fromString("rwxrwxrwx"));
        Path notExecutable = script(tmp.resolve("plain/git"), "echo plain");
        Files.setPosixFilePermissions(notExecutable, PosixFilePermissions.fromString("rw-r--r--"));
        // Leads to a trusted git from the working directory, and is still refused: it is relative.
        Path relative = Path.of("").toAbsolutePath().relativize(candidate.toRealPath());

        for (String value : List.of("git", relative.toString(), other.toString(), writable.toString(),
                writableDir.toString(), notExecutable.toString(), tmp.resolve("missing/git").toString(), tmp.toString())) {
            Map<String, String> env = env();
            env.put("INGOT_GIT", value);
            IngotException e = assertThrows(IngotException.class, () -> choose(env), value);
            assertTrue(e.getMessage().contains("INGOT_GIT"), e.getMessage());
        }
    }

    /** On a Mac with the developer tools, the chosen git is a working git. */
    @Test
    @EnabledOnOs(OS.MAC)
    void theSystemChoiceRunsOnThisMac() {
        GitExecutable.Choice choice = GitExecutable.choose(GitExecutable.Host.system());

        String version = new GitRunner(choice.executable()).check(null, List.of("--version")).out();
        assertTrue(version.startsWith("git version"), version);
        assumeTrue(System.getenv("INGOT_GIT") == null && Files.exists(Path.of("/usr/bin/xcrun")));
        Path onPath = GitExecutable.firstOnPath(System.getenv("PATH"));
        assumeTrue(onPath != null && onPath.equals(Path.of("/usr/bin/git")), "the git on PATH is not the shim");
        assertNotEquals("git", choice.executable(), choice.reason());
    }

    private String choose(Map<String, String> env) {
        return GitExecutable.choose(host(MAC, env)).executable();
    }

    private GitExecutable.Host host(String os, Map<String, String> env) {
        return new GitExecutable.Host(os, env, shim, xcrun, xcodeSelect, commandLineTools,
                p -> owners.getOrDefault(p, "root"), "me", timeout);
    }

    private Map<String, String> env() {
        return env(pathDir + ":/usr/bin:/bin");
    }

    private static Map<String, String> env(String path) {
        Map<String, String> env = new HashMap<>();
        env.put("PATH", path);
        return env;
    }

    private void ownDeveloperDirectory(String owner) throws IOException {
        for (Path p = candidate; !p.equals(developer.getParent()); p = p.getParent()) {
            owners.put(p.toRealPath(), owner);
        }
    }

    private void xcrun(String body) throws IOException {
        script(xcrun, "touch '" + xcrunRan + "'\n" + body);
    }

    private static Path script(Path file, String body) throws IOException {
        Files.createDirectories(file.getParent());
        for (Path dir = file.getParent(); dir != null && Files.isWritable(dir) && !dir.toString().equals("/"); dir = dir.getParent()) {
            if (dir.getFileName() != null && dir.getFileName().toString().startsWith("junit")) {
                break;
            }
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        Files.writeString(file, "#!/bin/sh\n" + body + "\n", StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }
}
