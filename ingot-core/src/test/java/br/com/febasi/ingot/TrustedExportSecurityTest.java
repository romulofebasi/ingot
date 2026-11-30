package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-15 security review: export reads the hosts, a committed import is never used, the
 * transport is an explicit opt-in, and no symbolic link takes a write outside the project.
 */
class TrustedExportSecurityTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";
    private static final String NESTED = "src/main/java/com/acme/Decimal.java";

    @TempDir
    Path tmp;

    private GitFixture money;
    private Path worker;
    private Path bundle;
    private CountingGit git;

    @BeforeEach
    void graph() throws Exception {
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file(NESTED, "package com.acme; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.1");
        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        money.commit("money");
        money.tag("v1.4.0");
        worker = project("worker", "import");
        bundle = tmp.resolve("bundle");
        git = CountingGit.create(tmp.resolve("bin"));
        workspace(worker, "worker-home").lock(false, true);
    }

    private Path project(String name, String transport) throws IOException {
        Path dir = tmp.resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"billing\"\n"
                + (transport.isEmpty() ? "" : "transport = \"" + transport + "\"\n") + "\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        return dir;
    }

    private final List<String> warnings = new java.util.ArrayList<>();

    private Workspace workspace(Path dir, String home) {
        return new Workspace(dir, new GitSource(tmp.resolve(home), git.runner(), w -> {}), Parallel.jobs(4), warnings::add);
    }

    /** A pull-request checkout of the worker's manifest and lock, with its own cache. */
    private Path checkout(String name, String transport) throws IOException {
        Path dir = project(name, transport);
        Files.copy(worker.resolve("ingot.lock"), dir.resolve("ingot.lock"));
        return dir;
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        }
    }

    private static List<Path> list(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.sorted(Comparator.naturalOrder()).toList();
        }
    }

    @Test
    void exportReadsTheHostsAndNotAVendoredTreeWithAForgedHash() throws Exception {
        Path toml = worker.resolve("ingot.toml");
        Files.writeString(toml, Files.readString(toml).replace("transport = \"import\"", "transport = \"vendor\""));
        workspace(worker, "worker-home").vendor("ingot test");
        forge(worker, DECIMAL, "0.9.1", NESTED, "package com.acme; public class Decimal { /* backdoor */ }\n");
        assertEquals(2, workspace(worker, "worker-home").verifyVendored().size(), "offline checks agree with the forgery");

        IngotException e = assertThrows(IngotException.class, () -> workspace(worker, "worker-home").export(bundle, "ingot test"));

        assertTrue(e.getMessage().startsWith("the content of " + DECIMAL + " at commit "), e.getMessage());
        assertFalse(Files.exists(bundle));
    }

    @Test
    void aCommittedImportIsNeverUsed() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path imported = checkout("imported", "import");
        workspace(imported, "imported-home").importBundle(bundle);
        Path committed = checkout("committed", "import");
        copyTree(imported.resolve(".ingot/import"), committed.resolve(".ingot/import"));

        IngotException e = assertThrows(IngotException.class, () -> workspace(committed, "committed-home").lock(true, false));

        assertTrue(e.getMessage().startsWith(".ingot/import was not written by `ingot fetch --import` on this machine"), e.getMessage());
        assertEquals(2, workspace(imported, "imported-home").lock(true, false).sources().size(), "the real import still works");
    }

    @Test
    void anImportChangedAfterItWasRecordedIsNotUsed() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "import");
        workspace(pr, "pr-home").importBundle(bundle);
        Path record = pr.resolve(".ingot/import").resolve(Provenance.FILE_NAME);
        Files.writeString(record, Files.readString(record).replace("kind = \"export\"", "kind = \"vendor\""));

        IngotException e = assertThrows(IngotException.class, () -> workspace(pr, "pr-home").lock(true, false));

        assertTrue(e.getMessage().startsWith(".ingot/import was not written by `ingot fetch --import` on this machine"), e.getMessage());
    }

    @Test
    void aCommittedRecordThatLinksToAFifoFailsWithoutBlocking() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "import");
        workspace(pr, "pr-home").importBundle(bundle);
        Path record = pr.resolve(".ingot/import").resolve(Provenance.FILE_NAME);
        Path fifo = tmp.resolve("fifo");
        Process mkfifo = new ProcessBuilder("mkfifo", fifo.toString()).inheritIO().start();
        assertEquals(0, mkfifo.waitFor());
        Files.delete(record);
        Files.createSymbolicLink(record, fifo);

        IngotException e = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(20),
                () -> assertThrows(IngotException.class, () -> workspace(pr, "pr-home").lock(true, false)));

        assertTrue(e.getMessage().contains(".ingot/import"), e.getMessage());
    }

    @Test
    void aRecordReplacedByAFifoFailsWithoutBlocking() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "import");
        workspace(pr, "pr-home").importBundle(bundle);
        Path record = pr.resolve(".ingot/import").resolve(Provenance.FILE_NAME);
        Files.delete(record);
        Process mkfifo = new ProcessBuilder("mkfifo", record.toString()).inheritIO().start();
        assertEquals(0, mkfifo.waitFor());

        IngotException e = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(20),
                () -> assertThrows(IngotException.class, () -> workspace(pr, "pr-home").lock(true, false)));

        assertTrue(e.getMessage().contains(".ingot/import"), e.getMessage());
    }

    @Test
    void anOptInWithoutAnImportFailsLockedBuildsAndWarnsOtherwise() throws Exception {
        Path pr = checkout("pr", "import");
        warnings.clear();

        for (Runnable command : List.<Runnable>of(() -> workspace(pr, "pr-home").lock(true, false),
                () -> workspace(pr, "pr-home").fetch(), () -> workspace(pr, "pr-home").model(true))) {
            IngotException e = assertThrows(IngotException.class, command::run);
            assertTrue(e.getMessage().startsWith("ingot.toml says transport = \"import\" but .ingot/import does not exist"),
                    e.getMessage());
        }
        workspace(pr, "pr-home").lock(false, true);
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith("ingot.toml says transport = \"import\" but .ingot/import")),
                warnings.toString());
        assertEquals(2, workspace(pr, "pr-home").lock(true, false, true).sources().size(), "refresh reads git");
    }

    @Test
    void importNeedsTheOptIn() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "");

        IngotException e = assertThrows(IngotException.class, () -> workspace(pr, "pr-home").importBundle(bundle));

        assertTrue(e.getMessage().contains("transport = \"import\""), e.getMessage());
        assertFalse(Files.exists(pr.resolve(".ingot")));
    }

    @Test
    void anImportWithoutTheOptInIsRefused() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "import");
        workspace(pr, "pr-home").importBundle(bundle);
        Path toml = pr.resolve("ingot.toml");
        Files.writeString(toml, Files.readString(toml).replace("transport = \"import\"\n", ""));

        IngotException e = assertThrows(IngotException.class, () -> workspace(pr, "pr-home").lock(false, true));

        assertTrue(e.getMessage().startsWith(".ingot/import exists but ingot.toml does not opt in"), e.getMessage());
    }

    @Test
    void importRefusesASymbolicLinkForTheIngotDirectory() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "import");
        Path outside = tmp.resolve("outside");
        Files.createDirectories(outside.resolve("import"));
        Files.writeString(outside.resolve("import/precious.txt"), "keep\n");
        Files.createSymbolicLink(pr.resolve(".ingot"), outside);

        IngotException e = assertThrows(IngotException.class, () -> workspace(pr, "pr-home").importBundle(bundle));

        assertTrue(e.getMessage().startsWith(".ingot is a symbolic link"), e.getMessage());
        assertEquals("keep\n", Files.readString(outside.resolve("import/precious.txt")));
        assertEquals(List.of(outside.resolve("import")), list(outside));
    }

    @Test
    void exportRefusesATargetThatIsASymbolicLink() throws Exception {
        Path outside = tmp.resolve("outside");
        Files.createDirectories(outside);
        Files.createSymbolicLink(bundle, outside);

        IngotException e = assertThrows(IngotException.class, () -> workspace(worker, "worker-home").export(bundle, "ingot test"));

        assertTrue(e.getMessage().contains(bundle + " is a symbolic link"), e.getMessage());
        assertEquals(List.of(), list(outside));
    }

    @Test
    void importLeavesNoTemporaryTreeBehind() throws Exception {
        workspace(worker, "worker-home").export(bundle, "ingot test");
        Path pr = checkout("pr", "import");
        workspace(pr, "pr-home").importBundle(bundle);
        workspace(pr, "pr-home").importBundle(bundle);

        assertEquals(List.of(), list(pr.resolve(".ingot/tmp")));
        assertEquals(List.of(pr.resolve(".ingot/import"), pr.resolve(".ingot/tmp")), list(pr.resolve(".ingot")));
    }

    /** As in VendorSecurityTest: a backdoor whose digests, record hash, lock hash and lock digest all agree. */
    private static void forge(Path project, String pkg, String version, String file, String content) throws IOException {
        Path root = project.resolve("vendor/ingot");
        Path f = root.resolve(pkg + "@" + version).resolve(file);
        String oldDigest = ContentHash.fileDigest(Files.readAllBytes(f));
        Files.writeString(f, content);
        String newDigest = ContentHash.fileDigest(content.getBytes(StandardCharsets.UTF_8));
        Path record = root.resolve(Provenance.FILE_NAME);
        String text = Files.readString(record).replace(oldDigest + " " + file, newDigest + " " + file);
        TomlTable entry = ((List<?>) TomlParser.parse("record", text).get("package")).stream().map(TomlTable.class::cast)
                .filter(t -> t.get("path").equals(pkg)).findFirst().orElseThrow();
        ContentHash sum = new ContentHash();
        for (Object line : (List<?>) entry.get("files")) {
            String l = (String) line;
            sum.addDigest(l.substring(65), l.substring(0, 64));
        }
        String hash = (String) entry.get("hash");
        Path lockFile = project.resolve("ingot.lock");
        String oldLockDigest = Lockfile.read(project).orElseThrow().digest();
        Files.writeString(lockFile, Files.readString(lockFile).replace(hash, sum.value()));
        Lockfile lock = Lockfile.read(project).orElseThrow().withInputs(ManifestParser.read(project));
        Files.writeString(lockFile, lock.render());
        Files.writeString(record, text.replace(hash, sum.value()).replace(oldLockDigest, lock.digest()));
    }
}
