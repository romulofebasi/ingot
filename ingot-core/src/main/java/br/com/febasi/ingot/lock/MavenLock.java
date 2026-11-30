package br.com.febasi.ingot.lock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The Maven section of {@code ingot.lock} (ING-34, docs/lockfile.md): what ingot-maven-resolver
 * resolved for standalone mode. It is additive: a lock without it is read as {@link #EMPTY}, and
 * it is not part of {@link Lockfile#inputs} or {@link Lockfile#digest()}, so it never affects the
 * git fast path, settled packages or bundles.
 *
 * @param inputs the digest of what the Maven resolution was computed from, written by
 *     ingot-maven-resolver; empty when there is no Maven section
 * @param artifacts the resolved artifacts, sorted by {@code artifact}
 */
public record MavenLock(String inputs, List<MavenLockEntry> artifacts) {
    public static final MavenLock EMPTY = new MavenLock("", List.of());

    public MavenLock {
        inputs = inputs == null ? "" : inputs;
        List<MavenLockEntry> sorted = new ArrayList<>(artifacts);
        sorted.sort(Comparator.comparing(MavenLockEntry::artifact));
        artifacts = List.copyOf(sorted);
    }

    public Optional<MavenLockEntry> find(String artifact) {
        return artifacts.stream().filter(a -> a.artifact().equals(artifact)).findFirst();
    }
}
