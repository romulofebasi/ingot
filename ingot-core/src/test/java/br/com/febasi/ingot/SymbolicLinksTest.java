package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-45 (ADR-0016 rule 7, amended): no package, at the root of its repository or in a
 * subdirectory, may carry a symbolic link that resolves outside its tree on the consumer's
 * machine. Links are real git links (mode 120000) committed in {@link GitFixture} repositories.
 */
class SymbolicLinksTest {
    private static final String LIB = "example.com/acme/lib";

    @TempDir
    Path tmp;

    private GitFixture lib;
    private Path app;

    @BeforeEach
    void repository() throws Exception {
        lib = GitFixture.create(tmp.resolve("repos").resolve("lib"));
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.file("src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public class Lib {}\n");
        lib.file("shared/data.txt", "inside\n");
        lib.commit("first");
        lib.tag("v1.0.0");
        app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(tmp.resolve("secret.txt"), "a file of the consumer's machine\n");
    }

    private void require(String version) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), GitFixture.packageManifest("app",
                "\"" + LIB + "\" = { version = \"" + version + "\", git = \"" + lib.url() + "\" }"));
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), new br.com.febasi.ingot.source.git.GitRunner(), w -> {}),
                Parallel.jobs(2));
    }

    /** Commits a link at {@code path} to {@code target} and tags it {@code tag}. */
    private void link(String path, String target, String tag) throws Exception {
        Path at = lib.directory().resolve(path);
        Files.createDirectories(at.getParent());
        Files.createSymbolicLink(at, Path.of(target));
        lib.git("add", "-A");
        lib.commit("link " + path);
        lib.tag(tag);
    }

    private IngotException refused(String version) throws Exception {
        require(version);
        return assertThrows(IngotException.class, () -> workspace().lock(false, true));
    }

    @Test
    void aRootPackageLinkThatLeavesTheTreeIsRefusedAndNamesFileAndTarget() throws Exception {
        link("src/main/resources/secret.txt", "../../../../../secret.txt", "v1.1.0");
        IngotException e = refused("1.1.0");
        assertTrue(e.getMessage().contains(LIB + " at commit "), e.getMessage());
        assertTrue(e.getMessage().contains("the symbolic link src/main/resources/secret.txt -> ../../../../../secret.txt"),
                e.getMessage());
        assertTrue(e.getMessage().contains("points outside the package"), e.getMessage());
        assertTrue(Files.notExists(app.resolve("ingot.lock")), "nothing is locked");
    }

    @Test
    void anAbsoluteLinkIsRefused() throws Exception {
        link("src/main/resources/hosts", tmp.resolve("secret.txt").toString(), "v1.1.0");
        IngotException e = refused("1.1.0");
        assertTrue(e.getMessage().contains("the symbolic link src/main/resources/hosts -> " + tmp.resolve("secret.txt").toString().replace('\\', '/')),
                e.getMessage());
        assertTrue(e.getMessage().contains("absolute"), e.getMessage());
    }

    @Test
    void aLinkThatClimbsAfterANameIsRefusedEvenWhenItLooksInside() throws Exception {
        // "here/here/../.." stays inside on paper, but "here" is a link to ".", so the walk
        // ends two directories above the package: whether ".." after a name escapes depends
        // on links, so it is refused (docs/security.md#symbolic-links).
        Path here = lib.directory().resolve("here");
        Files.createSymbolicLink(here, Path.of("."));
        link("escape", "here/here/../..", "v1.1.0");
        IngotException e = refused("1.1.0");
        assertTrue(e.getMessage().contains("the symbolic link escape -> here/here/../.."), e.getMessage());
        assertTrue(e.getMessage().contains("climbs with .. after a name"), e.getMessage());
    }

    @Test
    void linksThatStayInsideTheTreeAreKeptAndHashed() throws Exception {
        link("src/main/resources/data.txt", "../../../shared/data.txt", "v1.1.0");
        require("1.1.0");
        Workspace.LockResult r = workspace().lock(false, true);
        Path tree = r.sources().get(LIB).directory();
        Path link = tree.resolve("src/main/resources/data.txt");
        assertTrue(Files.isSymbolicLink(link));
        assertEquals("inside\n", Files.readString(link), "the link resolves inside the tree");
        assertEquals(checkoutHash(), r.lockfile().find(LIB).orElseThrow().hash());
    }

    @Test
    void anExistingLockOfAPackageThatIsNowRefusedFailsWithTheSameMessage() throws Exception {
        link("src/main/resources/secret.txt", "../../../../../secret.txt", "v1.1.0");
        // A lock written by an earlier Ingot, which accepted the link in a root package.
        String commit = lib.git("rev-parse", "HEAD").strip();
        LockEntry entry = new LockEntry(LIB, "1.1.0", lib.url(), "", "v1.1.0", commit, checkoutHash(),
                List.of());
        require("1.1.0");
        Files.writeString(app.resolve("ingot.lock"),
                new Lockfile(List.of(entry), "", null).withInputs(workspace().resolutionRoot()).render(), StandardCharsets.UTF_8);

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(true, false));
        assertTrue(e.getMessage().contains("the symbolic link src/main/resources/secret.txt -> ../../../../../secret.txt"),
                e.getMessage());
    }

    @Test
    void aLinkWhosePathCrossesALinkOnACaseInsensitiveVolumeIsRefusedWhereItWouldEscape() throws Exception {
        Path probe = tmp.resolve("Probe");
        Files.createDirectories(probe);
        assumeTrue(Files.exists(tmp.resolve("probe")), "only a case-insensitive volume aliases A and a");
        // Git keeps "A" (a link to ".") and "a/b/c/up" apart; this volume does not, so "a/b/c"
        // is written as "b/c" and "up" (three levels up on paper) leaves the tree by one.
        lib.git("-c", "core.ignorecase=false", "update-index", "--add", "--cacheinfo", "120000," + blob(".") + ",A");
        lib.git("-c", "core.ignorecase=false", "update-index", "--add", "--cacheinfo", "120000," + blob("../../..") + ",a/b/c/up");
        String tree = lib.git("write-tree").strip();
        String commit = lib.git("commit-tree", tree, "-p", "HEAD", "-m", "aliased").strip();
        lib.git("tag", "v1.1.0", commit);
        IngotException e = refused("1.1.0");
        // Refused before anything is written: the names fold into one.
        assertTrue(e.getMessage().contains("has the paths A and a"), e.getMessage());
    }

    /** Adds {@code path} to the fixture's index as a blob with {@code mode}, without a file on disk. */
    private void index(String mode, String path, String content) throws Exception {
        lib.git("-c", "core.ignorecase=false", "-c", "core.precomposeunicode=false", "update-index", "--add", "--cacheinfo",
                mode + "," + blob(content) + "," + path);
    }

    private void commitIndex(String tag) {
        String tree = lib.git("write-tree").strip();
        lib.git("tag", tag, lib.git("commit-tree", tree, "-p", "HEAD", "-m", tag).strip());
    }

    /** Every file named {@code name} under the temporary directory, outside the fixture repositories. */
    private List<Path> found(String name) throws Exception {
        try (java.util.stream.Stream<Path> walk = Files.walk(tmp)) {
            return walk.filter(p -> p.getFileName().toString().equals(name)).toList();
        }
    }

    @Test
    void pathsThatFoldIntoOneAreRefusedOnEveryFileSystemBeforeAnythingIsWritten() throws Exception {
        index("120000", "A", ".");
        index("100644", "a/PWNED.txt", "x\n");
        commitIndex("v1.1.0");
        IngotException e = refused("1.1.0");
        assertTrue(e.getMessage().contains("has the paths A and a, which name the same file"), e.getMessage());
        assertEquals(List.of(), found("PWNED.txt"), "nothing of the tree was written");
    }

    @Test
    void namesThatDifferOnlyInUnicodeNormalizationAreRefused() throws Exception {
        index("100644", "café/One.txt", "1\n");
        index("100644", "café/Two.txt", "2\n");
        commitIndex("v1.1.0");
        IngotException e = refused("1.1.0");
        assertTrue(e.getMessage().contains("which name the same file"), e.getMessage());
    }

    @Test
    void theCaseFoldingEscapeWritesNothingOutsideTheTree() throws Exception {
        Files.createDirectories(tmp.resolve("Probe"));
        assumeTrue(Files.exists(tmp.resolve("probe")), "only a case-insensitive volume folds A and a");
        // The security review's experiment: UP passes the target rule (depth 5, climbs 5), but with
        // A and a/B folded onto the root it is written three levels deep, so a file below it
        // would land two levels above the tree.
        index("120000", "A", ".");
        index("120000", "a/B", ".");
        index("120000", "a/b/c/d/e/UP", "../../../../..");
        index("100644", "a/b/c/d/e/up/PWNED.txt", "pwned\n");
        commitIndex("v1.1.0");
        refused("1.1.0");
        assertEquals(List.of(), found("PWNED.txt"), "no file was written anywhere");
    }

    /** The content hash of the checkout, as Ingot hashes the tree of its commit: every file but .git. */
    private String checkoutHash() throws Exception {
        ContentHash hash = new ContentHash();
        Path root = lib.directory();
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.equals(".git") || rel.startsWith(".git/")) {
                    continue;
                }
                if (Files.isSymbolicLink(p)) {
                    hash.add(rel, Files.readSymbolicLink(p).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                } else if (Files.isRegularFile(p)) {
                    hash.add(rel, Files.readAllBytes(p));
                }
            }
        }
        return hash.value();
    }

    private String blob(String content) throws Exception {
        Path f = tmp.resolve("blob-" + Math.abs(content.hashCode()));
        Files.writeString(f, content);
        return lib.git("hash-object", "-w", f.toString()).strip();
    }
}
