package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-30: a materialized tree is hashed once and recorded; warm commands trust the record. */
class VerifyOnceTest {
    private static final boolean POSIX = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String NESTED = "src/main/java/com/acme/Decimal.java";

    @TempDir
    Path tmp;

    private Path app;
    private Path home;
    private CountingGit git;

    @BeforeEach
    void graph() throws Exception {
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file(NESTED, "package com.acme; public class Decimal {}\n");
        decimal.file("NOTES.md", "notes\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.1");

        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }",
                "\"maven:org.slf4j:slf4j-api\" = \"2.0.16\""));
        money.commit("money");
        money.tag("v1.4.0");

        app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
        workspace().lock(false, true);
        git.reset();
    }

    /** A new workspace and source per call, as a new process would have. */
    private Workspace workspace() {
        return new Workspace(app, source());
    }

    private Workspace verifying() {
        return new Workspace(app, source().verifying());
    }

    private GitSource source() {
        return new GitSource(home, git.runner(), w -> {});
    }

    private Path tree(String name) throws IOException {
        try (Stream<Path> dirs = Files.list(home.resolve("src/example.com/acme"))) {
            return dirs.filter(d -> d.getFileName().toString().startsWith(name + "@")).findFirst().orElseThrow();
        }
    }

    private List<Path> records() throws IOException {
        try (Stream<Path> files = Files.list(home.resolve("verified"))) {
            return files.filter(f -> !f.getFileName().toString().startsWith(".")).sorted().toList();
        }
    }

    /** Lock, lock --locked, fetch, model and model --no-fetch, each as a new process. */
    private void warmCommands() {
        assertTrue(workspace().lock(false, true).offline());
        assertTrue(workspace().lock(true, true).offline());
        assertEquals(2, workspace().fetch().size());
        assertEquals("ingot.model/1", workspace().model(true).get("schema"));
        workspace().model(false);
    }

    @Test
    void warmCommandsRunNoGitProcessAtAll() {
        warmCommands();
        assertEquals(List.of(), git.calls(), "every tree is answered by its verification record");
    }

    @Test
    void theWarmPathGivesTheSameBuildListTreesAndModelAsAFullVerification() {
        Workspace.LockResult warm = workspace().lock(true, true);
        Workspace.LockResult full = verifying().lock(true, true);
        assertEquals(full.resolution().packages(), warm.resolution().packages());
        assertEquals(full.sources(), warm.sources());
        Map<String, Object> model = workspace().model(true);
        assertEquals(verifying().model(true), model);
        assertEquals(verifying().model(false), workspace().model(false));
    }

    @Test
    void warmCommandsDoNotReadPackageFiles() throws Exception {
        assumeTrue(POSIX, "the test makes files unreadable through POSIX modes, which Windows does not have");
        Path file = tree("decimal").resolve(NESTED);
        Path manifest = tree("decimal").resolve("ingot.toml");
        assertTrue(file.toFile().setReadable(false, false));
        assertTrue(manifest.toFile().setReadable(false, false));
        try {
            assumeFalse(Files.isReadable(file), "the test user can read every file (root)");
            warmCommands();
            assertEquals(List.of(), git.calls());

            IngotException e = assertThrows(IngotException.class, () -> verifying().lock(true, true));
            assertTrue(e.getMessage().startsWith("cannot hash " + tree("decimal")), e.getMessage());
            assertThrows(IngotException.class, () -> verifying().fetch());
        } finally {
            assertTrue(file.toFile().setReadable(true, false));
            assertTrue(manifest.toFile().setReadable(true, false));
        }
    }

    @Test
    void aFileChangedInPlaceIsCaughtByVerifyOnly() throws Exception {
        Path tree = tree("decimal");
        Path file = tree.resolve(NESTED);
        assertTrue(file.toFile().setWritable(true));
        Files.writeString(file, "package com.acme; public class Decimal { /* backdoor */ }\n");

        warmCommands();
        assertEquals(List.of(), git.calls(), "the documented limit of the warm path");

        for (Runnable verify : List.<Runnable>of(() -> verifying().lock(true, true), () -> verifying().fetch(),
                () -> verifying().model(true))) {
            IngotException e = assertThrows(IngotException.class, verify::run);
            assertTrue(e.getMessage().startsWith("the cached sources in " + tree + " do not match commit "), e.getMessage());
        }
        assertEquals(List.of(), git.networkCalls(), "verifying reads the mirrors, not the hosts");
    }

    @Test
    void verifyHashesEveryTreeAgainAndKeepsTrustingNothing() {
        verifying().lock(true, true);
        assertEquals(2, git.calls().stream().filter("cat-file"::equals).count(), "calls: " + git.calls());
        git.reset();
        verifying().fetch();
        assertEquals(2, git.calls().stream().filter("cat-file"::equals).count(), "calls: " + git.calls());
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void aMissingTreeDirectoryIsMaterializedAgain() throws Exception {
        Path tree = tree("decimal");
        Materialized before = workspace().lock(true, true).sources().get(DECIMAL);
        deleteTree(tree);

        Workspace.LockResult r = workspace().lock(true, true);
        assertTrue(r.offline());
        assertEquals(before, r.sources().get(DECIMAL));
        assertTrue(Files.isRegularFile(tree.resolve(NESTED)), "the tree is written again from the mirror");
        assertTrue(git.calls().contains("cat-file"), "calls: " + git.calls());
        assertEquals(List.of(), git.networkCalls());

        git.reset();
        warmCommands();
        assertEquals(List.of(), git.calls(), "the new tree is recorded");
    }

    @Test
    void aReplacedTreeDirectoryIsHashedAgain() throws Exception {
        Path tree = tree("decimal");
        Path aside = tmp.resolve("aside");
        Files.move(tree, aside);
        copyTree(aside, tree);
        Path file = tree.resolve(NESTED);
        assertTrue(file.toFile().setWritable(true));
        Files.writeString(file, "package com.acme; public class Decimal { /* backdoor */ }\n");

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, true));
        assertTrue(e.getMessage().startsWith("the cached sources in " + tree + " do not match commit "), e.getMessage());
    }

    @Test
    void aFileAddedAtTheTreeRootIsNoticed() throws Exception {
        Path tree = tree("decimal");
        Files.writeString(tree.resolve("Extra.java"), "class Extra {}\n");

        IngotException e = assertThrows(IngotException.class, () -> workspace().fetch());
        assertTrue(e.getMessage().startsWith("the cached sources in " + tree + " do not match commit "), e.getMessage());
    }

    @Test
    void aRecordIsTrustedOnlyForTheLockedHash() throws Exception {
        Path lockFile = app.resolve("ingot.lock");
        String text = Files.readString(lockFile);
        String hash = Lockfile.read(app).orElseThrow().find(DECIMAL).orElseThrow().hash();
        String forged = "sha256:" + "0".repeat(64);
        Files.writeString(lockFile, text.replace(hash, forged));

        IngotException e = assertThrows(IngotException.class, () -> workspace().fetch());
        assertTrue(e.getMessage().startsWith("the content of " + DECIMAL + " at commit "), e.getMessage());
        assertTrue(e.getMessage().contains("(locked " + forged + ", found " + hash + ")"), e.getMessage());
        IngotException locked = assertThrows(IngotException.class, () -> workspace().lock(true, true));
        assertTrue(locked.getMessage().startsWith("the content of " + DECIMAL + " at commit "), locked.getMessage());
    }

    @Test
    void aCorruptedRecordIsIgnoredAndWrittenAgain() throws Exception {
        List<Path> records = records();
        assertEquals(2, records.size());
        // One record truncated; in the other the manifest is replaced by a valid one and the
        // old checksum is kept, as a flipped bit on disk could leave it.
        Files.writeString(records.get(0), Files.readString(records.get(0)).substring(0, 40));
        String other = Files.readString(records.get(1));
        String forged = Base64.getEncoder().encodeToString("[package]\nname = \"forged\"\n".getBytes(StandardCharsets.UTF_8));
        Files.writeString(records.get(1), other.replaceFirst("\nmanifest [^\n]+\n", "\nmanifest " + forged + "\n"));

        Workspace.LockResult r = workspace().lock(true, true);
        assertTrue(r.offline());
        assertEquals(2, git.calls().stream().filter("cat-file"::equals).count(), "both trees are hashed again: " + git.calls());
        assertEquals(List.of("decimal", "money"), r.resolution().packages().stream().map(p -> p.manifest().pkg().name()).toList());

        git.reset();
        warmCommands();
        assertEquals(List.of(), git.calls(), "valid records were written again");
    }

    @Test
    void aRecordWrittenBeforeTheLinkRuleIsNotTrusted() throws Exception {
        // ING-45: an earlier Ingot recorded trees without checking their symbolic links, so its
        // records (format 1, with a valid checksum) send every tree through the check once more.
        for (Path record : records()) {
            String text = Files.readString(record);
            String body = text.substring(0, text.lastIndexOf("check "));
            assertTrue(body.startsWith("ingot.verified/3\n"), body);
            String old = "ingot.verified/1\n" + body.substring(body.indexOf('\n') + 1);
            Files.writeString(record, old + "check sha256:" + sha256(old) + "\n");
        }
        Workspace.LockResult r = workspace().lock(true, true);
        assertTrue(r.offline());
        assertEquals(2, git.calls().stream().filter("cat-file"::equals).count(), "both trees are checked again: " + git.calls());

        git.reset();
        warmCommands();
        assertEquals(List.of(), git.calls(), "the records were written again in the current format");
    }

    private static String sha256(String text) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void aGarbageRecordIsIgnored() throws Exception {
        for (Path record : records()) {
            Files.write(record, new byte[] {0, (byte) 0xff, 'x', '\n'});
        }
        warmCommands();
        assertTrue(git.calls().contains("cat-file"), "calls: " + git.calls());
    }

    @Test
    void cachedTreesStayReadOnly() throws Exception {
        assumeTrue(POSIX, "Windows has no POSIX modes: tree files are not read-only there (docs/store.md#windows)");
        deleteTree(tree("money"));
        workspace().lock(true, true);
        for (String name : List.of("decimal", "money")) {
            try (Stream<Path> files = Files.walk(tree(name))) {
                for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    assertFalse(Files.isWritable(f), f + " is writable");
                }
            }
        }
        verifying().fetch();
        assertFalse(Files.isWritable(tree("decimal").resolve(NESTED)));
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                // Tree files are read-only on Windows too (ING-88).
                HomeFiles.deleteOwned(root.getParent(), p);
            }
        }
    }
}
