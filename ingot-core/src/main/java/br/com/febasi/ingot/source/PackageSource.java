package br.com.febasi.ingot.source;

import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.trust.TrustPolicy;
import java.util.List;
import java.util.Optional;

/**
 * Where packages come from. The resolver only talks to this interface, so it can be tested
 * with an in-memory source and later served by vendored trees or exported bundles (ADR-0008).
 *
 * <p>Implementations must be safe for concurrent use: the resolver and the workspace call
 * them from several threads at once through {@code Parallel}. Within one such batch, calls
 * for the same repository URL never overlap and arrive in traversal order; calls for
 * different URLs do.
 */
public interface PackageSource {
    /** Every semver tag of the package, ascending by precedence. */
    List<TaggedVersion> versions(PackageRef ref);

    /**
     * Every semver tag the host has now, ascending by precedence, read without changing the
     * local cache: no mirror is created or fetched into (ING-41, {@code ingot outdated}). The
     * default lists them as {@link #versions} does.
     */
    default List<TaggedVersion> hostVersions(PackageRef ref) {
        return versions(ref);
    }

    /**
     * When each tag of {@code ref} was created, for the tags whose commits the local cache
     * already holds. Never contacts a remote; a tag the cache has not fetched is absent.
     */
    default java.util.Map<String, java.time.Instant> tagDates(PackageRef ref) {
        return java.util.Map.of();
    }

    /** Confirms that {@code commit} exists and returns it. */
    String revision(PackageRef ref, String commit);

    /** The package's {@code ingot.toml} at {@code commit}. */
    Manifest manifest(PackageRef ref, String commit);

    /**
     * Makes the tree at {@code commit} available as a read-only directory and returns it with
     * its content hash. {@code label} is the version shown in the directory name.
     */
    Materialized materialize(PackageRef ref, String label, String commit);

    /**
     * Whether {@code commit} of {@code ref} can be read from the local cache alone, so that
     * {@link #offline()} can serve its manifest and tree. Never contacts a remote. A source
     * without a local cache answers {@code false}, which keeps every command on the network path.
     */
    default boolean cached(PackageRef ref, String commit) {
        return false;
    }

    /**
     * The version tags the local cache holds for {@code ref}, ascending by precedence, each
     * naming a commit the cache holds, so that {@link #offline()} can serve it. Never contacts
     * a remote: the tags are the ones the host had when the cache last read them. Empty when
     * there is no cache for {@code ref}. The resolver uses them for packages the lock already
     * settles (docs/lockfile.md, "Settled packages").
     */
    default Optional<List<TaggedVersion>> cachedVersions(PackageRef ref) {
        return Optional.empty();
    }

    /**
     * Whether {@link #revision} would accept {@code commit} from the local cache alone: the
     * cache holds it and a branch or tag fetched from the host reaches it (ING-29). Never
     * contacts a remote. A source without a local cache answers {@code false}.
     */
    default boolean cachedRevision(PackageRef ref, String commit) {
        return false;
    }

    /**
     * The tree of {@code commit} as an earlier {@link #materialize} verified it, when the source
     * recorded that its content hash is {@code hash} and the tree is still in place. It reads no
     * file of the tree and runs no process, so callers trust the record instead of hashing again.
     * A source without records, or one asked to verify every tree, answers empty, and the caller
     * falls back to {@link #materialize}. {@code label} is the version shown in the directory
     * name, as for {@code materialize}.
     */
    default Optional<VerifiedTree> verifiedTree(PackageRef ref, String label, String commit, String hash) {
        return Optional.empty();
    }

    /**
     * A view of this source that never contacts a remote: it reads cached commits only and
     * fails for anything else. Empty when the source has no local cache.
     */
    default Optional<PackageSource> offline() {
        return Optional.empty();
    }

    /**
     * Writes a tree that a cache directory supplied into this source's cache and records it as
     * verified, after checking that {@code files} (path to content) add up to {@code hash}
     * (ING-33, docs/cache.md). Empty for a source without a cache, which cannot take one.
     *
     * @throws br.com.febasi.ingot.IngotException when the files do not add up to {@code hash}
     */
    default Optional<Materialized> install(PackageRef ref, String label, String commit, String hash,
            java.util.Map<String, byte[]> files) {
        return Optional.empty();
    }

    /**
     * The Ingot home ({@code INGOT_HOME}) this source caches in, where commands keep state that
     * belongs to this machine and never to a checkout, such as import records
     * (docs/trusted-export.md). Empty for a source without one.
     */
    default Optional<java.nio.file.Path> home() {
        return Optional.empty();
    }

    /**
     * Checks the signature of the tag {@code tag} of {@code ref} (ADR-0022, docs/trust.md): the
     * tag must be an annotated tag object of that name that points at {@code commit}, signed by
     * one of {@code allowed}. A tag that points elsewhere fails as a moved tag does. When
     * {@code recorded} names a signer of {@code allowed} and the source recorded an earlier
     * check of this tag, commit and signer, it may answer from that record without verifying
     * again. With {@code bound} (ING-60) the signed tag message must also name the package
     * ({@code ingot-package: <ref.path()>}), and a record of a check made without that binding
     * does not count. A source without a local git cache answers
     * {@link TagSignature.Status#UNAVAILABLE}.
     */
    default TagSignature tagSignature(PackageRef ref, String tag, String commit, java.util.List<TrustPolicy.Signer> allowed,
            String recorded, boolean bound) {
        return TagSignature.of(TagSignature.Status.UNAVAILABLE, "", "this source has no git tags");
    }

    /**
     * The message of the tag {@code tag} of {@code ref}, from the local git cache only, when its
     * tag object names {@code commit} and {@code tag}, its message contains {@code marker}, and its
     * signature verifies against {@code allowed} now (ADR-0027). Never answered from a record of
     * an earlier check, since the record does not cover the message. Empty otherwise, including
     * for a source without a local git cache.
     */
    default java.util.Optional<SignedTag> signedTag(PackageRef ref, String tag, String commit,
            java.util.List<TrustPolicy.Signer> allowed, String marker) {
        return java.util.Optional.empty();
    }

    /**
     * What a source keeps open between calls while a session is open, such as the git
     * processes that read a mirror (ING-56). Closing it releases them; calls made after the
     * last session closed still work, without keeping anything open.
     */
    interface Session extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Opens a session: until it is closed, the source may keep what it opens for one call
     * open for the next. Sessions nest, and what they keep is released when the last one
     * closes, so a command opens one around everything it reads and callers inside it may
     * open their own. Views of a source ({@link #offline()} and the like) share its sessions.
     * The default keeps nothing.
     */
    default Session session() {
        return () -> {};
    }
}
