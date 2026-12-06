package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import java.nio.file.attribute.UserPrincipalLookupService;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    /** A principal that compares by its SID, as the JDK's Windows principals do; the name is for display only. */
    private record Fake(String sid, String name) implements UserPrincipal {
        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Fake f && f.sid.equals(sid);
        }

        @Override
        public int hashCode() {
            return sid.hashCode();
        }
    }

    private static final Fake ME = new Fake("S-1-5-21-1-2-3-1001", "PC\\ana");
    private static final Fake ADMINS = new Fake("S-1-5-32-544", "VORDEFINIERT\\Administratoren");
    private static final Fake SYSTEM = new Fake("S-1-5-18", "NT-AUTORIT\u00c4T\\SYSTEM");
    private static final Fake INSTALLER = new Fake(OwnerOnly.TRUSTED_INSTALLER.sid(), "NT SERVICE\\TrustedInstaller");
    private static final Fake USERS = new Fake("S-1-5-32-545", "VORDEFINIERT\\Benutzer");

    /** A German Windows on which names do not resolve in English and SID strings do. */
    private static OwnerOnly.Lookup bySidOnly() {
        return name -> {
            for (Fake f : List.of(ADMINS, SYSTEM, INSTALLER, USERS)) {
                if (f.sid().equals(name)) {
                    return f;
                }
            }
            throw new java.nio.file.attribute.UserPrincipalNotFoundException(name);
        };
    }

    @Test
    void wellKnownPrincipalsAreFoundByTheirSidWhateverTheLanguageOfWindows() {
        Set<UserPrincipal> trusted = OwnerOnly.trusted(bySidOnly(), ME, true);
        assertEquals(Set.of(ME, ADMINS, SYSTEM, INSTALLER), trusted);
        assertEquals(Set.of(ME, ADMINS, SYSTEM), OwnerOnly.trusted(bySidOnly(), ME, false), "TrustedInstaller only for git");
        Path p = Path.of("x");
        assertNull(OwnerOnly.aclProblem(p, ADMINS, List.of(allow(SYSTEM, AclEntryPermission.WRITE_DATA)), trusted),
                "owned by Administrators, written by LocalSystem: trusted under any display name");
    }

    @Test
    void whereSidStringsDoNotResolveTheNamesThatDoNotChangeWithTheLanguageAreTried() {
        OwnerOnly.Lookup names = name -> switch (name) {
            case "SYSTEM" -> SYSTEM;
            case "BUILTIN\\Administrators" -> ADMINS;
            default -> throw new java.nio.file.attribute.UserPrincipalNotFoundException(name);
        };
        assertEquals(Set.of(ME, ADMINS, SYSTEM), OwnerOnly.trusted(names, ME, false));
    }

    private static AclEntry allow(UserPrincipal who, AclEntryPermission... rights) {
        AclEntry.Builder b = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who);
        if (rights.length > 0) {
            b.setPermissions(rights);
        }
        return b.build();
    }

    @Test
    void anOwnerOrAWriterOutsideTheTrustedSetIsAProblem() {
        Set<UserPrincipal> trusted = OwnerOnly.trusted(bySidOnly(), ME, false);
        Path p = Path.of("C:", "ingot.toml");
        assertTrue(OwnerOnly.aclProblem(p, USERS, List.of(), trusted).contains("belongs to VORDEFINIERT\\Benutzer"));
        assertTrue(OwnerOnly.aclProblem(p, ME, List.of(allow(USERS, AclEntryPermission.APPEND_DATA)), trusted)
                .contains("can be changed by VORDEFINIERT\\Benutzer"));
        assertNull(OwnerOnly.aclProblem(p, ME, List.of(allow(USERS, AclEntryPermission.READ_DATA)), trusted), "reading is fine");
    }

    @Test
    void anAllowEntryWhoseRightsTheJdkCannotNameCountsAsAWrite() {
        // GENERIC_ALL or GENERIC_WRITE alone come back from the JDK as an empty set.
        Set<UserPrincipal> trusted = OwnerOnly.trusted(bySidOnly(), ME, false);
        String problem = OwnerOnly.aclProblem(Path.of("x"), ME, List.of(allow(USERS)), trusted);
        assertTrue(problem != null && problem.contains("can be changed by"), String.valueOf(problem));
    }

    @Test
    void aDirectoryThatIsNotEmptyOnceItIsPrivateIsRefused() throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("planted"));
        OwnerOnly.requireEmpty(dir);
        Files.writeString(dir.resolve("gnupg"), "x");
        java.io.IOException e = assertThrows(java.io.IOException.class, () -> OwnerOnly.requireEmpty(dir));
        assertTrue(e.getMessage().contains("gnupg"), e.getMessage());
    }

    @Test
    void aPrivateDirectoryIsCreatedInTheGivenParentWithAFreshName() throws Exception {
        Path a = OwnerOnly.createDirectory(tmp.resolve("home/tmp"), "tag-");
        Path b = OwnerOnly.createDirectory(tmp.resolve("home/tmp"), "tag-");
        assertEquals(tmp.resolve("home/tmp"), a.getParent());
        assertTrue(!a.equals(b) && Files.isDirectory(a) && Files.isDirectory(b));
    }

    @Test
    void onWindowsEveryWellKnownPrincipalIsFound() throws Exception {
        assumeTrue(acl(tmp), "well-known principals are looked up on Windows only");
        UserPrincipalLookupService lookup = tmp.getFileSystem().getUserPrincipalLookupService();
        for (OwnerOnly.WellKnown w : List.of(OwnerOnly.ADMINISTRATORS, OwnerOnly.LOCAL_SYSTEM, OwnerOnly.TRUSTED_INSTALLER)) {
            // The JDK does not resolve SID strings (CI evidence, ING-65); a name that does is used instead.
            assertEquals(lookup.lookupPrincipalByName(w.names().stream().reduce((a, b) -> b).orElseThrow()), OwnerOnly.find(lookup::lookupPrincipalByName, w), w.sid());
        }
    }

    private static final String WHOAMI_PT_BR = String.join("\r\n",
            "\"Todos\",\"Grupo bem-conhecido\",\"S-1-1-0\",\"Grupo obrigat\u00f3rio, Habilitado por padr\u00e3o, Grupo habilitado\"",
            "\"BUILTIN\\Administradores\",\"Alias\",\"S-1-5-32-544\",\"Grupo obrigat\u00f3rio, Habilitado por padr\u00e3o,"
                    + " Grupo habilitado, Propriet\u00e1rio do grupo\"",
            "\"BUILTIN\\Usu\u00e1rios\",\"Alias\",\"S-1-5-32-545\",\"Grupo obrigat\u00f3rio\"",
            "\"AUTORIDADE NT\\Usu\u00e1rios autenticados\",\"Grupo bem-conhecido\",\"S-1-5-11\",\"Grupo obrigat\u00f3rio\"",
            "");
    private static final String WHOAMI_DE = String.join("\n",
            "\"Jeder\",\"Bekannte Gruppe\",\"S-1-1-0\",\"Verbindliche Gruppe, Standardm\u00e4\u00dfig aktiviert, Aktivierte Gruppe\"",
            "\"VORDEFINIERT\\Administratoren\",\"Alias\",\"S-1-5-32-544\",\"Verbindliche Gruppe, Gruppenbesitzer\"",
            "\"NT-AUTORIT\u00c4T\\INTERAKTIV\",\"Bekannte Gruppe\",\"S-1-5-4\",\"Verbindliche Gruppe\"");

    @Test
    void whoamiOutputGivesTheLocalizedNameOfEachGroupBySid() {
        assertEquals("BUILTIN\\Administradores", OwnerOnly.parseWhoami(WHOAMI_PT_BR).get("S-1-5-32-544"));
        assertEquals("AUTORIDADE NT\\Usu\u00e1rios autenticados", OwnerOnly.parseWhoami(WHOAMI_PT_BR).get("S-1-5-11"));
        assertEquals("VORDEFINIERT\\Administratoren", OwnerOnly.parseWhoami(WHOAMI_DE).get("S-1-5-32-544"));
        assertEquals(Map.of(), OwnerOnly.parseWhoami(""), "a failed whoami gives nothing");
        assertEquals(Map.of(), OwnerOnly.parseWhoami("ERRO: acesso negado"), "nor does an error line");
    }

    @Test
    void onAPortugueseOrGermanWindowsAdministratorsIsFoundByItsLocalizedName() {
        for (String whoami : List.of(WHOAMI_PT_BR, WHOAMI_DE)) {
            Map<String, String> localized = OwnerOnly.parseWhoami(whoami);
            String name = localized.get("S-1-5-32-544");
            // Neither the SID string nor the English name resolves, as on a non-English Windows.
            OwnerOnly.Lookup lookup = n -> switch (n) {
                case "SYSTEM" -> SYSTEM;
                default -> {
                    if (n.equals(name)) {
                        yield ADMINS;
                    }
                    throw new java.nio.file.attribute.UserPrincipalNotFoundException(n);
                }
            };
            assertEquals(Set.of(ME, ADMINS, SYSTEM), OwnerOnly.trusted(lookup, ME, false, localized), name);
            assertEquals(Set.of(ME, SYSTEM), OwnerOnly.trusted(lookup, ME, false), "without whoami Administrators stays unknown");
            assertNull(OwnerOnly.aclProblem(Path.of("C:", "Program Files", "Git"), ADMINS,
                    List.of(allow(ADMINS, AclEntryPermission.WRITE_DATA), allow(SYSTEM, AclEntryPermission.WRITE_DATA)),
                    OwnerOnly.trusted(lookup, ME, true, localized)), "Git for Windows owned by " + name + " is trusted");
        }
    }

    @Test
    void aPrivateDirectoryIsOnlyMadeInAParentNobodyElseCanChange() throws Exception {
        assumeTrue(tmp.getFileSystem().supportedFileAttributeViews().contains("posix"), "POSIX modes; ACLs are checked by aclProblem");
        Path shared = Files.createDirectories(tmp.resolve("shared"));
        Files.setPosixFilePermissions(shared, PosixFilePermissions.fromString("rwxrwxrwx"));
        java.io.IOException e = assertThrows(java.io.IOException.class, () -> OwnerOnly.createDirectory(shared, "tag-"));
        assertTrue(e.getMessage().contains("is writable by group or others"), e.getMessage());
        try (var left = Files.list(shared)) {
            assertEquals(0, left.count(), "nothing was created in it");
        }
    }

    @Test
    void onWindowsWhoamiNamesTheGroupsOfTheUser() {
        assumeTrue(acl(tmp), "whoami is read on Windows only");
        // The CI user is an administrator, so its groups include Administrators.
        assertEquals("BUILTIN\\Administrators", OwnerOnly.localizedGroups().get("S-1-5-32-544"), OwnerOnly.localizedGroups().toString());
    }

    @Test
    void elsewhereWhoamiIsNeverRun() {
        assumeTrue(!acl(tmp), "on Windows whoami is read");
        assertEquals(Map.of(), OwnerOnly.localizedGroups());
    }
}
