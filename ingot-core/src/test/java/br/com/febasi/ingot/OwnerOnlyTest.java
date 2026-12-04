package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-65 (ADR-0028 decision 4): private directories are readable only by the current user, with
 * POSIX modes or, on Windows, with an ACL; owner checks read the ACL where there are no modes.
 */
class OwnerOnlyTest {
    @TempDir
    Path tmp;

    private static boolean acl(Path p) {
        return !p.getFileSystem().supportedFileAttributeViews().contains("posix")
                && p.getFileSystem().supportedFileAttributeViews().contains("acl");
    }

    @Test
    void aPrivateDirectoryIsReadableByTheCurrentUserOnly() throws Exception {
        Path dir = OwnerOnly.createTempDirectory("ingot-test-");
        try {
            if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)));
                return;
            }
            assumeTrue(acl(dir), "the file system has neither POSIX modes nor ACLs");
            List<AclEntry> entries = Files.getFileAttributeView(dir, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).getAcl();
            UserPrincipal me = OwnerOnly.currentUser(dir.getFileSystem());
            assertEquals(1, entries.size(), entries.toString());
            assertEquals(me, entries.get(0).principal());
            assertEquals(AclEntryType.ALLOW, entries.get(0).type());
            assertTrue(entries.get(0).permissions().containsAll(EnumSet.of(AclEntryPermission.READ_DATA,
                    AclEntryPermission.WRITE_DATA, AclEntryPermission.DELETE_CHILD)), entries.toString());
            // What is created inside inherits the same single entry.
            Path child = Files.writeString(dir.resolve("allowed_signers"), "x");
            List<AclEntry> inherited = Files.getFileAttributeView(child, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).getAcl();
            assertEquals(1, inherited.size(), inherited.toString());
            assertEquals(me, inherited.get(0).principal());
            assertNull(OwnerOnly.aclProblem(dir, false));
        } finally {
            try (var walk = Files.walk(dir)) {
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @Test
    void onWindowsADirectoryOthersCanChangeIsNotTrusted() throws Exception {
        assumeTrue(acl(tmp), "owner checks read ACLs only where there are no POSIX modes");
        Path dir = Files.createDirectory(tmp.resolve("shared"));
        assertNull(OwnerOnly.aclProblem(dir, false), "a directory of the user's own temporary directory is trusted");
        AclFileAttributeView view = Files.getFileAttributeView(dir, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        UserPrincipal everyone = dir.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByGroupName("Everyone");
        List<AclEntry> acl = new ArrayList<>(view.getAcl());
        acl.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
                .setPermissions(AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA).build());
        view.setAcl(acl);
        String problem = OwnerOnly.aclProblem(dir, false);
        assertNotNull(problem);
        assertTrue(problem.contains("can be changed by " + everyone.getName()), problem);
    }

    @Test
    void withoutAclsNothingIsReported() throws Exception {
        assumeTrue(!acl(tmp), "a file system with ACLs is checked");
        assertNull(OwnerOnly.aclProblem(tmp, false));
    }
}
