package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-65 (ADR-0028 decision 6): deletes and renames under INGOT_HOME survive a short-lived lock on
 * Windows. ING-88: the DOS read-only mark is cleared only on the file Ingot removes, only where
 * Ingot owns it, and every other name of the same file record is read-only again afterwards.
 */
class HomeFilesTest {
    @TempDir
    Path tmp;

    private final List<Long> pauses = new ArrayList<>();

    @Test
    void aTransientLockIsRetriedWithAGrowingPauseUntilTheOperationSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        String done = HomeFiles.retrying("delete", tmp.resolve("entry"), () -> {
            if (calls.incrementAndGet() < 3) {
                throw new AccessDeniedException(tmp.resolve("entry").toString());
            }
            return "deleted";
        }, true, pauses::add);
        assertEquals("deleted", done);
        assertEquals(3, calls.get());
        assertEquals(List.of(25L, 50L), pauses);
    }

    @Test
    void aSharingViolationIsRetriedToo() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HomeFiles.retrying("rename", tmp, () -> {
            if (calls.incrementAndGet() == 1) {
                throw new FileSystemException(tmp.toString(), null, "The process cannot access the file because it is being used"
                        + " by another process");
            }
            return null;
        }, true, pauses::add);
        assertEquals(2, calls.get());
    }

    @Test
    void aLockThatOutlastsTheRetriesFailsNamingTheFileAndTheLikelyHolder() {
        Path file = tmp.resolve("store").resolve("entry");
        AtomicInteger calls = new AtomicInteger();
        AccessDeniedException e = assertThrows(AccessDeniedException.class, () -> HomeFiles.retrying("delete", file, () -> {
            calls.incrementAndGet();
            throw new AccessDeniedException(file.toString());
        }, true, pauses::add));
        assertEquals(HomeFiles.PAUSES.length + 1, calls.get());
        assertTrue(e.getMessage().startsWith(file + ": cannot delete it, still in use after 7 attempts over 1575 ms"),
                e.getMessage());
        assertTrue(e.getMessage().contains("an antivirus scanner, a Gradle daemon or an IDE"), e.getMessage());
        assertInstanceOf(AccessDeniedException.class, e.getCause());
    }

    @Test
    void otherFailuresAreNeverRetried() {
        for (FileSystemException failure : List.of(new NoSuchFileException("x"), new FileAlreadyExistsException("x"))) {
            AtomicInteger calls = new AtomicInteger();
            FileSystemException e = assertThrows(FileSystemException.class, () -> HomeFiles.retrying("rename", tmp, () -> {
                calls.incrementAndGet();
                throw failure;
            }, true, pauses::add));
            assertEquals(failure, e);
            assertEquals(1, calls.get());
        }
        assertEquals(List.of(), pauses);
    }

    @Test
    void withoutRetriesTheFirstFailureIsReportedAsIs() {
        AccessDeniedException denied = new AccessDeniedException("x");
        assertEquals(denied, assertThrows(AccessDeniedException.class, () -> HomeFiles.retrying("delete", tmp, () -> {
            throw denied;
        }, false, pauses::add)));
        assertEquals(List.of(), pauses);
    }

    /**
     * A disk where the DOS read-only mark belongs to the file record, as on NTFS: names that are
     * hard links of one record share one mark, and a marked record cannot lose a name.
     */
    private static final class FakeDisk implements HomeFiles.Disk {
        final Map<Path, boolean[]> names = new HashMap<>();
        final Set<Path> links = new HashSet<>();
        final Map<Path, Path> real = new HashMap<>();
        final Set<Path> held = new HashSet<>();
        /** Names whose record refuses to be marked, as some NAS, SMB and WebDAV drives do. */
        final Set<Path> refused = new HashSet<>();
        boolean marks = true;

        boolean[] file(Path p, boolean readOnly) {
            boolean[] record = {readOnly};
            names.put(p, record);
            return record;
        }

        void link(Path name, Path existing) {
            names.put(name, names.get(existing));
        }

        @Override
        public boolean delete(Path file) throws IOException {
            boolean[] record = names.get(file);
            if (record == null) {
                return false;
            }
            if (record[0]) {
                throw new AccessDeniedException(file.toString());
            }
            if (held.contains(file)) {
                throw new FileSystemException(file.toString(), null, "being used by another process");
            }
            names.remove(file);
            return true;
        }

        @Override
        public boolean marks(Path file) {
            return marks;
        }

        @Override
        public boolean readOnly(Path file) throws IOException {
            boolean[] record = names.get(file);
            if (record == null) {
                throw new NoSuchFileException(file.toString());
            }
            return record[0];
        }

        @Override
        public void readOnly(Path file, boolean value) throws IOException {
            boolean[] record = names.get(file);
            if (record == null) {
                throw new NoSuchFileException(file.toString());
            }
            if (value && refused.contains(file)) {
                throw new FileSystemException(file.toString(), null, "The request is not supported");
            }
            record[0] = value;
        }

        @Override
        public boolean link(Path file) {
            return links.contains(file);
        }

        @Override
        public Path real(Path dir) {
            for (Map.Entry<Path, Path> j : real.entrySet()) {
                if (dir.startsWith(j.getKey())) {
                    return j.getValue().resolve(j.getKey().relativize(dir));
                }
            }
            return dir;
        }

        @Override
        public boolean exists(Path file) {
            return names.containsKey(file);
        }
    }

    private final FakeDisk disk = new FakeDisk();

    private Path home() {
        return tmp.toAbsolutePath().resolve("home");
    }

    @Test
    void aReadOnlyFileIngotOwnsIsDeletedAndTheEntryThatSharesItsRecordStaysReadOnly() throws Exception {
        Path entry = home().resolve("store/sha256/ab/cdef");
        Path tree = home().resolve("src/example.com/acme/decimal@1.0.0-0123456789ab/Rounding.java");
        Path other = home().resolve("src/example.com/acme/decimal@1.1.0-0123456789ab/Rounding.java");
        boolean[] record = disk.file(entry, true);
        disk.link(tree, entry);
        disk.link(other, entry);
        List<Path> asked = new ArrayList<>();

        assertTrue(HomeFiles.deleteClearingReadOnly(home(), tree, f -> {
            asked.add(f);
            return Optional.of(entry);
        }, disk));

        assertFalse(disk.exists(tree));
        assertTrue(record[0], "the entry and the other tree share the record, so it is read-only again");
        assertTrue(disk.readOnly(other));
        assertEquals(List.of(tree), asked, "the entry is found before the mark is cleared");
    }

    @Test
    void aFileWithoutTheMarkIsDeletedWithoutAskingForItsEntry() throws Exception {
        Path tree = home().resolve("src/t/Money.java");
        disk.file(tree, false);
        assertTrue(HomeFiles.deleteClearingReadOnly(home(), tree, f -> {
            throw new AssertionError("not asked");
        }, disk));
        assertFalse(disk.exists(tree));
    }

    @Test
    void aReadOnlyFileOutsideTheDirectoryIngotOwnsKeepsItsMark() throws Exception {
        for (Path outside : List.of(tmp.toAbsolutePath().resolve("project/Money.java"),
                home().resolve("../project/Money.java"), home())) {
            boolean[] record = disk.file(outside, true);
            AccessDeniedException e = assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteClearingReadOnly(home(),
                    outside, f -> {
                        throw new AssertionError("not asked");
                    }, disk), outside.toString());
            assertTrue(e.getMessage().contains("is not inside " + home()), e.getMessage());
            assertTrue(record[0], outside + " keeps its mark");
            assertTrue(disk.exists(outside));
        }
    }

    @Test
    void aLinkIsNeverFollowedAndADirectoryThatLeadsOutsideIsRefused() throws Exception {
        Path link = home().resolve("src/t/link.java");
        boolean[] linkRecord = disk.file(link, true);
        disk.links.add(link);
        AccessDeniedException e = assertThrows(AccessDeniedException.class,
                () -> HomeFiles.deleteClearingReadOnly(home(), link, f -> Optional.empty(), disk));
        assertTrue(e.getMessage().contains("is a symbolic link or a junction"), e.getMessage());
        assertTrue(linkRecord[0]);

        // A junction under the home that points at a project: the name is inside, the file is not.
        Path junction = home().resolve("src/junction");
        disk.real.put(junction, tmp.toAbsolutePath().resolve("project"));
        Path through = junction.resolve("Money.java");
        boolean[] record = disk.file(through, true);
        e = assertThrows(AccessDeniedException.class,
                () -> HomeFiles.deleteClearingReadOnly(home(), through, f -> Optional.empty(), disk));
        assertTrue(e.getMessage().contains("resolves through a link or a junction to " + tmp.toAbsolutePath().resolve("project")),
                e.getMessage());
        assertTrue(record[0]);
    }

    @Test
    void aDeleteThatFailsAfterTheMarkIsClearedPutsTheMarkBack() throws Exception {
        Path entry = home().resolve("store/sha256/ab/cdef");
        Path tree = home().resolve("src/t/Rounding.java");
        boolean[] record = disk.file(entry, true);
        disk.link(tree, entry);
        disk.held.add(tree);

        assertThrows(FileSystemException.class, () -> HomeFiles.deleteClearingReadOnly(home(), tree, f -> Optional.of(entry), disk));
        assertTrue(record[0], "the file and every name of its record are read-only again");
        assertTrue(disk.exists(tree));

        // Without an entry to mark again, the file itself gets its mark back.
        Path alone = home().resolve("build/" + "a".repeat(64) + "/repo/decimal-1.0.jar");
        boolean[] own = disk.file(alone, true);
        disk.held.add(alone);
        assertThrows(FileSystemException.class, () -> HomeFiles.deleteClearingReadOnly(home(), alone, HomeFiles.ALONE, disk));
        assertTrue(own[0], "a file whose delete failed is read-only again");
    }

    @Test
    void anEntryThatCannotBeFoundStillLetsTheFileGo() throws Exception {
        Path tree = home().resolve("src/t/Rounding.java");
        disk.file(tree, true);
        assertTrue(HomeFiles.deleteClearingReadOnly(home(), tree, f -> {
            throw new NoSuchFileException(f.toString());
        }, disk));
        assertFalse(disk.exists(tree));
    }

    @Test
    void whereModesReplaceTheMarkNothingIsCleared() {
        disk.marks = false;
        Path tree = home().resolve("src/t/Rounding.java");
        boolean[] record = disk.file(tree, true);
        assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteClearingReadOnly(home(), tree, f -> Optional.empty(), disk));
        assertTrue(record[0]);
    }

    @Test
    void clearingTheMarkToReplaceAFileFollowsTheSameRules() throws Exception {
        Path entry = home().resolve("store/sha256/ab/cdef");
        boolean[] record = disk.file(entry, true);
        assertTrue(HomeFiles.clearReadOnly(home().resolve("store"), entry, disk));
        assertFalse(record[0]);

        Path outside = tmp.toAbsolutePath().resolve("project/Money.java");
        boolean[] kept = disk.file(outside, true);
        assertFalse(HomeFiles.clearReadOnly(home(), outside, disk));
        assertTrue(kept[0]);
    }

    @Test
    void anEntryThatRefusesItsMarkNeverHidesTheOutcomeOfTheDelete() throws Exception {
        Path entry = home().resolve("store/sha256/ab/cdef");
        Path tree = home().resolve("src/t/Rounding.java");
        disk.file(entry, true);
        disk.link(tree, entry);
        disk.refused.add(entry);
        assertTrue(HomeFiles.deleteClearingReadOnly(home(), tree, f -> Optional.of(entry), disk), "the delete succeeded");
        assertFalse(disk.exists(tree));

        Path other = home().resolve("src/u/Rounding.java");
        disk.link(other, entry);
        disk.readOnly(other, true);
        disk.held.add(other);
        FileSystemException e = assertThrows(FileSystemException.class,
                () -> HomeFiles.deleteClearingReadOnly(home(), other, f -> Optional.of(entry), disk));
        assertTrue(e.getMessage().contains("being used by another process"), "the delete's own failure: " + e.getMessage());
        assertEquals(1, e.getSuppressed().length, "the refused mark rides along");
        assertTrue(e.getSuppressed()[0].getMessage().contains("not supported"), e.getSuppressed()[0].getMessage());
    }

    @Test
    void aVolumeThatRefusesTheMarkIsReportedOnceAndNeverFailsAWrite() throws Exception {
        List<String> warnings = new ArrayList<>();
        AtomicBoolean reported = new AtomicBoolean();
        Path a = home().resolve("store/tmp/entry-1.tmp");
        Path b = home().resolve("store/tmp/entry-2.tmp");
        disk.file(a, false);
        disk.file(b, false);
        disk.refused.add(a);
        disk.refused.add(b);

        assertFalse(HomeFiles.markReadOnly(a, warnings::add, disk, reported));
        assertFalse(HomeFiles.markReadOnly(b, warnings::add, disk, reported));
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("cannot mark files read-only on the volume " + a.getRoot()), warnings.get(0));
        assertTrue(warnings.get(0).contains("not supported"), warnings.get(0));

        Path c = home().resolve("store/tmp/entry-3.tmp");
        boolean[] record = disk.file(c, false);
        assertTrue(HomeFiles.markReadOnly(c, warnings::add, disk, reported));
        assertTrue(record[0]);
        disk.marks = false;
        assertFalse(HomeFiles.markReadOnly(c, warnings::add, disk, reported), "where modes are used, nothing is marked");
        assertEquals(1, warnings.size());
    }

    @Test
    void theEntryOfAFileIsLookedUpOnceAcrossTheAttemptsOfOneDelete() throws Exception {
        Path entry = home().resolve("store/sha256/ab/cdef");
        AtomicInteger asked = new AtomicInteger();
        HomeFiles.Sharing once = HomeFiles.once(f -> {
            asked.incrementAndGet();
            return Optional.of(entry);
        });
        Path tree = home().resolve("src/t/Rounding.java");
        for (int attempt = 0; attempt < 3; attempt++) {
            assertEquals(Optional.of(entry), once.of(tree));
        }
        assertEquals(1, asked.get());
    }

    @Test
    void onWindowsAReadOnlyFileUnderTheOwnerIsDeletedAndOneOutsideIsLeftAlone() throws Exception {
        assumeTrue(HomeFiles.marks(tmp), "the DOS read-only mark is used where POSIX modes are absent");
        Path owned = Files.createDirectories(tmp.resolve("home")).resolve("decimal-1.0.jar");
        Files.writeString(owned, "jar");
        assertTrue(HomeFiles.markReadOnly(owned, w -> {}));
        assertTrue(HomeFiles.deleteOwned(tmp.resolve("home"), owned));
        assertFalse(Files.exists(owned));

        Path outside = Files.writeString(tmp.resolve("money-1.0.jar"), "jar");
        assertTrue(HomeFiles.markReadOnly(outside, w -> {}));
        assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteOwned(tmp.resolve("home"), outside));
        assertThrows(AccessDeniedException.class, () -> HomeFiles.deleteIfExists(outside), "a plain delete never clears the mark");
        assertEquals(Boolean.TRUE, Files.getAttribute(outside, "dos:readonly"));
        Files.setAttribute(outside, "dos:readonly", false);
    }

    @Test
    void onWindowsADeleteWaitsForAFileAnotherHandleHoldsOpen() throws Exception {
        assumeTrue(HomeFiles.WINDOWS, "only Windows refuses to delete a file that is open without FILE_SHARE_DELETE");
        Path file = Files.writeString(tmp.resolve("held.jar"), "jar");
        // com.sun.nio.file.ExtendedOpenOption (jdk.unsupported), looked up by name: javac --release
        // warns about it without a lint key that could silence the warning.
        OpenOption noShareDelete = (OpenOption) Class.forName("com.sun.nio.file.ExtendedOpenOption").getField("NOSHARE_DELETE").get(null);
        FileChannel held = FileChannel.open(file, StandardOpenOption.READ, noShareDelete);
        Thread release = br.com.febasi.ingot.parallel.Threads.start(() -> {
            try {
                Thread.sleep(150);
                held.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(HomeFiles.deleteIfExists(file));
        release.join();
        assertFalse(Files.exists(file));
    }

    // ING-89: clearCopiedMark ---------------------------------------------------------------------

    @Test
    void aCopyOutsideTheHomeBecomesWritableAndAFileInsideIsRefused() throws IOException {
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path cached = Files.writeString(Files.createDirectories(home.resolve("build/x")).resolve("a.jar"), "jar");
        assertTrue(cached.toFile().setWritable(false));
        Path copy = Files.copy(cached, Files.createDirectories(tmp.resolve("app/dist/lib")).resolve("a.jar"));
        assertFalse(Files.isWritable(copy), "the copy keeps the source's mark");

        HomeFiles.clearCopiedMark(home, copy);
        assertTrue(Files.isWritable(copy), "the copy is writable");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> HomeFiles.clearCopiedMark(home, cached));
        assertTrue(e.getMessage().contains("is inside"), e.getMessage());
        assertFalse(Files.isWritable(cached), "the cached file keeps its mark");
        assertThrows(IllegalArgumentException.class, () -> HomeFiles.clearCopiedMark(home, home.resolve("build/../build/x/a.jar")));
    }

    @Test
    void aFileReachedThroughALinkIntoTheHomeIsRefused() throws IOException {
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path cached = Files.writeString(Files.createDirectories(home.resolve("build/x")).resolve("a.jar"), "jar");
        assertTrue(cached.toFile().setWritable(false));
        Path link = tmp.resolve("outside");
        try {
            Files.createSymbolicLink(link, home.resolve("build/x"));
        } catch (UnsupportedOperationException | IOException e) {
            // Windows without developer mode cannot create symbolic links.
            assumeTrue(false, "cannot create a symbolic link here: " + e);
        }

        assertThrows(IllegalArgumentException.class, () -> HomeFiles.clearCopiedMark(home, link.resolve("a.jar")));
        assertFalse(Files.isWritable(cached), "the cached file keeps its mark");
    }
}
