package br.com.febasi.ingot.freshness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Version;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The rules that decide what is newer and what drifted, and the records they read. */
class FreshnessTest {
    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);

    @TempDir
    Path home;

    private static List<TaggedVersion> tags(String... names) {
        List<TaggedVersion> out = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            out.add(new TaggedVersion(Version.fromTag(name).orElseThrow(), name, Integer.toHexString(i + 1).repeat(40).substring(0, 40)));
        }
        return out;
    }

    private static Optional<String> version(Optional<TaggedVersion> t) {
        return t.map(v -> v.version().toString());
    }

    private static LockEntry entry(String path, String version, String commit) {
        return new LockEntry(path, version, "https://" + path + ".git", version.equals("rev") ? "" : "v" + version, commit, "sha256:00",
                List.of());
    }

    @Test
    void compatibleIsTheNewestReleaseAboveTheLockWithinItsMajor() {
        List<TaggedVersion> tags = tags("v1.3.0", "v1.4.0", "v1.4.1", "v1.6.0", "v1.7.0-rc.1", "v2.0.0", "v2.1.0");
        assertEquals(Optional.of("1.6.0"), version(Freshness.compatible("1.4.0", tags)));
        assertEquals(Optional.empty(), version(Freshness.compatible("1.6.0", tags)), "the newest release is no update");
        assertEquals(Optional.empty(), version(Freshness.compatible("2.1.0", tags)));
        assertEquals(Optional.of("1.6.0"), version(Freshness.compatible("1.5.0", tags)), "the lock may name a version the host lacks");
    }

    @Test
    void preReleasesCountOnlyForALockedPreRelease() {
        List<TaggedVersion> tags = tags("v1.4.0", "v1.5.0-rc.1", "v1.5.0-rc.2");
        assertEquals(Optional.empty(), version(Freshness.compatible("1.4.0", tags)));
        assertEquals(Optional.of("1.5.0-rc.2"), version(Freshness.compatible("1.5.0-rc.1", tags)));
        assertEquals(Optional.empty(), version(Freshness.latest("0.9.0", tags("v0.9.0", "v1.0.0-rc.1"))),
                "a pre-release of a new major is not offered");
    }

    @Test
    void latestIsTheNewestReleaseOfAHigherMajor() {
        List<TaggedVersion> tags = tags("v1.4.0", "v1.6.0", "v2.0.0", "v2.1.0", "v3.0.0-rc.1");
        assertEquals(Optional.of("2.1.0"), version(Freshness.latest("1.4.0", tags)));
        assertEquals(Optional.empty(), version(Freshness.latest("2.0.0", tags)), "same major is compatible, not latest");
        assertEquals(Optional.empty(), version(Freshness.latest("2.1.0", tags)));
    }

    @Test
    void aRevisionHasNoCompatibleUpdateButSeesTheNewestRelease() {
        List<TaggedVersion> tags = tags("v1.4.0", "v2.0.0", "v2.1.0-rc.1");
        assertEquals(Optional.empty(), version(Freshness.compatible("rev", tags)));
        assertEquals(Optional.of("2.0.0"), version(Freshness.latest("rev", tags)));
    }

    @Test
    void driftComparesTheLockedTagWithTheHost() {
        List<TaggedVersion> tags = tags("v1.4.0", "v1.5.0");
        String host = tags.getFirst().commit();
        assertEquals(Optional.empty(), Freshness.drift(entry("example.com/a/b", "1.4.0", host), tags));
        assertEquals(Optional.of(Freshness.Drift.MOVED), Freshness.drift(entry("example.com/a/b", "1.4.0", A), tags));
        assertEquals(Optional.of(Freshness.Drift.DELETED), Freshness.drift(entry("example.com/a/b", "1.3.0", A), tags));
        assertEquals(Optional.empty(), Freshness.drift(entry("example.com/a/b", "rev", A), tags), "a rev has no tag to move");
    }

    @Test
    void theSummaryCountsUpdatesOfDirectPackagesAndDriftOfAll() {
        FreshnessRecords records = new FreshnessRecords(home);
        Instant now = Instant.parse("2026-11-30T12:00:00Z");
        LockEntry money = entry("example.com/acme/money", "1.4.0", A);
        LockEntry decimal = entry("example.com/acme/decimal", "0.9.1", B);
        LockEntry clock = entry("example.com/acme/clock", "1.0.0", A);
        LockEntry stale = entry("example.com/acme/stale", "1.0.0", A);
        LockEntry never = entry("example.com/acme/never", "1.0.0", A);
        records.write(money.source(), List.of(tagged("v1.4.0", A), tagged("v1.5.0", B), tagged("v2.0.0", B)), now.minusSeconds(60));
        // decimal is indirect: its newer release is not counted, its moved tag is.
        records.write(decimal.source(), List.of(tagged("v0.9.1", A), tagged("v0.9.2", A)), now.minusSeconds(60));
        // clock's record predates the locked release: a missing tag is not a deletion.
        records.write(clock.source(), List.of(tagged("v0.9.0", A)), now.minusSeconds(60));
        records.write(stale.source(), List.of(tagged("v1.0.0", A)), now.minus(Freshness.STALE_AFTER).minusSeconds(1));
        Lockfile lock = new Lockfile(List.of(clock, decimal, money, never, stale));

        Freshness.Summary s = Freshness.summary(lock, Set.of(money.path(), clock.path(), stale.path(), never.path()), records, now);
        assertEquals(new Freshness.Summary(1, 1, 1, 2), s);
    }

    @Test
    void aRecordJustInsideTheThresholdIsNotUnchecked() {
        FreshnessRecords records = new FreshnessRecords(home);
        Instant now = Instant.parse("2026-11-30T12:00:00Z");
        LockEntry e = entry("example.com/acme/money", "1.4.0", A);
        records.write(e.source(), List.of(tagged("v1.4.0", A)), now.minus(Freshness.STALE_AFTER).plusSeconds(1));
        assertTrue(Freshness.summary(new Lockfile(List.of(e)), Set.of(e.path()), records, now).isEmpty());
    }

    @Test
    void recordsRoundTripAndABrokenRecordIsIgnored() throws Exception {
        FreshnessRecords records = new FreshnessRecords(home);
        Instant at = Instant.parse("2026-11-30T12:00:00.123Z");
        String url = "https://example.com/acme/money.git";
        records.write(url, List.of(tagged("v1.5.0", B), tagged("v1.4.0", A)), at);
        FreshnessRecords.Entry e = records.read(url).orElseThrow();
        assertEquals(at, e.read());
        assertEquals(List.of("v1.4.0", "v1.5.0"), e.tags().stream().map(TaggedVersion::tag).toList(), "ascending by precedence");
        assertEquals(Optional.of(A), e.tag("v1.4.0").map(TaggedVersion::commit));
        assertEquals(Optional.empty(), records.read("https://example.com/acme/other.git"));

        try (var files = Files.list(home.resolve(FreshnessRecords.DIRECTORY))) {
            Path file = files.findFirst().orElseThrow();
            Files.writeString(file, "ingot-freshness 1\nurl " + url + "\nread soon\n");
        }
        assertEquals(Optional.empty(), records.read(url), "a corrupted record reads as absent");
    }

    private static TaggedVersion tagged(String tag, String commit) {
        return new TaggedVersion(Version.fromTag(tag).orElseThrow(), tag, commit);
    }
}
