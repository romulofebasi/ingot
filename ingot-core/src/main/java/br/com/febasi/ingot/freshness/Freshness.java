package br.com.febasi.ingot.freshness;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * How a locked package compares with the tags its host has (docs/freshness.md, ADR-0015):
 * the newer releases the package could move to, and integrity drift, a locked tag the host
 * has moved or deleted. The same rules serve {@code ingot outdated}, which reads the hosts,
 * and the hints and editor diagnostics, which read only the {@link FreshnessRecords}.
 */
public final class Freshness {
    /** A package whose host was not read for this long is reported as unchecked by the hints. */
    public static final Duration STALE_AFTER = Duration.ofDays(14);

    /** What happened on the host to the tag a lock entry records. */
    public enum Drift {
        /** The tag names another commit than {@code ingot.lock}. */
        MOVED,
        /** The host no longer has the tag. */
        DELETED
    }

    /** A release a package could move to. {@code date} is {@code null} when it is not known without a download. */
    public record Release(Version version, String tag, String commit, Instant date) {}

    /**
     * The freshness of one locked package.
     *
     * @param direct the root manifest requires it (dependencies or dev-dependencies)
     * @param requirement the root requirement as written ({@code 1.4.0}, {@code rev <commit>}), {@code null} when not direct
     * @param lockedDate when the locked tag was created, {@code null} when not known
     * @param compatible the newest release within the locked major, above the locked version
     * @param latest the newest release of a higher major
     * @param drift what happened to the locked tag on the host, {@code null} when nothing did
     * @param hostCommit the commit the host's tag names now, for {@link Drift#MOVED}
     * @param error why the host could not be read; every other host field is then {@code null}
     */
    public record Report(String path, String source, boolean direct, String requirement, LockEntry locked, Instant lockedDate,
            Release compatible, Release latest, Drift drift, String hostCommit, String error) {}

    /**
     * What the records say about one lock, for the one-line hint.
     *
     * @param compatible direct packages with a newer release within their locked major
     * @param major direct packages with a release of a higher major; a {@code rev} pin is a
     *     deliberate choice and counts in neither
     * @param moved packages whose locked tag named another commit at the last host read
     * @param unchecked packages whose host was not read for {@link #STALE_AFTER}, or never
     */
    public record Summary(int compatible, int major, int moved, int unchecked) {
        public boolean isEmpty() {
            return compatible == 0 && major == 0 && moved == 0 && unchecked == 0;
        }
    }

    private Freshness() {}

    /**
     * The newest release above {@code locked} within its major. Pre-releases count only when
     * {@code locked} is itself a pre-release. A {@code rev} pin has none.
     */
    public static Optional<TaggedVersion> compatible(String locked, List<TaggedVersion> tags) {
        if (isRevision(locked)) {
            return Optional.empty();
        }
        Optional<Version> v = Version.tryParse(locked);
        if (v.isEmpty()) {
            return Optional.empty();
        }
        Version l = v.get();
        return newest(tags, t -> t.version().major() == l.major() && t.version().compareTo(l) > 0
                && (!t.version().isPreRelease() || l.isPreRelease()));
    }

    /**
     * The newest release of a higher major than {@code locked}, never a pre-release. For a
     * {@code rev} pin, the newest release of any major.
     */
    public static Optional<TaggedVersion> latest(String locked, List<TaggedVersion> tags) {
        if (isRevision(locked)) {
            return newest(tags, t -> !t.version().isPreRelease());
        }
        Optional<Version> v = Version.tryParse(locked);
        if (v.isEmpty()) {
            return Optional.empty();
        }
        long major = v.get().major();
        return newest(tags, t -> t.version().major() > major && !t.version().isPreRelease());
    }

    /** The tag {@code e} records as the host has it, when it moved or was deleted; empty otherwise and for a {@code rev}. */
    public static Optional<Drift> drift(LockEntry e, List<TaggedVersion> tags) {
        if (e.tag().isEmpty() || isRevision(e.version())) {
            return Optional.empty();
        }
        Optional<TaggedVersion> host = tags.stream().filter(t -> t.tag().equals(e.tag())).findFirst();
        if (host.isEmpty()) {
            return Optional.of(Drift.DELETED);
        }
        return host.get().commit().equals(e.commit()) ? Optional.empty() : Optional.of(Drift.MOVED);
    }

    /**
     * Summarizes {@code lock} from the records alone, without contacting any host. A tag
     * missing from a record is not counted as deleted: the lock may name a release published
     * after the read. {@code direct} holds the paths the root manifest requires.
     */
    public static Summary summary(Lockfile lock, Set<String> direct, FreshnessRecords records, Instant now) {
        int compatible = 0;
        int major = 0;
        int moved = 0;
        int unchecked = 0;
        Instant staleBefore = now.minus(STALE_AFTER);
        for (LockEntry e : lock.entries()) {
            Optional<FreshnessRecords.Entry> record = records.read(e.source());
            if (record.isEmpty() || record.get().read().isBefore(staleBefore)) {
                unchecked++;
            }
            if (record.isEmpty()) {
                continue;
            }
            List<TaggedVersion> tags = record.get().tags(e.subdir());
            if (drift(e, tags).filter(d -> d == Drift.MOVED).isPresent()) {
                moved++;
            }
            if (direct.contains(e.path()) && !isRevision(e.version())) {
                compatible += compatible(e.version(), tags).isPresent() ? 1 : 0;
                major += latest(e.version(), tags).isPresent() ? 1 : 0;
            }
        }
        return new Summary(compatible, major, moved, unchecked);
    }

    static Optional<TaggedVersion> newest(List<TaggedVersion> tags, java.util.function.Predicate<TaggedVersion> filter) {
        return tags.stream().filter(filter).max(Comparator.comparing(TaggedVersion::version));
    }

    static boolean isRevision(String locked) {
        return locked.equals(ResolvedPackage.REVISION);
    }
}
