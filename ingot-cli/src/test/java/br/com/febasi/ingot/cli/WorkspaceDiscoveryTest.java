package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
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

/**
 * ING-45 (ADR-0016 amendment, item 2): a command run in a workspace member's directory finds
 * the workspace root above it and works on the root's {@code ingot.lock}, unless
 * {@code --no-workspace} asks for the member as a project of its own.
 */
class WorkspaceDiscoveryTest {
    private static final String MONO = "example.com/acme/mono";
    private static final String DECIMAL = "example.com/acme/decimal";

    @TempDir
    Path tmp;

    private Path root;
    private Path lib;
    private GitFixture decimal;

    private record Run(int code, String out, String err) {}

    private Run run(Path cwd, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Main main = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString(), "INGOT_MAVEN_REPO", tmp.resolve("m2").toString()), cwd);
        int code = main.run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void workspace() throws Exception {
        decimal = GitFixture.create(tmp.resolve("repos/decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java", "package com.acme.decimal;\npublic final class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v1.0.0");

        root = tmp.resolve("mono");
        lib = root.resolve("libs/lib");
        Files.createDirectories(lib.resolve("src/main/java/com/acme/lib"));
        Files.writeString(root.resolve("ingot.toml"),
                "[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"" + MONO + "\"\nmembers = [\"libs/lib\", \"app\"]\n");
        // Both members have a main class, so `run` must know which one it was run in.
        Files.writeString(lib.resolve("ingot.toml"), "[package]\nname = \"lib\"\nmain = \"com.acme.lib.Lib\"\n\n[dependencies]\n"
                + "\"" + DECIMAL + "\" = { version = \"1.0.0\", git = \"" + decimal.url() + "\" }\n");
        Files.writeString(lib.resolve("src/main/java/com/acme/lib/Lib.java"),
                "package com.acme.lib;\npublic class Lib { public static void main(String[] a) { System.out.println(\"lib\"); } }\n");
        Path app = root.resolve("app");
        Files.createDirectories(app.resolve("src/main/java/app"));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\nmain = \"app.App\"\n\n[dependencies]\n"
                + "\"" + MONO + "/libs/lib\" = { version = \"1.0.0\", path = \"libs/lib\" }\n");
        Files.writeString(app.resolve("src/main/java/app/App.java"),
                "package app;\npublic class App { public static void main(String[] a) { System.out.println(new com.acme.lib.Lib() != null); } }\n");
    }

    @Test
    void aCommandInAMemberWorksOnTheRootLockAndSaysSo() {
        Run r = run(lib, "lock");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.err().contains("note: " + lib + " is the member libs/lib of the workspace in " + root
                + "; using its ingot.lock (--no-workspace treats libs/lib as a project of its own)"), r.err());
        assertTrue(Files.isRegularFile(root.resolve(Lockfile.FILE_NAME)), "the root's lock is written");
        assertFalse(Files.exists(lib.resolve(Lockfile.FILE_NAME)), "the member has no lock of its own");
        assertTrue(Lockfile.read(root).orElseThrow().find(DECIMAL).isPresent());

        Run locked = run(lib, "lock", "--locked");
        assertEquals(0, locked.code(), locked.err());
        assertTrue(locked.out().contains("ingot.lock is up to date"), locked.out());
    }

    @Test
    void dashCIntoAMemberIsTheSame() {
        Run r = run(root, "-C", "libs/lib", "lock");
        assertEquals(0, r.code(), r.err());
        assertTrue(Files.isRegularFile(root.resolve(Lockfile.FILE_NAME)));
        assertFalse(Files.exists(lib.resolve(Lockfile.FILE_NAME)));
    }

    @Test
    void noWorkspaceTreatsTheMemberAsItsOwnProject() {
        Run r = run(lib, "--no-workspace", "lock");
        assertEquals(0, r.code(), r.err());
        assertFalse(r.err().contains("note:"), r.err());
        assertTrue(Files.isRegularFile(lib.resolve(Lockfile.FILE_NAME)), "the member's own lock");
        assertFalse(Files.exists(root.resolve(Lockfile.FILE_NAME)));

        Run after = run(lib, "lock", "--no-workspace");
        assertEquals(0, after.code(), after.err());
        assertTrue(after.out().contains("ingot.lock is up to date"), after.out());
    }

    @Test
    void aDirectoryTheWorkspaceDoesNotListIsItsOwnProject() throws Exception {
        Path other = root.resolve("tools");
        Files.createDirectories(other);
        Files.writeString(other.resolve("ingot.toml"), GitFixture.packageManifest("tools"));
        Run r = run(other, "lock");
        assertEquals(0, r.code(), r.err());
        assertFalse(r.err().contains("note:"), r.err());
        assertTrue(Files.isRegularFile(other.resolve(Lockfile.FILE_NAME)));
        assertFalse(Files.exists(root.resolve(Lockfile.FILE_NAME)));
    }

    @Test
    void theRootItselfAndInitAreNotRedirected() throws Exception {
        Run r = run(root, "lock");
        assertEquals(0, r.code(), r.err());
        assertFalse(r.err().contains("note:"), r.err());

        Run init = run(lib, "init");
        assertEquals(1, init.code(), init.err());
        assertEquals("error: " + lib.resolve("ingot.toml") + " already exists\n", init.err(),
                "init works where it is run, even in a member");
    }

    @Test
    void ideSyncInAMemberWritesTheWorkspaceFilesAtTheRoot() {
        Run r = run(lib, "ide", "sync", "--idea");
        assertEquals(0, r.code(), r.err());
        assertTrue(Files.isRegularFile(root.resolve(".idea/modules.xml")), r.out());
        assertFalse(Files.exists(lib.resolve(".idea")));
    }

    @Test
    void runInAMemberRunsThatMember() {
        Run r = run(root.resolve("app"), "run");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().contains("true"), r.out());
        Run other = run(lib, "run");
        assertEquals(0, other.code(), other.err());
        assertTrue(other.out().contains("lib"), other.out());
    }

    @Test
    void helpNamesTheOption() {
        Run r = run(lib, "--help", "--no-workspace");
        assertEquals(0, r.code());
        assertTrue(r.out().contains("--no-workspace"), r.out());
    }
}
