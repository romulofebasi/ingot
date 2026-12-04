package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Directories only the current user can read, and the owner checks that go with them, on POSIX
 * file systems and on Windows (ING-65, ADR-0028 decision 4, docs/security.md#windows).
 *
 * <p>Where the {@code posix} view is absent and the {@code acl} view is present (NTFS), a private
 * directory gets an ACL with a single entry: the current user, full control, inherited by what is
 * created inside. Entries inherited from the parent are dropped, so neither the Users group nor an
 * administrator's grant on {@code %TEMP%} reaches it. The ACL is read back, and a directory whose
 * ACL holds anything else is deleted and the call fails.
 */
public final class OwnerOnly {
    /** Administrators, LocalSystem and TrustedInstaller, as SIDs and as Windows names them in English. */
    private static final List<List<String>> SYSTEM_PRINCIPALS = List.of(
            List.of("S-1-5-32-544", "BUILTIN\\Administrators"),
            List.of("S-1-5-18", "NT AUTHORITY\\SYSTEM"),
            List.of("S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464", "NT SERVICE\\TrustedInstaller"));

    /** The rights that let a principal change a file or a directory, or its ACL. */
    private static final Set<AclEntryPermission> WRITE = EnumSet.of(AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA,
            AclEntryPermission.WRITE_NAMED_ATTRS, AclEntryPermission.DELETE_CHILD, AclEntryPermission.DELETE,
            AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER);

    private OwnerOnly() {}

    /**
     * Creates a new directory in the default temporary directory that only the current user can
     * read: mode {@code 0700} on POSIX, an ACL with only the current user where there are ACLs
     * instead, and a plain directory on a file system with neither.
     */
    public static Path createTempDirectory(String prefix) throws IOException {
        FileSystem fs = Path.of(System.getProperty("java.io.tmpdir")).getFileSystem();
        Set<String> views = fs.supportedFileAttributeViews();
        if (views.contains("posix")) {
            return Files.createTempDirectory(prefix, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        if (!views.contains("acl")) {
            return Files.createTempDirectory(prefix);
        }
        UserPrincipal me = currentUser(fs);
        List<AclEntry> only = List.of(AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(me)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build());
        // Created with the entry, so it is never more open than its parent; then the inherited entries are dropped.
        Path dir = Files.createTempDirectory(prefix, new FileAttribute<List<AclEntry>>() {
            @Override
            public String name() {
                return "acl:acl";
            }

            @Override
            public List<AclEntry> value() {
                return only;
            }
        });
        try {
            AclFileAttributeView view = Files.getFileAttributeView(dir, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            view.setAcl(only);
            List<AclEntry> actual = view.getAcl();
            if (actual.size() != 1 || actual.get(0).type() != AclEntryType.ALLOW || !actual.get(0).principal().equals(me)) {
                throw new IOException("its ACL is " + actual + " instead of the current user " + me.getName() + " alone");
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(dir);
            throw new IOException("cannot make " + dir + " private to " + me.getName() + ": " + e.getMessage(), e);
        }
        return dir;
    }

    /**
     * Why {@code p} is not trusted on a file system with ACLs (Windows), or {@code null}: it must
     * belong to the current user, to Administrators, to LocalSystem or, with {@code installer}, to
     * TrustedInstaller, and no entry of its ACL may let anyone else change it. {@code null} as well
     * where the file system has no ACLs. A failure to read the ACL is a reason.
     */
    public static String aclProblem(Path p, boolean installer) {
        AclFileAttributeView view = Files.getFileAttributeView(p, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            return null;
        }
        try {
            Set<UserPrincipal> trusted = trusted(p.getFileSystem(), installer);
            UserPrincipal owner = view.getOwner();
            if (!trusted.contains(owner)) {
                return p + " belongs to " + owner.getName() + ", not to you or an administrator";
            }
            for (AclEntry e : view.getAcl()) {
                if (e.type() != AclEntryType.ALLOW || e.flags().contains(AclEntryFlag.INHERIT_ONLY) || trusted.contains(e.principal())) {
                    continue;
                }
                if (e.permissions().stream().anyMatch(WRITE::contains)) {
                    return p + " can be changed by " + e.principal().getName();
                }
            }
            return null;
        } catch (IOException | RuntimeException e) {
            return "cannot read the owner and ACL of " + p + " (" + e.getMessage() + ")";
        }
    }

    /** The current user, Administrators, LocalSystem and, with {@code installer}, TrustedInstaller. */
    static Set<UserPrincipal> trusted(FileSystem fs, boolean installer) throws IOException {
        Set<UserPrincipal> out = new HashSet<>();
        out.add(currentUser(fs));
        UserPrincipalLookupService lookup = fs.getUserPrincipalLookupService();
        for (int i = 0; i < SYSTEM_PRINCIPALS.size(); i++) {
            if (i == 2 && !installer) {
                continue;
            }
            for (String name : SYSTEM_PRINCIPALS.get(i)) {
                try {
                    out.add(lookup.lookupPrincipalByName(name));
                    break;
                } catch (IOException | RuntimeException e) {
                    // Not known by that name; try the next one.
                }
            }
        }
        return out;
    }

    static UserPrincipal currentUser(FileSystem fs) throws IOException {
        return fs.getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
    }
}
