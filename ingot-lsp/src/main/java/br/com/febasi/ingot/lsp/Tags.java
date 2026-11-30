package br.com.febasi.ingot.lsp;

import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The version tags of each repository, as the git host reports them now, kept for a few
 * minutes. Listing contacts the host ({@code git ls-remote} through the core's
 * {@code GitSource}), so it only happens when the user asks for completion. Concurrent
 * requests for one package share a single listing; a failed listing is not kept. Packages of
 * one repository (ADR-0016) are kept apart: each has the tags with its own prefix.
 */
final class Tags {
    static final Duration TTL = Duration.ofMinutes(5);

    private record Entry(CompletableFuture<List<TaggedVersion>> future, Instant at) {}

    private final Map<String, Entry> byPackage = new ConcurrentHashMap<>();
    private final Supplier<PackageSource> online;

    /** {@code online} returns a fresh source for each listing, so its own per-URL memo never goes stale. */
    Tags(Supplier<PackageSource> online) {
        this.online = online;
    }

    /** Lists the tags of {@code ref} from its host, or returns the recent listing. Blocks the calling worker. */
    List<TaggedVersion> remote(PackageRef ref) {
        Entry fresh = new Entry(new CompletableFuture<>(), Instant.now());
        Entry e = byPackage.compute(key(ref), (k, old) -> old == null || stale(old) ? fresh : old);
        if (e == fresh) {
            try {
                fresh.future().complete(online.get().versions(ref));
            } catch (RuntimeException ex) {
                byPackage.remove(key(ref), fresh);
                fresh.future().completeExceptionally(ex);
            }
        }
        try {
            return e.future().join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof RuntimeException r) {
                throw r;
            }
            throw ex;
        }
    }

    /** The recent listing of {@code ref}, when one finished without error; never contacts the host. */
    Optional<List<TaggedVersion>> known(PackageRef ref) {
        Entry e = byPackage.get(key(ref));
        if (e == null || stale(e) || !e.future().isDone()) {
            return Optional.empty();
        }
        return Optional.of(e.future().join());
    }

    /** One listing per URL and subdirectory: the tags of {@code lib} are not the tags of the repository root. */
    private static String key(PackageRef ref) {
        return ref.url() + "\n" + ref.subdir();
    }

    private static boolean stale(Entry e) {

        return e.future().isCompletedExceptionally() || (e.future().isDone() && e.at().plus(TTL).isBefore(Instant.now()));
    }
}
