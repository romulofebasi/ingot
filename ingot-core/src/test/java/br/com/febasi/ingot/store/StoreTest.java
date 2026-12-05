package br.com.febasi.ingot.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.hash.ContentHash;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** ING-31: the content-addressed store and the ways a file is placed from it. */
class StoreTest {
    private static final byte[] MONEY = "package com.acme; public class Money {}\n".getBytes(StandardCharsets.UTF_8);
    private static final String MONEY_DIGEST = ContentHash.fileDigest(MONEY);

    @TempDir
    Path tmp;

    private final List<String> warnings = new ArrayList<>();

    private Store store(Store.Mode mode) {
        return new Store(tmp.resolve("home/store"), mode, warnings::add);
    }

    private Store store(Store.Mode mode, Store.Ops ops) {
        return new Store(tmp.resolve("home/store"), mode, warnings::add, ops);
    }

    private Path target(String name) throws IOException {
        Path p = tmp.resolve("trees").resolve(name);
        Files.createDirectories(p.getParent());
        return p;
    }

    private static Object inode(Path p) throws IOException {
        return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    /**
     * Whether modes can be checked. Windows has no POSIX modes: there tree files and entries carry
     * the DOS read-only mark instead and are never executable (ING-88, docs/store.md#windows).
     */
    private static final boolean POSIX = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private static Set<PosixFilePermission> perms(Path p) throws IOException {
        return Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS);
    }

    /** Whether {@code p} cannot be written: mode without any write bit, or the DOS read-only mark. */
    private static boolean readOnly(Path p) throws IOException {
        if (POSIX) {
            Set<PosixFilePermission> perms = perms(p);
            return !perms.contains(PosixFilePermission.OWNER_WRITE) && !perms.contains(PosixFilePermission.GROUP_WRITE)
                    && !perms.contains(PosixFilePermission.OTHERS_WRITE);
        }
        return Boolean.TRUE.equals(Files.getAttribute(p, "dos:readonly", LinkOption.NOFOLLOW_LINKS));
    }

    /** What a tool that "makes the file writable" does: a write bit, or the DOS mark cleared. */
    private static void writable(Path p) throws IOException {
        if (POSIX) {
            Files.setPosixFilePermissions(p, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } else {
            Files.setAttribute(p, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK"})
    void anEntryLivesUnderItsDigestAndIsReadOnly(Store.Mode mode) throws IOException {
        Store s = store(mode);
        Path t = target("Money.java");
        assertEquals(mode == Store.Mode.CLONE ? Store.Link.CLONE : Store.Link.HARDLINK, s.place(MONEY, MONEY_DIGEST, t, false));

        Path entry = tmp.resolve("home/store/sha256").resolve(MONEY_DIGEST.substring(0, 2)).resolve(MONEY_DIGEST.substring(2));
        assertEquals(entry, s.entry(MONEY_DIGEST));
        assertArrayEquals(MONEY, Files.readAllBytes(entry));
        assertArrayEquals(MONEY, Files.readAllBytes(t));
        for (Path p : List.of(entry, t)) {
            assertTrue(readOnly(p), p + " must be read-only");
            if (POSIX) {
                assertFalse(perms(p).contains(PosixFilePermission.OWNER_EXECUTE), p + " must not be executable, was " + perms(p));
            }
        }
        assertEquals(new Store.Usage(1, MONEY.length, 0), s.usage());
    }

    @Test
    void hardLinksShareOneInodePerContent() throws IOException {
        Store s = store(Store.Mode.HARDLINK);
        Path a = target("v1/Money.java");
        Path b = target("v2/Money.java");
        s.place(MONEY, MONEY_DIGEST, a, false);
        s.place(MONEY, MONEY_DIGEST, b, false);
        assertEquals(inode(s.entry(MONEY_DIGEST)), inode(a));
        assertEquals(inode(a), inode(b), "the second tree links the same entry");
        assertEquals(1, s.usage().entries());
    }

    @Test
    void clonesKeepOneEntryAndIndependentFiles() throws IOException {
        Store s = store(Store.Mode.CLONE);
        Path a = target("v1/Money.java");
        Path b = target("v2/Money.java");
        assertEquals(Store.Link.CLONE, s.place(MONEY, MONEY_DIGEST, a, false));
        assertEquals(Store.Link.CLONE, s.place(MONEY, MONEY_DIGEST, b, false));
        assertEquals(1, s.usage().entries());
        if (inode(a) != null) {
            // Windows has no file key to compare.
            assertNotEquals(inode(a), inode(b));
            assertNotEquals(inode(s.entry(MONEY_DIGEST)), inode(a));
        }

        // A tool that makes a cloned file writable and edits it changes that file only.
        writable(a);
        Files.writeString(a, "edited\n");
        assertArrayEquals(MONEY, Files.readAllBytes(b));
        assertArrayEquals(MONEY, Files.readAllBytes(s.entry(MONEY_DIGEST)));
    }

    @Test
    void aWriteThroughAHardLinkReachesTheEntryAndIsRepairedOnItsNextUse() throws IOException {
        Store s = store(Store.Mode.HARDLINK);
        Path a = target("v1/Money.java");
        s.place(MONEY, MONEY_DIGEST, a, false);
        // The residual risk of hard links (docs/store.md): the inode is shared.
        writable(a);
        Files.writeString(a, "edited\n");
        assertEquals("edited\n", Files.readString(s.entry(MONEY_DIGEST)));

        Path b = target("v2/Money.java");
        s.place(MONEY, MONEY_DIGEST, b, false);
        assertArrayEquals(MONEY, Files.readAllBytes(b), "a damaged entry is never linked into a new tree");
        assertArrayEquals(MONEY, Files.readAllBytes(s.entry(MONEY_DIGEST)), "the entry is written again");
        assertTrue(warnings.stream().anyMatch(w -> w.contains(MONEY_DIGEST) && w.contains("did not match")), warnings.toString());
    }

    @Test
    void copiesKeepNoEntry() throws IOException {
        Store s = store(Store.Mode.COPY);
        Path t = target("Money.java");
        assertEquals(Store.Link.COPY, s.place(MONEY, MONEY_DIGEST, t, false));
        assertArrayEquals(MONEY, Files.readAllBytes(t));
        assertTrue(readOnly(t), "a copy keeps its own mark");
        assertFalse(Files.exists(s.entry(MONEY_DIGEST)), "copying keeps the old layout: no second copy of every file");
        assertEquals(new Store.Usage(0, 0, 0), s.usage());
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK", "COPY"})
    void theExecutableBitBelongsToTheTreeFileNotToTheEntry(Store.Mode mode) throws IOException {
        Store s = store(mode);
        byte[] script = "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8);
        String digest = ContentHash.fileDigest(script);
        Path exec = target("bin/run.sh");
        Path plain = target("docs/run.sh.txt");
        s.place(script, digest, exec, true);
        s.place(script, digest, plain, false);

        if (POSIX) {
            assertTrue(perms(exec).contains(PosixFilePermission.OWNER_EXECUTE), "executable in the tree: " + perms(exec));
            assertFalse(perms(exec).contains(PosixFilePermission.OWNER_WRITE));
            assertFalse(perms(plain).contains(PosixFilePermission.OWNER_EXECUTE), "same content, not executable: " + perms(plain));
        }
        assertArrayEquals(script, Files.readAllBytes(exec));
        if (mode != Store.Mode.COPY && POSIX) {
            assertFalse(perms(s.entry(digest)).contains(PosixFilePermission.OWNER_EXECUTE), "entries are never executable");
            assertNotEquals(inode(s.entry(digest)), inode(exec), "an executable file never shares the entry's inode");
        }
    }

    @Test
    void aDamagedEntryThatIsReadOnlyAgainIsStillReplaced() throws IOException {
        Store s = store(Store.Mode.HARDLINK);
        Path a = target("v1/Money.java");
        s.place(MONEY, MONEY_DIGEST, a, false);
        writable(a);
        Files.writeString(a, "edited\n");
        // The tool that wrote put the mark back: on Windows a rename cannot replace a marked file.
        Store.readOnly(a, false, w -> {});

        Path b = target("v2/Money.java");
        assertEquals(Store.Link.HARDLINK, s.place(MONEY, MONEY_DIGEST, b, false));
        assertArrayEquals(MONEY, Files.readAllBytes(s.entry(MONEY_DIGEST)), "the entry is written again");
        assertArrayEquals(MONEY, Files.readAllBytes(b));
        assertTrue(readOnly(s.entry(MONEY_DIGEST)));
        assertTrue(readOnly(b));
    }

    @Test
    void anEntryMadeWritableIsReadOnlyAgainWhenItIsNextUsed() throws IOException {
        Store s = store(Store.Mode.HARDLINK);
        Path a = target("v1/Money.java");
        s.place(MONEY, MONEY_DIGEST, a, false);
        writable(s.entry(MONEY_DIGEST));
        assertFalse(readOnly(a), "a hard link shares the mode, or the DOS mark, with its entry");

        s.place(MONEY, MONEY_DIGEST, target("v2/Money.java"), false);
        assertTrue(readOnly(s.entry(MONEY_DIGEST)));
        assertTrue(readOnly(a), "and so every tree linked to it is read-only again");
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK", "COPY"})
    void theSharingEntryOfATreeFileIsTheEntryOfItsContent(Store.Mode mode) throws IOException {
        Store s = store(mode);
        Path t = target("Money.java");
        s.place(MONEY, MONEY_DIGEST, t, false);
        if (mode == Store.Mode.COPY) {
            assertEquals(java.util.Optional.empty(), s.sharing(t), "a copy has no entry");
        } else {
            assertEquals(java.util.Optional.of(s.entry(MONEY_DIGEST)), s.sharing(t));
        }
        Path other = Files.writeString(target("Other.java"), "other\n");
        assertEquals(java.util.Optional.empty(), s.sharing(other), "content the store does not hold");
        assertEquals(java.util.Optional.empty(), s.sharing(target("missing")));
    }

    @Test
    void anInterruptedWriteLeavesNoEntry() throws IOException {
        AtomicInteger writes = new AtomicInteger();
        Store.Ops defaults = Store.defaultOps();
        Store.Ops crashing = new Store.Ops() {
            @Override
            public void write(Path file, byte[] content, boolean executable) throws IOException {
                if (writes.getAndIncrement() == 0) {
                    Files.write(file, Arrays.copyOf(content, content.length / 2));
                    throw new IOException("No space left on device");
                }
                defaults.write(file, content, executable);
            }

            @Override
            public void clone(Path entry, Path target) throws IOException {
                defaults.clone(entry, target);
            }

            @Override
            public void link(Path entry, Path target) throws IOException {
                defaults.link(entry, target);
            }
        };
        Store s = store(Store.Mode.HARDLINK, crashing);
        Path t = target("Money.java");
        assertThrows(IOException.class, () -> s.place(MONEY, MONEY_DIGEST, t, false));
        assertFalse(Files.exists(s.entry(MONEY_DIGEST)), "half a file is never visible under its digest");
        assertEquals(new Store.Usage(0, 0, 0), s.usage(), "the temporary file is removed");

        assertEquals(Store.Link.HARDLINK, s.place(MONEY, MONEY_DIGEST, t, false));
        assertArrayEquals(MONEY, Files.readAllBytes(s.entry(MONEY_DIGEST)));
    }

    @Test
    void aWriterKilledMidWayLeavesOnlyATemporaryFileThatPruneRemoves() throws IOException {
        Store s = store(Store.Mode.CLONE);
        s.place(MONEY, MONEY_DIGEST, target("Money.java"), false);
        // What a process killed before its rename leaves behind.
        Path leftover = tmp.resolve("home/store/tmp/entry-123.tmp");
        Files.createDirectories(leftover.getParent());
        Files.write(leftover, Arrays.copyOf(MONEY, 7));
        assertEquals(new Store.Usage(1, MONEY.length, 1), s.usage());

        Store.Removed removed = s.retain(Set.of(MONEY_DIGEST), Instant.now().plusSeconds(60));
        assertEquals(new Store.Removed(0, 0, 1), removed);
        assertFalse(Files.exists(leftover));
        assertTrue(Files.exists(s.entry(MONEY_DIGEST)));
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK"})
    void concurrentWritersOfOneEntryAgree(Store.Mode mode) throws Exception {
        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Path>> done = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                Path t = target("v" + i + "/Money.java");
                // One store per thread, as separate processes would have.
                Store s = store(mode);
                done.add(pool.submit(() -> {
                    start.await();
                    s.place(MONEY, MONEY_DIGEST, t, false);
                    return t;
                }));
            }
            start.countDown();
            for (Future<Path> f : done) {
                assertArrayEquals(MONEY, Files.readAllBytes(f.get()));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(new Store.Usage(1, MONEY.length, 0), store(mode).usage());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    /** Default operations except the ones a test replaces. */
    private static Store.Ops failing(boolean clone, boolean link, AtomicInteger calls) {
        Store.Ops defaults = Store.defaultOps();
        return new Store.Ops() {
            @Override
            public void write(Path file, byte[] content, boolean executable) throws IOException {
                defaults.write(file, content, executable);
            }

            @Override
            public void clone(Path entry, Path target) throws IOException {
                if (clone) {
                    calls.incrementAndGet();
                    Files.write(target, new byte[] {1, 2});
                    throw new IOException("Operation not supported");
                }
                defaults.clone(entry, target);
            }

            @Override
            public void link(Path entry, Path target) throws IOException {
                if (link) {
                    calls.incrementAndGet();
                    throw new UnsupportedOperationException("hard links are not supported");
                }
                defaults.link(entry, target);
            }
        };
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK"})
    void aSecondWriterOfANewEntryKeepsTheOneAnotherWriterPublishedWithoutWaiting(Store.Mode mode) throws IOException {
        Path first = target("v1/Money.java");
        Store.Ops defaults = Store.defaultOps();
        AtomicInteger writes = new AtomicInteger();
        Store.Ops racing = new Store.Ops() {
            @Override
            public void write(Path file, byte[] content, boolean executable) throws IOException {
                defaults.write(file, content, executable);
                if (writes.getAndIncrement() == 0) {
                    // Another process publishes the same entry, read-only, between this write and its rename.
                    store(mode).place(content, MONEY_DIGEST, first, false);
                }
            }

            @Override
            public void clone(Path entry, Path target) throws IOException {
                defaults.clone(entry, target);
            }

            @Override
            public void link(Path entry, Path target) throws IOException {
                defaults.link(entry, target);
            }
        };
        Store s = store(mode, racing);
        Path second = target("v2/Money.java");
        long started = System.nanoTime();
        assertEquals(mode == Store.Mode.CLONE ? Store.Link.CLONE : Store.Link.HARDLINK, s.place(MONEY, MONEY_DIGEST, second, false));
        long millis = (System.nanoTime() - started) / 1_000_000;

        assertTrue(millis < 1000, "no retries against the other writer's read-only entry: " + millis + " ms");
        if (mode == Store.Mode.HARDLINK) {
            assertTrue(Files.isSameFile(s.entry(MONEY_DIGEST), first), "the entry the other writer published is kept, not replaced");
        }
        assertArrayEquals(MONEY, Files.readAllBytes(second));
        assertTrue(readOnly(s.entry(MONEY_DIGEST)));
        assertEquals(new Store.Usage(1, MONEY.length, 0), s.usage(), "the temporary file of the second writer is removed");
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK"})
    void aStrategyThatFailsFallsBackToACopyOnceAndForAll(Store.Mode mode) throws IOException {
        AtomicInteger calls = new AtomicInteger();
        Store s = store(mode, failing(mode == Store.Mode.CLONE, mode == Store.Mode.HARDLINK, calls));
        for (int i = 0; i < 3; i++) {
            Path t = target("v" + i + "/Money.java");
            assertEquals(Store.Link.COPY, s.place(MONEY, MONEY_DIGEST, t, false));
            assertArrayEquals(MONEY, Files.readAllBytes(t), "a partial clone is replaced by the copy");
            if (POSIX) {
                assertFalse(perms(t).contains(PosixFilePermission.OWNER_WRITE));
            }
        }
        assertEquals(1, calls.get(), "the failing strategy is tried once per store");
        assertEquals(Store.Link.COPY, s.link());
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.getFirst().contains("copies"), warnings.getFirst());
    }

    @ParameterizedTest
    @EnumSource(value = Store.Mode.class, names = {"CLONE", "HARDLINK"})
    void anEntryPrunedBeforeItIsLinkedIsWrittenAgain(Store.Mode mode) throws IOException {
        Store.Ops defaults = Store.defaultOps();
        AtomicInteger calls = new AtomicInteger();
        Store.Ops racing = new Store.Ops() {
            @Override
            public void write(Path file, byte[] content, boolean executable) throws IOException {
                defaults.write(file, content, executable);
            }

            @Override
            public void clone(Path entry, Path target) throws IOException {
                if (calls.getAndIncrement() == 0) {
                    // As prune deletes it: the entry is read-only on Windows too (ING-88).
                    HomeFiles.deleteOwned(tmp, entry);
                }
                defaults.clone(entry, target);
            }

            @Override
            public void link(Path entry, Path target) throws IOException {
                if (calls.getAndIncrement() == 0) {
                    // As prune deletes it: the entry is read-only on Windows too (ING-88).
                    HomeFiles.deleteOwned(tmp, entry);
                }
                defaults.link(entry, target);
            }
        };
        Store s = store(mode, racing);
        Path t = target("Money.java");
        Store.Link expected = mode == Store.Mode.CLONE ? Store.Link.CLONE : Store.Link.HARDLINK;
        assertEquals(expected, s.place(MONEY, MONEY_DIGEST, t, false));
        assertArrayEquals(MONEY, Files.readAllBytes(t));
        assertTrue(Files.exists(s.entry(MONEY_DIGEST)));
        assertTrue(warnings.isEmpty(), "a concurrent prune is not a failure: " + warnings);
    }

    @Test
    void retainDeletesOnlyOldEntriesOutsideTheSet() throws IOException {
        Store s = store(Store.Mode.CLONE);
        byte[] other = "other\n".getBytes(StandardCharsets.UTF_8);
        byte[] recent = "recent\n".getBytes(StandardCharsets.UTF_8);
        s.place(MONEY, MONEY_DIGEST, target("a"), false);
        s.place(other, ContentHash.fileDigest(other), target("b"), false);
        s.place(recent, ContentHash.fileDigest(recent), target("c"), false);
        Instant cutoff = Instant.now().minusSeconds(3600);
        for (byte[] old : List.of(MONEY, other)) {
            Files.setLastModifiedTime(s.entry(ContentHash.fileDigest(old)), FileTime.from(cutoff.minusSeconds(60)));
        }

        Store.Removed removed = s.retain(Set.of(MONEY_DIGEST), cutoff);
        assertEquals(new Store.Removed(1, other.length, 0), removed);
        assertTrue(Files.exists(s.entry(MONEY_DIGEST)), "referenced");
        assertFalse(Files.exists(s.entry(ContentHash.fileDigest(other))), "unreferenced and old");
        assertTrue(Files.exists(s.entry(ContentHash.fileDigest(recent))), "unreferenced but written within the grace period");
    }

    @Test
    void theModeComesFromTheEnvironment() {
        assertEquals(Store.Mode.AUTO, Store.forHome(tmp, Map.of(), w -> {}).mode());
        assertEquals(Store.Mode.AUTO, Store.forHome(tmp, Map.of(Store.ENVIRONMENT, " "), w -> {}).mode());
        assertEquals(Store.Mode.HARDLINK, Store.forHome(tmp, Map.of(Store.ENVIRONMENT, "hardlink"), w -> {}).mode());
        assertEquals(Store.Mode.CLONE, Store.forHome(tmp, Map.of(Store.ENVIRONMENT, "Clone"), w -> {}).mode());
        assertEquals(Store.Mode.COPY, Store.forHome(tmp, Map.of(Store.ENVIRONMENT, "copy"), w -> {}).mode());
        assertEquals(tmp.resolve("store"), Store.forHome(tmp, Map.of(), w -> {}).root());
        IngotException e = assertThrows(IngotException.class, () -> Store.forHome(tmp, Map.of(Store.ENVIRONMENT, "symlink"), w -> {}));
        assertTrue(e.getMessage().contains(Store.ENVIRONMENT), e.getMessage());
    }

    @Test
    void autoClonesOnApfsHardLinksOnLinuxFileSystemsAndNtfsAndCopiesElsewhere() {
        assertEquals(Store.Link.CLONE, Store.autoLink("apfs"));
        for (String linux : new String[] {"ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "f2fs", "overlay", "tmpfs", "EXT4"}) {
            assertEquals(Store.Link.HARDLINK, Store.autoLink(linux), linux);
        }
        // ING-65 (ADR-0028 decision 7): NTFS, as Windows names it, hard-links; FAT and ReFS copy.
        assertEquals(Store.Link.HARDLINK, Store.autoLink("NTFS"));
        for (String other : new String[] {"FAT32", "FAT", "exFAT", "ReFS", "msdos", "vfat", "exfat", "hfs", "nfs", "smbfs", "fuse",
            ""}) {
            assertEquals(Store.Link.COPY, Store.autoLink(other), other);
        }
    }

    @Test
    void autoUsesTheFileSystemOfTheStore() throws IOException {
        Store s = store(Store.Mode.AUTO);
        Path t = target("Money.java");
        Files.createDirectories(tmp.resolve("home"));
        Store.Link expected = Store.autoLink(Files.getFileStore(tmp.resolve("home")).type());
        assertEquals(expected, s.place(MONEY, MONEY_DIGEST, t, false));
        assertEquals(expected, s.link());
        assertEquals(expected == Store.Link.COPY ? 0 : 1, s.usage().entries());
        try (Stream<Path> files = Files.list(t.getParent())) {
            assertEquals(1, files.count());
        }
    }
}
