package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.file.DirectoryStream;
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
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Directories only the current user can read, and the owner checks that go with them, on POSIX
 * file systems and on Windows (ING-65, ADR-0028 decision 4, docs/security.md#windows).
 *
 * <p>A private directory is created with a random name inside a parent the caller trusts
 * ({@code INGOT_HOME}), never in a shared temporary directory. Where the {@code posix} view is
 * absent and the {@code acl} view is present (NTFS), it gets an ACL with a single entry: the current
 * user, full control, inherited by what is created inside. Entries inherited from the parent are
 * dropped, the ACL is read back, and the directory must still be empty: anything another process
 * put there before the ACL was set makes the call fail. Callers create every entry inside with
 * {@code createDirectory} and {@code CREATE_NEW}, so nothing planted is ever reused.
 */
public final class OwnerOnly {
    /** A well-known principal: its SID, then names that resolve to it, the localized one last. */
    record WellKnown(String sid, List<String> names) {}

    static final WellKnown ADMINISTRATORS = new WellKnown("S-1-5-32-544", List.of("BUILTIN\\Administrators"));
    static final WellKnown LOCAL_SYSTEM = new WellKnown("S-1-5-18", List.of("SYSTEM", "NT AUTHORITY\\SYSTEM"));
    static final WellKnown TRUSTED_INSTALLER = new WellKnown("S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464",
            List.of("NT SERVICE\\TrustedInstaller"));

    /** Looks up a principal by an account name or a SID string; the file system's lookup service, or a fake in tests. */
    @FunctionalInterface
    interface Lookup {
        UserPrincipal find(String name) throws IOException;
    }

    /** The rights that let a principal change a file or a directory, or its ACL. */
    private static final Set<AclEntryPermission> WRITE = EnumSet.of(AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA,
            AclEntryPermission.WRITE_NAMED_ATTRS, AclEntryPermission.DELETE_CHILD, AclEntryPermission.DELETE,
            AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER);

    private OwnerOnly() {}

    /**
     * Creates a new, empty directory with a random name starting with {@code prefix} in
     * {@code parent} (created when missing) that only the current user can read: mode
     * {@code 0700} on POSIX, an ACL with only the current user where there are ACLs instead, and a
     * plain directory on a file system with neither.
     *
     * @throws IOException when it cannot be made private, or when it is not empty once it is
     */
    public static Path createDirectory(Path parent, String prefix) throws IOException {
        Files.createDirectories(parent);
        Path dir = parent.resolve(prefix + Long.toHexString(ProcessHandle.current().pid()) + "-"
                + Long.toHexString(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE));
        Set<String> views = parent.getFileSystem().supportedFileAttributeViews();
        if (views.contains("posix")) {
            Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else if (views.contains("acl")) {
            restrict(dir);
        } else {
            Files.createDirectory(dir);
        }
        requireEmpty(dir);
        return dir;
    }

    /** {@link #createDirectory} in the system temporary directory, for tests and tools that need a short path. */
    public static Path createTempDirectory(String prefix) throws IOException {
        return createDirectory(Path.of(System.getProperty("java.io.tmpdir")), prefix);
    }

    private static void restrict(Path dir) throws IOException {
        UserPrincipal me = currentUser(dir.getFileSystem());
        List<AclEntry> only = List.of(AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(me)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build());
        // Created with the entry, so it is never more open than its parent; then the inherited entries are dropped.
        Files.createDirectory(dir, new FileAttribute<List<AclEntry>>() {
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
            HomeFiles.deleteIfExists(dir);
            throw new IOException("cannot make " + dir + " private to " + me.getName() + ": " + e.getMessage(), e);
        }
    }

    /** Fails, leaving {@code dir} in place for inspection, when anything is inside it. */
    static void requireEmpty(Path dir) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            Iterator<Path> first = entries.iterator();
            if (first.hasNext()) {
                throw new IOException(dir + " was changed by another process before it was made private: it holds "
                        + first.next().getFileName() + "; Ingot does not use it");
            }
        }
    }

    /**
     * Why {@code p} is not trusted on a file system with ACLs (Windows), or {@code null}: it must
     * belong to the current user, to Administrators, to LocalSystem or, with {@code installer}, to
     * TrustedInstaller, and no entry of its ACL may let anyone else change it. An entry that allows
     * nothing the JDK can name (rights such as {@code GENERIC_ALL} it drops) counts as a write.
     * {@code null} as well where the file system has no ACLs. A failure to read the ACL is a reason.
     */
    public static String aclProblem(Path p, boolean installer) {
        AclFileAttributeView view = Files.getFileAttributeView(p, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            return null;
        }
        try {
            Set<UserPrincipal> trusted = trusted(p.getFileSystem().getUserPrincipalLookupService()::lookupPrincipalByName,
                    currentUser(p.getFileSystem()), installer);
            return aclProblem(p, view.getOwner(), view.getAcl(), trusted);
        } catch (IOException | RuntimeException e) {
            return "cannot read the owner and ACL of " + p + " (" + e.getMessage() + ")";
        }
    }

    /** {@link #aclProblem(Path, boolean)} on an owner and ACL already read. */
    static String aclProblem(Path p, UserPrincipal owner, List<AclEntry> acl, Set<UserPrincipal> trusted) {
        if (!trusted.contains(owner)) {
            return p + " belongs to " + owner.getName() + ", not to you or an administrator";
        }
        for (AclEntry e : acl) {
            if (e.type() != AclEntryType.ALLOW || e.flags().contains(AclEntryFlag.INHERIT_ONLY) || trusted.contains(e.principal())) {
                continue;
            }
            if (e.permissions().isEmpty() || e.permissions().stream().anyMatch(WRITE::contains)) {
                return p + " can be changed by " + e.principal().getName();
            }
        }
        return null;
    }

    /**
     * {@code me}, Administrators, LocalSystem and, with {@code installer}, TrustedInstaller.
     * Principals compare by SID, so a localized display name never matters once a principal is
     * found. Each is looked up by its SID string first, then by names that do not change with the
     * language of Windows ({@code SYSTEM}, {@code NT SERVICE\TrustedInstaller}), and by its English
     * name last. The JDK's lookup does not resolve SID strings today, so on a Windows in another
     * language Administrators may stay unknown: a file it owns is then refused, never trusted.
     */
    static Set<UserPrincipal> trusted(Lookup lookup, UserPrincipal me, boolean installer) {
        Set<UserPrincipal> out = new HashSet<>();
        out.add(me);
        List<WellKnown> wellKnown = installer ? List.of(ADMINISTRATORS, LOCAL_SYSTEM, TRUSTED_INSTALLER)
                : List.of(ADMINISTRATORS, LOCAL_SYSTEM);
        for (WellKnown w : wellKnown) {
            UserPrincipal found = find(lookup, w);
            if (found != null) {
                out.add(found);
            }
        }
        return out;
    }

    /** The principal of {@code w}, or {@code null} when none of its forms resolves. */
    static UserPrincipal find(Lookup lookup, WellKnown w) {
        List<String> forms = new ArrayList<>();
        forms.add(w.sid());
        forms.addAll(w.names());
        for (String form : forms) {
            try {
                UserPrincipal p = lookup.find(form);
                if (p != null) {
                    return p;
                }
            } catch (IOException | RuntimeException e) {
                // Not known in this form; try the next one.
            }
        }
        return null;
    }

    /**
     * The user Ingot runs as: the account {@code user.name} qualified by {@code USERDOMAIN} where Windows sets it, so a
     * domain account is never confused with a local one of the same name, else {@code user.name}.
     */
    static UserPrincipal currentUser(FileSystem fs) throws IOException {
        UserPrincipalLookupService lookup = fs.getUserPrincipalLookupService();
        String user = System.getProperty("user.name");
        String domain = System.getenv("USERDOMAIN");
        if (domain != null && !domain.isBlank()) {
            try {
                return lookup.lookupPrincipalByName(domain + "\\" + user);
            } catch (IOException | RuntimeException e) {
                // A local account on a machine whose USERDOMAIN names it; fall back to the plain name.
            }
        }
        return lookup.lookupPrincipalByName(user);
    }
}
