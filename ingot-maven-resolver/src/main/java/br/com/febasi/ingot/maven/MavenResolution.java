package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.lock.Lockfile;
import java.nio.file.Path;
import java.util.List;

/**
 * The Maven part of a standalone build: the artifacts in class path order and the lock that
 * records them.
 *
 * @param lockfile the lock with its Maven section up to date; the git entries are unchanged
 * @param changed whether {@code lockfile} differs from the lock that was passed in
 * @param fromLock whether the lock answered alone, without resolving the graph again
 * @param artifacts every artifact, in the order Maven puts them on a class path
 */
public record MavenResolution(Lockfile lockfile, boolean changed, boolean fromLock, List<MavenArtifact> artifacts) {
    public MavenResolution {
        artifacts = List.copyOf(artifacts);
    }

    /** The files of {@code scope}'s class path, in Maven's order. */
    public List<Path> classpath(MavenScope scope) {
        return artifacts.stream().filter(a -> scope.includes(a.scope())).map(MavenArtifact::file).toList();
    }
}
