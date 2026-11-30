package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.freshness.Freshness;
import br.com.febasi.ingot.freshness.FreshnessRecords;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-41: {@code outdated} compares the lock with the hosts without changing anything but the
 * freshness records, records are kept by the host reads commands already make, and
 * {@code update} raises a requirement and locks.
 */
class FreshnessWatchTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String DECIMAL = "example.com/acme/decimal";

    @TempDir
    Path tmp;

    private GitFixture money;
    private GitFixture decimal;
    private Path app;
    private Path home;
    private CountingGit git;

    @BeforeEach
    void graph() throws IOException {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal 0.9.1");
        decimal.tag("v0.9.1");

        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }"));
        money.commit("money 1.4.0");
        money.tag("v1.4.0");

        app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "app"

                [dependencies]
                # money keeps the books
                "%s" = { version = "1.4.0", git = "%s" }   # pinned for the audit
                """.formatted(MONEY, money.url()));
        home = tmp.resolve("home");
        git = CountingGit.create(tmp.resolve("bin"));
        workspace().lock(false, true);
        git.reset();
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(home, git.runner(), w -> {}), Parallel.jobs(4));
    }

    private Map<String, Freshness.Report> outdated() {
        return workspace().outdated().stream().collect(Collectors.toMap(Freshness.Report::path, Function.identity()));
    }

    private String commit(GitFixture repo, String tag) {
        return repo.git("rev-parse", tag + "^{commit}").strip();
    }

    private void release(GitFixture repo, String tag) {
        repo.file("README.md", tag + "\n").commit(tag);
        repo.tag(tag);
    }

    private String read(String file) throws IOException {
        return Files.readString(app.resolve(file), StandardCharsets.UTF_8);
    }

    // outdated

    @Test
    void outdatedListsCompatibleAndMajorReleasesWithTheirDates() throws Exception {
        release(money, "v1.5.0");
        release(money, "v1.6.0-rc.1");
        release(money, "v2.0.0");
        Map<String, Freshness.Report> r = outdated();

        Freshness.Report m = r.get(MONEY);
        assertTrue(m.direct());
        assertEquals("1.4.0", m.requirement());
        assertEquals("1.5.0", m.compatible().version().toString());
        assertEquals(commit(money, "v1.5.0"), m.compatible().commit());
        assertEquals("2.0.0", m.latest().version().toString());
        assertNull(m.drift());
        assertNull(m.error());
        assertNotNull(m.lockedDate(), "the locked tag is in the mirror, so its date is known");
        assertNull(m.compatible().date(), "a release the mirror has not fetched has no date: nothing is downloaded for it");

        Freshness.Report d = r.get(DECIMAL);
        assertEquals(false, d.direct());
        assertNull(d.requirement());
        assertNull(d.compatible());
        assertNull(d.latest());
    }

    @Test
    void outdatedReadsEachHostOnceAndChangesNothingButTheRecords() throws Exception {
        release(money, "v1.5.0");
        String lock = read("ingot.lock");
        String toml = read("ingot.toml");
        outdated();

        assertEquals(List.of("ls-remote"), git.networkCalls(money.url()));
        assertEquals(List.of("ls-remote"), git.networkCalls(decimal.url()));
        assertEquals(List.of("ls-remote", "ls-remote"), git.networkCalls(), "no fetch, no clone: the mirrors are left alone");
        assertEquals(lock, read("ingot.lock"));
        assertEquals(toml, read("ingot.toml"));
        FreshnessRecords.Entry record = new FreshnessRecords(home).read(money.url()).orElseThrow();
        assertEquals(List.of("v1.4.0", "v1.5.0"), record.tags().stream().map(TaggedVersion::tag).toList());
    }

    @Test
    void aMovedTagOnASettledPackageIsReportedAsDrift() {
        String locked = commit(decimal, "v0.9.1");
        decimal.file("README.md", "rewritten\n").commit("rewritten");
        decimal.moveTag("v0.9.1");

        // The lock settles decimal, so the warm path does not see the move (ADR-0004, ING-40).
        assertTrue(workspace().lock(true, false).offline());

        Freshness.Report d = outdated().get(DECIMAL);
        assertEquals(Freshness.Drift.MOVED, d.drift());
        assertEquals(locked, d.locked().commit());
        assertEquals(commit(decimal, "v0.9.1"), d.hostCommit());
        assertNull(outdated().get(MONEY).drift());
    }

    @Test
    void aDeletedTagIsReportedAsDrift() {
        decimal.git("tag", "-d", "v0.9.1");
        Freshness.Report d = outdated().get(DECIMAL);
        assertEquals(Freshness.Drift.DELETED, d.drift());
        assertNull(d.hostCommit());
    }

    @Test
    void anUnreachableHostIsReportedWithoutFailingTheOthers() throws Exception {
        release(money, "v1.5.0");
        Files.move(decimal.directory(), tmp.resolve("gone"));
        Map<String, Freshness.Report> r = outdated();
        assertNotNull(r.get(DECIMAL).error());
        assertNull(r.get(MONEY).error());
        assertEquals("1.5.0", r.get(MONEY).compatible().version().toString());
    }

    @Test
    void outdatedNeedsALock() throws Exception {
        Files.delete(app.resolve("ingot.lock"));
        IngotException e = assertThrows(IngotException.class, this::outdated);
        assertTrue(e.getMessage().contains("run `ingot lock` first"), e.getMessage());
    }

    // records

    @Test
    void anOnlineLockKeepsARecordAndTheFastPathWritesNone() throws Exception {
        FreshnessRecords records = new FreshnessRecords(home);
        FreshnessRecords.Entry first = records.read(money.url()).orElseThrow(() -> new AssertionError("the first lock read the host"));
        assertEquals(List.of("v1.4.0"), first.tags().stream().map(TaggedVersion::tag).toList());
        assertTrue(records.read(decimal.url()).isPresent());

        release(money, "v1.5.0");
        assertTrue(workspace().lock(false, true).offline());
        assertEquals(List.of(), git.networkCalls());
        assertEquals(first, records.read(money.url()).orElseThrow(), "the warm path reads no host and so writes no record");

        workspace().lock(false, true, true);
        assertEquals(List.of("v1.4.0", "v1.5.0"), records.read(money.url()).orElseThrow().tags().stream().map(TaggedVersion::tag).toList(),
                "--refresh reads the host and keeps what it saw");
    }

    // update

    @Test
    void updateRaisesTheRequirementInPlaceAndLocks() throws Exception {
        release(money, "v1.5.0");
        release(money, "v2.0.0");
        String before = read("ingot.toml");

        Workspace.UpdateResult r = workspace().update(MONEY, null);
        assertTrue(r.changed());
        assertEquals("1.4.0", r.from());
        assertEquals("1.5.0", r.to().toString());
        assertEquals(before.replace("version = \"1.4.0\"", "version = \"1.5.0\""), read("ingot.toml"),
                "only the requirement string changes; comments and spacing stay");
        assertTrue(read("ingot.lock").contains("version = \"1.5.0\""), read("ingot.lock"));
        assertTrue(workspace().lock(true, false).offline(), "the lock is current for the new manifest");
    }

    @Test
    void updateToAnExplicitVersionCrossesAMajor() throws Exception {
        release(money, "v2.0.0");
        Workspace.UpdateResult r = workspace().update(MONEY, "v2.0.0");
        assertEquals("2.0.0", r.to().toString());
        assertTrue(read("ingot.toml").contains("version = \"2.0.0\""));
        assertThrows(IngotException.class, () -> workspace().update(MONEY, "9.9.9"), "a version the host does not have");
    }

    @Test
    void updateAtTheNewestReleaseChangesNothing() throws Exception {
        String before = read("ingot.toml");
        Workspace.UpdateResult r = workspace().update(MONEY, null);
        assertEquals(false, r.changed());
        assertEquals(before, read("ingot.toml"));
    }

    @Test
    void updateKeepsTheTagSpelling() throws Exception {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n\"" + MONEY + "\" = { tag = 'v1.4.0', git = \""
                + money.url() + "\" }\n");
        release(money, "v1.5.0");
        workspace().update(MONEY, null);
        assertTrue(read("ingot.toml").contains("tag = 'v1.5.0'"), read("ingot.toml"));
    }

    @Test
    void updateRefusesAnIndirectPackageAndARevision() throws Exception {
        IngotException indirect = assertThrows(IngotException.class, () -> workspace().update(DECIMAL, null));
        assertTrue(indirect.getMessage().contains("not a direct dependency (required by " + MONEY + " 1.4.0)"), indirect.getMessage());

        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n\"" + MONEY + "\" = { rev = \""
                + commit(money, "v1.4.0") + "\", git = \"" + money.url() + "\" }\n");
        IngotException rev = assertThrows(IngotException.class, () -> workspace().update(MONEY, null));
        assertTrue(rev.getMessage().contains("pinned by rev"), rev.getMessage());
    }

    @Test
    void aFailedLockRestoresTheManifest() throws Exception {
        money.manifest("[package]\nname = \"money\"\nbroken = true\n");
        money.commit("broken");
        money.tag("v1.5.0");
        String toml = read("ingot.toml");
        String lock = read("ingot.lock");
        assertThrows(IngotException.class, () -> workspace().update(MONEY, null));
        assertEquals(toml, read("ingot.toml"));
        assertEquals(lock, read("ingot.lock"));
    }
}
