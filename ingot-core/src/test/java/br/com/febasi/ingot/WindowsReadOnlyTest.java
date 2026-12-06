package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.store.Store;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * ING-88 on Windows: tree files, store entries and compiled outputs carry the DOS read-only mark,
 * which NTFS keeps per file record, so every hard link of an entry shares it. Ingot clears it only
 * on a file it removes inside its own directories, and marks the entry again afterwards.
 */
class WindowsReadOnlyTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String SHARED = "src/main/java/com/acme/Rounding.java";
    private static final String CHANGED = "src/main/java/com/acme/Decimal.java";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private Path home;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void repository() throws IOException {
        assumeTrue(HomeFiles.marks(tmp), "the DOS read-only mark stands in for POSIX modes on Windows only");
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file(SHARED, "package com.acme; final class Rounding {}\n");
        decimal.file(CHANGED, "package com.acme; public class Decimal {}\n");
        decimal.commit("1.0.0");
        decimal.tag("v1.0.0");
        decimal.file(CHANGED, "package com.acme; public class Decimal { long unscaled; }\n");
        decimal.commit("1.1.0");
        decimal.tag("v1.1.0");
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
    }

    private Path project(String name, String version) throws IOException {
        Path app = tmp.resolve(name);
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"" + name + "\"\n\n[dependencies]\n"
                + "\"" + DECIMAL + "\" = { version = \"" + version + "\", git = \"" + decimal.url() + "\" }\n");
        return app;
    }

    private GitSource source(Store.Mode mode) {
        return new GitSource(home, git.runner(), warnings::add, new Store(home.resolve("store"), mode, warnings::add));
    }

    private Materialized lock(Path app, Store.Mode mode) {
        return new Workspace(app, source(mode), Parallel.jobs(4), warnings::add).lock(false, true).sources().get(DECIMAL);
    }

    private Path entry(Path treeFile) throws IOException {
        return source(Store.Mode.HARDLINK).store().entry(ContentHash.fileDigest(Files.readAllBytes(treeFile)));
    }

    private static boolean readOnly(Path p) throws IOException {
        return Boolean.TRUE.equals(Files.getAttribute(p, "dos:readonly", LinkOption.NOFOLLOW_LINKS));
    }

    private static void assertReadOnly(Path p) throws IOException {
        assertTrue(readOnly(p), p + " must carry the read-only mark");
        assertThrows(AccessDeniedException.class, () -> Files.writeString(p, "edited\n"), p + " must refuse a write");
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"HARDLINK", "COPY"})
    void aTreeFileIsReadOnlyAfterMaterializationAndAWriteFails(Store.Mode mode) throws IOException {
        Path tree = lock(project("a", "1.0.0"), mode).directory();
        try (Stream<Path> walk = Files.walk(tree)) {
            for (Path p : (Iterable<Path>) walk.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS))::iterator) {
                assertReadOnly(p);
            }
        }
        Path shared = tree.resolve(SHARED);
        if (mode == Store.Mode.HARDLINK) {
            assertTrue(Files.isSameFile(entry(shared), shared), "NTFS hard-links the tree file to its entry");
            assertReadOnly(entry(shared));
        } else {
            assertFalse(Files.exists(entry(shared)), "copy mode keeps no entry, only a per-file mark");
        }
        assertEquals("package com.acme; final class Rounding {}\n", Files.readString(shared, StandardCharsets.UTF_8));
        assertEquals(List.of(), warnings, "a read-only entry is linked without falling back to a copy");
    }

    @Test
    void removingOneProjectsTreeLeavesTheEntryAndAnotherProjectsLinkReadOnly() throws IOException {
        Path a = project("a", "1.0.0");
        Path b = project("b", "1.1.0");
        Path removed = lock(a, Store.Mode.HARDLINK).directory();
        Path kept = lock(b, Store.Mode.HARDLINK).directory();
        Path shared = kept.resolve(SHARED);
        Path entry = entry(shared);
        assertTrue(Files.isSameFile(removed.resolve(SHARED), shared), "both trees link one entry");
        Path onlyRemoved = entry(removed.resolve(CHANGED));

        deleteProject(a);
        StoreMaintenance.Pruned pruned = StoreMaintenance.prune(source(Store.Mode.HARDLINK), Instant.now().plusSeconds(5));

        assertEquals(1, pruned.trees());
        assertFalse(Files.exists(removed, LinkOption.NOFOLLOW_LINKS));
        assertFalse(Files.exists(onlyRemoved), "the entry only the removed tree held is pruned");
        assertTrue(Files.isSameFile(entry, shared));
        assertReadOnly(entry);
        assertReadOnly(shared);
        assertEquals(Lockfile.read(b).orElseThrow().find(DECIMAL).orElseThrow().hash(), ContentHash.ofDirectory(kept));
        assertEquals(List.of(), warnings);
    }

    @Test
    void aPrunedTreeIsWrittenAgainAndAStaleTemporaryTreeIsRemoved() throws IOException {
        Path a = project("a", "1.0.0");
        String v1 = lock(a, Store.Mode.HARDLINK).hash();
        project("a", "1.1.0");
        lock(a, Store.Mode.HARDLINK);
        // What a process killed while it wrote a tree leaves behind: marked files in a .tmp- directory.
        Path stale = Files.createDirectories(home.resolve("src/example.com/acme/.tmp-123"));
        Path leftover = Files.writeString(stale.resolve("Rounding.java"), "partial");
        assertTrue(HomeFiles.markReadOnly(leftover, w -> {}));

        StoreMaintenance.Pruned pruned = StoreMaintenance.prune(source(Store.Mode.HARDLINK), Instant.now().plusSeconds(5));
        assertEquals(1, pruned.trees());
        assertFalse(Files.exists(stale, LinkOption.NOFOLLOW_LINKS), "the stale temporary tree is removed, marked files included");

        project("a", "1.0.0");
        Materialized again = lock(a, Store.Mode.HARDLINK);
        assertEquals(v1, again.hash());
        assertEquals(v1, ContentHash.ofDirectory(again.directory()));
        assertReadOnly(again.directory().resolve(CHANGED));
        assertReadOnly(entry(again.directory().resolve(CHANGED)));
    }

    @Test
    void aMarkedOutputIsRemovedByPrune() throws IOException {
        Path entry = Files.createDirectories(home.resolve(OutputCache.DIRECTORY).resolve("a".repeat(64)).resolve("repo"));
        Path jar = Files.writeString(entry.resolve("decimal-1.0.0.jar"), "jar");
        assertTrue(HomeFiles.markReadOnly(jar, w -> {}));

        OutputCache.Removed removed = new OutputCache(home, w -> {}).retain(Set.of(), Instant.now().plusSeconds(5));
        assertEquals(1, removed.entries(), "an entry whose record cannot be read goes, its marked jar included");
        assertFalse(Files.exists(jar));
    }

    @Test
    void ingotNeverClearsTheMarkOutsideItsDirectories() throws IOException {
        lock(project("a", "1.0.0"), Store.Mode.HARDLINK);
        Path app = tmp.resolve("a");
        Path notes = Files.writeString(app.resolve("notes.txt"), "mine");
        assertTrue(HomeFiles.markReadOnly(notes, w -> {}));

        for (Path p : List.of(notes, home.resolve("..").resolve("a").resolve("notes.txt"))) {
            assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteOwned(home, p), p.toString());
            assertTrue(readOnly(notes), "the user's file keeps its mark");
        }
        assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteIfExists(notes), "a plain delete never clears it");
        assertFalse(HomeFiles.clearReadOnly(home, notes));
        assertTrue(readOnly(notes));
        Files.setAttribute(notes, "dos:readonly", false);
    }

    @Test
    void aJunctionInsideTheHomeNeverLeadsIngotToClearAMarkOutside() throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("project/lib"));
        Path jar = Files.writeString(outside.resolve("money-1.0.jar"), "jar");
        assertTrue(HomeFiles.markReadOnly(jar, w -> {}));
        Path junction = Files.createDirectories(home.resolve("src")).resolve("junction");
        Process mklink = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", junction.toString(), outside.toString())
                .redirectErrorStream(true).start();
        String said = new String(mklink.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, mklink.waitFor(), said);

        Path through = junction.resolve("money-1.0.jar");
        AccessDeniedException e = assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteOwned(home, through));
        assertTrue(e.getMessage().contains("resolves through a link or a junction"), e.getMessage());
        assertFalse(HomeFiles.clearReadOnly(home, through));
        assertTrue(readOnly(jar), "the file behind the junction keeps its mark");
        assertTrue(Files.exists(jar));
        Files.setAttribute(jar, "dos:readonly", false);
    }

    @Test
    void aCopyOfAMarkedOutputInABuildDirectoryIsWritableAgain() throws IOException {
        Path jar = Files.writeString(Files.createDirectories(home.resolve(OutputCache.DIRECTORY).resolve("x")).resolve("decimal.jar"),
                "jar");
        assertTrue(HomeFiles.markReadOnly(jar, w -> {}));
        Path copy = Files.copy(jar, Files.createDirectories(tmp.resolve("app/build/dist/lib")).resolve("decimal.jar"));
        assertTrue(readOnly(copy), "on Windows Files.copy carries the DOS attributes into the copy");

        HomeFiles.clearCopiedMark(home, copy);
        assertFalse(readOnly(copy));
        Files.delete(copy);
        assertTrue(readOnly(jar), "the cached output keeps its own mark");
    }

    private static void deleteProject(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }
}
