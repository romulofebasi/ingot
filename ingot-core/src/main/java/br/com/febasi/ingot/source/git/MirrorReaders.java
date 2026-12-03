package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.source.PackageSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The {@link CatFile} readers of the mirrors a {@link GitSource} and its views read, kept open
 * while at least one {@linkplain PackageSource#session() session} is open: one process per
 * mirror for a whole command (ING-56). Outside a session each read starts its own reader and
 * closes it before returning, so nothing outlives the call. A reader that broke (killed by a
 * cancelled batch, or git failed) is replaced by the next read. Safe for concurrent use; one
 * reader answers one request at a time.
 */
final class MirrorReaders {
    private final GitRunner git;
    private final Map<Path, CatFile> open = new HashMap<>();
    private int sessions;

    MirrorReaders(GitRunner git) {
        this.git = git;
    }

    /** Opens a session; the readers close when the last open session closes. */
    PackageSource.Session session() {
        synchronized (this) {
            sessions++;
        }
        boolean[] closed = {false};
        return () -> {
            List<CatFile> ending = new ArrayList<>();
            synchronized (this) {
                if (closed[0]) {
                    return;
                }
                closed[0] = true;
                if (--sessions == 0) {
                    ending.addAll(open.values());
                    open.clear();
                }
            }
            ending.forEach(CatFile::close);
        };
    }

    /** Runs {@code read} with the reader of {@code mirror}, which must exist. */
    <T> T read(Path mirror, Function<CatFile, T> read) {
        CatFile shared = shared(mirror);
        if (shared != null) {
            return read.apply(shared);
        }
        try (CatFile once = CatFile.start(git, mirror)) {
            return read.apply(once);
        }
    }

    /**
     * Closes the reader of {@code mirror}, if one is open, so the next read starts a new one.
     * Called after git changed the mirror's shallow boundary or replaced its packs.
     */
    void forget(Path mirror) {
        CatFile ending;
        synchronized (this) {
            ending = open.remove(mirror);
        }
        if (ending != null) {
            ending.close();
        }
    }

    /**
     * The open reader of {@code mirror}, started if needed; {@code null} outside a session,
     * including when the last session closed while the reader started.
     */
    private CatFile shared(Path mirror) {
        synchronized (this) {
            if (sessions == 0) {
                return null;
            }
            CatFile r = open.get(mirror);
            if (r != null && !r.broken()) {
                return r;
            }
        }
        // Started outside the lock: starting a process must not hold up readers of other mirrors.
        CatFile started = CatFile.start(git, mirror);
        CatFile drop;
        CatFile use;
        synchronized (this) {
            CatFile r = open.get(mirror);
            if (sessions == 0) {
                drop = started;
                use = null;
            } else if (r != null && !r.broken()) {
                drop = started;
                use = r;
            } else {
                drop = r;
                open.put(mirror, started);
                use = started;
            }
        }
        if (drop != null) {
            drop.close();
        }
        return use;
    }
}
