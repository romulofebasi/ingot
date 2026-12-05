package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-45: writes below a tree never follow a link, whoever planted it, on every file system. ING-65: a
 * tree with a name Windows cannot hold is refused on every system alike.
 */
class SafeTreeTest {
    @TempDir
    Path tmp;

    private Path root;
    private Path outside;

    @BeforeEach
    void dirs() throws Exception {
        root = Files.createDirectories(tmp.resolve("tree"));
        outside = Files.createDirectories(tmp.resolve("outside"));
    }

    private List<String> outsideFiles() throws Exception {
        try (Stream<Path> s = Files.walk(outside)) {
            return s.filter(p -> !p.equals(outside)).map(p -> outside.relativize(p).toString()).sorted().toList();
        }
    }

    @Test
    void aGitDirectoryIsNeverWrittenWhateverItsCase() {
        // As git's own verify_path: a tree that writes .git could plant hooks or configuration.
        for (String path : List.of(".git/config", "a/.git/hooks/pre-commit", "a/.GIT/config", ".Git")) {
            IngotException e = assertThrows(IngotException.class, () -> SafeTree.prepare(root, path, true, "the tree"), path);
            assertTrue(e.getMessage().contains("unsafe path"), e.getMessage());
        }
        assertEquals(List.of(), List.of(root.toFile().list()));
    }

    @Test
    void aPlantedLinkOnTheWayIsRefusedAndNothingIsCreatedThroughIt() throws Exception {
        Files.createSymbolicLink(root.resolve("a"), outside);
        IngotException e = assertThrows(IngotException.class, () -> SafeTree.prepare(root, "a/b/c.txt", true, "the tree"));
        assertTrue(e.getMessage().contains("a is a symbolic link"), e.getMessage());
        assertEquals(List.of(), outsideFiles(), "no directory was created through the link");
    }

    @Test
    void aLinkAsTheTargetIsRefusedEvenWhenOverwritingIsAllowed() throws Exception {
        Files.createSymbolicLink(root.resolve("c.txt"), outside.resolve("victim"));
        assertThrows(IngotException.class, () -> SafeTree.prepare(root, "c.txt", false, "the tree"));
        assertThrows(IngotException.class, () -> SafeTree.prepare(root, "c.txt", true, "the tree"));
    }

    @Test
    void directoriesAreCreatedOneByOneAndAnExistingFileIsRefusedWhenFresh() throws Exception {
        Path target = SafeTree.prepare(root, "a/b/c.txt", true, "the tree");
        assertEquals(root.resolve("a/b/c.txt"), target);
        assertTrue(Files.isDirectory(root.resolve("a/b")));
        Files.writeString(target, "x");
        assertThrows(IngotException.class, () -> SafeTree.prepare(root, "a/b/c.txt", true, "the tree"));
        assertEquals(target, SafeTree.prepare(root, "a/b/c.txt", false, "the tree"), "an IDE file may be rewritten");
    }

    @Test
    void unsafePathsAreRefused() {
        for (String p : List.of("../x", "a/../../x", "/etc/x", "a//b", "a\\b", "./a")) {
            assertThrows(IngotException.class, () -> SafeTree.prepare(root, p, true, "the tree"), p);
        }
    }

    @Test
    void requireNoLinksRefusesALinkOnTheWayOrAtTheEnd() throws Exception {
        Files.createDirectories(root.resolve(".idea"));
        Files.createSymbolicLink(root.resolve(".idea/ingot"), outside);
        assertThrows(IngotException.class, () -> SafeTree.requireNoLinks(root, ".idea/ingot", "the project"));
        assertThrows(IngotException.class, () -> SafeTree.requireNoLinks(root, ".idea/ingot/x.iml", "the project"));
        SafeTree.requireNoLinks(root, ".idea/missing/x.iml", "the project");
    }

    @Test
    void foldingComparesCaseNormalizationAndIgnorableCharacters() {
        assertEquals(SafeTree.fold("Readme"), SafeTree.fold("README"));
        assertEquals(SafeTree.fold("café"), SafeTree.fold("café"));
        assertEquals(SafeTree.fold("a‌b"), SafeTree.fold("ab"));
        assertThrows(IngotException.class, () -> SafeTree.checkFolding(List.of("src/A.java", "src/a.java"), "the tree"));
        assertThrows(IngotException.class, () -> SafeTree.checkFolding(List.of("Lib", "lib/x"), "the tree"));
        SafeTree.checkFolding(List.of("src/a/One.java", "src/a/Two.java", "src/b.java"), "the tree");
    }

    @Test
    void namesWindowsCannotHoldAreRefusedOnEverySystemWithOneMessage() {
        List<String> refused = List.of("CON", "con", "src/Con.java", "aux.txt", "a/NUL", "nul.tar.gz", "PRN", "com1", "COM9.log",
                "lpt1", "LPT9.x", "COM¹", "lpt².txt", "COM0", "CONIN$", "conout$.txt", "NUL .txt", "a/b.", "a./b",
                "trailing ", "a/b:stream", "x<y", "x>y", "q\"uote", "pi|pe", "what?", "star*", "tab\tname", "bell\u0007");
        for (String p : refused) {
            IngotException e = assertThrows(IngotException.class, () -> SafeTree.checkFolding(List.of("ok.txt", p), "the tree"), p);
            assertTrue(e.getMessage().startsWith("the tree has the path "), e.getMessage());
            assertTrue(e.getMessage().contains("which Windows cannot hold; a tree with it is refused on every system"),
                    e.getMessage());
        }
    }

    @Test
    void theMessageNamesThePathAndWhyItIsRefused() {
        IngotException e = assertThrows(IngotException.class,
                () -> SafeTree.checkFolding(List.of("src/main/resources/aux.properties"), "example.com/acme/lib at commit 1a2b3c"));
        assertEquals("example.com/acme/lib at commit 1a2b3c has the path src/main/resources/aux.properties, whose name"
                + " aux.properties is the reserved device name aux, which Windows cannot hold; a tree with it is refused on every"
                + " system (ADR-0028, docs/security.md#names-windows-cannot-hold)", e.getMessage());
        IngotException control = assertThrows(IngotException.class, () -> SafeTree.checkFolding(List.of("a\u0001b"), "the tree"));
        assertTrue(control.getMessage().contains("the path a\\u0001b, whose name a\\u0001b has a control character"),
                control.getMessage());
    }

    @Test
    void eightDotThreeShortNamesAreRefusedOnEverySystem() {
        for (String p : List.of("GIT~1", "src/LONGDI~1/A.java", "PROGRA~12.TXT", "a/b~3", "x~0.tar.gz")) {
            IngotException e = assertThrows(IngotException.class, () -> SafeTree.checkFolding(List.of(p), "the tree"), p);
            assertTrue(e.getMessage().contains("has the form of an 8.3 short name, which Windows may resolve to another file;"
                    + " a tree with it is refused on every system (ADR-0028"), e.getMessage());
        }
        SafeTree.checkFolding(List.of("backup~", "notes.txt~", "a~b", "~1", "x~1y", "v1.0~rc1"), "the tree");
    }

    @Test
    void namesThatOnlyResembleReservedOnesAreKept() {
        SafeTree.checkFolding(List.of("console/Main.java", "auxiliary.txt", "nullable/X.java", "COM10", "lpt10.txt", "com",
                "CON_x", "a.CON", "prn-docs/a.md", "x.y.z", ".gitignore", ".hidden/a", "a b/c d.txt", "café/über.txt",
                "COM⁴"), "the tree");
    }
}
