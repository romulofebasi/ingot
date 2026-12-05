package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.store.Store;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * ING-31: source trees are placed from the content-addressed store, trees still hash to the
 * lock, and {@code ingot store prune} removes what no lock on the machine references.
 */
class ContentStoreTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String SHARED = "src/main/java/com/acme/Rounding.java";
    private static final String CHANGED = "src/main/java/com/acme/Decimal.java";
    private static final String SCRIPT = "bin/generate.sh";
    private static final String SCRIPT_TEXT = "#!/bin/sh\necho generated\n";
    private static final String SCRIPT_DIGEST = ContentHash.fileDigest(SCRIPT_TEXT.getBytes(StandardCharsets.UTF_8));

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private Path home;
    private CountingGit git;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void repository() throws IOException {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file(SHARED, "package com.acme; final class Rounding {}\n");
        decimal.file(CHANGED, "package com.acme; public class Decimal {}\n");
        decimal.executable(SCRIPT, SCRIPT_TEXT);
        decimal.commit("1.0.0");
        decimal.tag("v1.0.0");
        decimal.file(CHANGED, "package com.acme; public class Decimal { long unscaled; }\n");
        decimal.commit("1.1.0");
        decimal.tag("v1.1.0");
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
    }

    private Path project(String name, String version) throws IOException {
        return project(name, version, "");
    }

    private Path project(String name, String version, String packageLines) throws IOException {
        Path app = tmp.resolve(name);
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"" + name + "\"\n" + packageLines + "\n[dependencies]\n"
                + "\"" + DECIMAL + "\" = { version = \"" + version + "\", git = \"" + decimal.url() + "\" }\n");
        return app;
    }

    private GitSource source(Store.Mode mode) {
        return new GitSource(home, git.runner(), warnings::add, new Store(home.resolve("store"), mode, warnings::add));
    }

    private Workspace workspace(Path app, Store.Mode mode) {
        return new Workspace(app, source(mode), Parallel.jobs(4), warnings::add);
    }

    private Path tree(String version) throws IOException {
        try (Stream<Path> dirs = Files.list(home.resolve("src/example.com/acme"))) {
            return dirs.filter(d -> d.getFileName().toString().startsWith("decimal@" + version + "-")).findFirst().orElseThrow();
        }
    }

    private static Object inode(Path p) throws IOException {
        return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    private static Set<String> digests(Path tree) throws IOException {
        Set<String> out = new HashSet<>();
        try (Stream<Path> walk = Files.walk(tree)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    out.add(ContentHash.fileDigest(Files.readAllBytes(p)));
                }
            }
        }
        return out;
    }

    private static String lockedHash(Path app) {
        LockEntry e = Lockfile.read(app).orElseThrow().find(DECIMAL).orElseThrow();
        return e.hash();
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK"})
    void twoVersionsKeepTheFilesTheyShareOnceAndHashToTheLock(Store.Mode mode) throws IOException {
        Path a = project("a", "1.0.0");
        Path b = project("b", "1.1.0");
        workspace(a, mode).lock(false, true);
        workspace(b, mode).lock(false, true);

        Path v1 = tree("1.0.0");
        Path v2 = tree("1.1.0");
        assertEquals(lockedHash(a), ContentHash.ofDirectory(v1));
        assertEquals(lockedHash(b), ContentHash.ofDirectory(v2));
        Set<String> unique = new HashSet<>(digests(v1));
        unique.addAll(digests(v2));
        assertEquals(5, unique.size(), "ingot.toml, the shared file, the script and two versions of the changed file");
        if (mode == Store.Mode.HARDLINK) {
            // An executable is copied, never linked: the inode carries the mode.
            unique.remove(SCRIPT_DIGEST);
        }
        assertEquals(unique.size(), source(mode).store().usage().entries(), "one entry per distinct content");
        for (String digest : unique) {
            assertTrue(Files.isRegularFile(source(mode).store().entry(digest)), digest);
        }
        if (mode == Store.Mode.HARDLINK && inode(v1.resolve(SHARED)) != null) {
            // Windows has no file key to compare.
            assertEquals(inode(v1.resolve(SHARED)), inode(v2.resolve(SHARED)), "the file both versions share is one inode");
            assertNotEquals(inode(v1.resolve(CHANGED)), inode(v2.resolve(CHANGED)));
        }
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            // Windows has no POSIX modes (docs/store.md#windows).
            Set<PosixFilePermission> script = Files.getPosixFilePermissions(v1.resolve(SCRIPT));
            assertTrue(script.contains(PosixFilePermission.OWNER_EXECUTE), "the executable bit survives: " + script);
            assertFalse(Files.getPosixFilePermissions(v1.resolve(SHARED)).contains(PosixFilePermission.OWNER_WRITE));
        }

        // The lock fast path and --verify read the same trees.
        git.reset();
        Workspace.LockResult again = workspace(a, mode).lock(true, false);
        assertTrue(again.offline());
        assertEquals(List.of(), git.networkCalls());
        new Workspace(a, source(mode).verifying(), Parallel.jobs(4), warnings::add).lock(true, false);
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void treesWrittenWithoutTheStoreKeepWorking() throws IOException {
        Path a = project("a", "1.0.0");
        // Ingot 0.2 wrote every file into the tree; COPY keeps that layout.
        workspace(a, Store.Mode.COPY).lock(false, true);
        Path v1 = tree("1.0.0");
        Object before = inode(v1);
        assertEquals(0, source(Store.Mode.COPY).store().usage().entries());

        git.reset();
        Workspace.LockResult r = workspace(a, Store.Mode.CLONE).lock(true, false);
        assertTrue(r.offline());
        assertEquals(List.of(), git.networkCalls());
        assertEquals(before, inode(v1), "the existing tree is used as it is");
        new Workspace(a, source(Store.Mode.CLONE).verifying(), Parallel.jobs(4), warnings::add).fetch();
        assertEquals(lockedHash(a), ContentHash.ofDirectory(v1));
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK", "COPY"})
    void pruneRemovesWhatNoLockOnTheMachineReferences(Store.Mode mode) throws IOException {
        Path a = project("a", "1.0.0");
        Path b = project("b", "1.1.0");
        workspace(a, mode).lock(false, true);
        workspace(b, mode).lock(false, true);
        Set<String> kept = digests(tree("1.0.0"));
        Set<String> onlyB = new HashSet<>(digests(tree("1.1.0")));
        onlyB.removeAll(kept);
        if (mode == Store.Mode.HARDLINK) {
            kept.remove(SCRIPT_DIGEST);
        }
        StoreMaintenance.Status before = StoreMaintenance.status(source(mode));
        assertEquals(2, before.trees());
        assertEquals(2, before.projects());

        deleteTree(b);
        StoreMaintenance.Pruned pruned = StoreMaintenance.prune(source(mode), Instant.now().plusSeconds(5));

        assertEquals(1, pruned.projects(), "the registration of the deleted project");
        assertEquals(1, pruned.trees());
        assertFalse(Files.exists(home.resolve("src").resolve(GitSource.treeName(DECIMAL, "1.1.0", commit("v1.1.0")))));
        assertTrue(Files.isDirectory(tree("1.0.0")));
        if (mode == Store.Mode.COPY) {
            assertEquals(0, pruned.entries());
        } else {
            assertEquals(onlyB.size(), pruned.entries(), "entries only the removed tree held");
            for (String d : kept) {
                assertTrue(Files.exists(source(mode).store().entry(d)), "still referenced: " + d);
            }
            for (String d : onlyB) {
                assertFalse(Files.exists(source(mode).store().entry(d)), "unreferenced: " + d);
            }
        }
        StoreMaintenance.Status after = StoreMaintenance.status(source(mode));
        assertEquals(1, after.trees());
        assertEquals(1, after.projects());

        // The project that remains is untouched: offline, from its verification record.
        git.reset();
        assertTrue(workspace(a, mode).lock(true, false).offline());
        assertEquals(List.of(), git.networkCalls());
        assertEquals(lockedHash(a), ContentHash.ofDirectory(tree("1.0.0")));
    }

    @Test
    void aTreeALockMovedAwayFromIsPrunedAndComesBackFromTheMirror() throws IOException {
        Path a = project("a", "1.0.0");
        workspace(a, Store.Mode.CLONE).lock(false, true);
        String v1 = lockedHash(a);
        project("a", "1.1.0");
        workspace(a, Store.Mode.CLONE).lock(false, true);

        StoreMaintenance.Pruned pruned = StoreMaintenance.prune(source(Store.Mode.CLONE), Instant.now().plusSeconds(5));
        assertEquals(1, pruned.trees());
        assertEquals(1, pruned.records(), "the verification record of the removed tree");
        assertEquals(1, source(Store.Mode.CLONE).trees().size());

        // Back to 1.0.0: the tree is extracted from the mirror again.
        project("a", "1.0.0");
        Materialized m = workspace(a, Store.Mode.CLONE).lock(false, true).sources().get(DECIMAL);
        assertEquals(v1, m.hash());
        assertEquals(v1, ContentHash.ofDirectory(m.directory()));
    }

    @Test
    void pruneKeepsAnythingWrittenWithinTheGracePeriod() throws IOException {
        Path a = project("a", "1.0.0");
        workspace(a, Store.Mode.CLONE).lock(false, true);
        deleteTree(a);
        StoreMaintenance.Status before = StoreMaintenance.status(source(Store.Mode.CLONE));

        StoreMaintenance.Pruned pruned = StoreMaintenance.prune(source(Store.Mode.CLONE),
                Instant.now().minus(StoreMaintenance.GRACE));

        assertEquals(new StoreMaintenance.Pruned(0, 0, 0, 0, 0, 0, 0, 0, 0), pruned);
        assertEquals(before, StoreMaintenance.status(source(Store.Mode.CLONE)));
    }

    @Test
    void pruneRefusesToGuessWhenALockCannotBeRead() throws IOException {
        Path a = project("a", "1.0.0");
        Path b = project("b", "1.1.0");
        workspace(a, Store.Mode.CLONE).lock(false, true);
        workspace(b, Store.Mode.CLONE).lock(false, true);
        Files.writeString(a.resolve("ingot.lock"), "this is not a lock\n");
        StoreMaintenance.Status before = StoreMaintenance.status(source(Store.Mode.CLONE));

        IngotException e = assertThrows(IngotException.class,
                () -> StoreMaintenance.prune(source(Store.Mode.CLONE), Instant.now().plusSeconds(5)));
        assertTrue(e.getMessage().contains(a.resolve("ingot.lock").toString()), e.getMessage());
        assertEquals(before, StoreMaintenance.status(source(Store.Mode.CLONE)));
    }

    @Test
    void vendoredTreesAreRealFilesNeverLinksIntoTheStore() throws IOException {
        Path a = project("a", "1.0.0", "transport = \"vendor\"\n");
        workspace(a, Store.Mode.HARDLINK).vendor("ingot test");
        Path vendored = a.resolve("vendor/ingot").resolve(DECIMAL + "@1.0.0").resolve(SHARED);
        assertTrue(Files.isRegularFile(vendored, LinkOption.NOFOLLOW_LINKS));
        if (vendored.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            // Windows has no link count to read.
            assertEquals(1, Files.getAttribute(vendored, "unix:nlink"), "a vendored file shares no inode");
            assertEquals(2, Files.getAttribute(tree("1.0.0").resolve(SHARED), "unix:nlink"), "the cached tree does");
        }
        assertEquals(lockedHash(a), workspace(a, Store.Mode.HARDLINK).verifyVendored().get(DECIMAL).hash());
    }

    private String commit(String tag) {
        return decimal.git("rev-parse", tag + "^{commit}").strip();
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }

    @Test
    void projectsAreRegisteredOnceByTheCommandsThatMaterialize() throws IOException {
        Path a = project("a", "1.0.0");
        workspace(a, Store.Mode.CLONE).lock(false, true);
        workspace(a, Store.Mode.CLONE).fetch();
        List<Projects.Entry> entries = Projects.list(home);
        assertEquals(1, entries.size());
        assertEquals(a.toAbsolutePath().normalize(), entries.getFirst().project());
        assertEquals(a.toAbsolutePath().normalize() + "\n", Files.readString(entries.getFirst().file(), StandardCharsets.UTF_8));
    }
}
