package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.nio.file.ExtendedOpenOption;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-65 (ADR-0028 decision 6): deletes and renames under INGOT_HOME survive a short-lived lock on Windows. */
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

    @Test
    void onWindowsAReadOnlyFileIsDeletedAfterItsMarkIsCleared() throws Exception {
        assumeTrue(HomeFiles.WINDOWS, "only Windows refuses to delete a read-only file");
        Path file = Files.writeString(tmp.resolve("decimal-1.0.jar"), "jar");
        Files.setAttribute(file, "dos:readonly", true);
        assertTrue(HomeFiles.deleteIfExists(file));
        assertFalse(Files.exists(file));
    }

    @Test
    void onWindowsADeleteWaitsForAFileAnotherHandleHoldsOpen() throws Exception {
        assumeTrue(HomeFiles.WINDOWS, "only Windows refuses to delete a file that is open without FILE_SHARE_DELETE");
        Path file = Files.writeString(tmp.resolve("held.jar"), "jar");
        FileChannel held = FileChannel.open(file, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE);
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
}
