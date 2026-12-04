package br.com.febasi.ingot.bundle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.source.VerifiedTree;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serves the packages of a verified {@link Bundle} and passes everything else to another
 * source. A package is served from the bundle when its path, source URL and commit match the
 * record; its tree is read and checked against the record the first time it is used, so a
 * vendored or imported tree is verified on every command that builds from it. Tags always
 * come from the other source: a bundle answers for locked commits only.
 */
public final class BundleSource implements PackageSource {
    private final Bundle bundle;
    private final PackageSource fallback;
    private final Map<String, Materialized> verified = new ConcurrentHashMap<>();

    public BundleSource(Bundle bundle, PackageSource fallback) {
        this.bundle = bundle;
        this.fallback = fallback;
    }

    private Optional<Provenance.Entry> entry(PackageRef ref, String commit) {
        return bundle.entry(ref.path()).filter(e -> e.source().equals(ref.url()) && e.commit().equals(commit));
    }

    @Override
    public List<TaggedVersion> versions(PackageRef ref) {
        return fallback.versions(ref);
    }

    @Override
    public String revision(PackageRef ref, String commit) {
        return entry(ref, commit).isPresent() ? commit : fallback.revision(ref, commit);
    }

    /** The manifest of a bundled package, read from its tree and checked against its recorded digest. */
    @Override
    public Manifest manifest(PackageRef ref, String commit) {
        Optional<Provenance.Entry> e = entry(ref, commit);
        if (e.isEmpty()) {
            return fallback.manifest(ref, commit);
        }
        byte[] text = bundle.file(e.get(), ManifestParser.FILE_NAME).orElseThrow(() -> new IngotException(ref.path()
                + " is not an Ingot package: there is no " + ManifestParser.FILE_NAME + " at commit " + abbreviate(commit)));
        return ManifestParser.parse(ref.path() + "@" + abbreviate(commit) + "/" + ManifestParser.FILE_NAME,
                new String(text, StandardCharsets.UTF_8));
    }

    @Override
    public Materialized materialize(PackageRef ref, String label, String commit) {
        Optional<Provenance.Entry> e = entry(ref, commit);
        if (e.isEmpty()) {
            return fallback.materialize(ref, label, commit);
        }
        return verified.computeIfAbsent(ref.path(), p -> bundle.verify(e.get()));
    }

    @Override
    public boolean cached(PackageRef ref, String commit) {
        return entry(ref, commit).isPresent() || fallback.cached(ref, commit);
    }

    /** A bundle has no tags: they come from the other source's cache. */
    @Override
    public Optional<List<TaggedVersion>> cachedVersions(PackageRef ref) {
        return fallback.cachedVersions(ref);
    }

    /** A bundled revision is accepted as {@link #revision} accepts it: the bundle matches the lock. */
    @Override
    public boolean cachedRevision(PackageRef ref, String commit) {
        return entry(ref, commit).isPresent() || fallback.cachedRevision(ref, commit);
    }

    /** A bundled tree has no verification record: it is always hashed through {@link #materialize}. */
    @Override
    public Optional<VerifiedTree> verifiedTree(PackageRef ref, String label, String commit, String hash) {
        return entry(ref, commit).isPresent() ? Optional.empty() : fallback.verifiedTree(ref, label, commit, hash);
    }

    /**
     * A bundle carries no tags: the other source checks the tag from its cache, and answers
     * {@link br.com.febasi.ingot.source.TagSignature.Status#UNAVAILABLE} when it has none
     * (docs/trust.md, bundles).
     */
    @Override
    public br.com.febasi.ingot.source.TagSignature tagSignature(PackageRef ref, String tag, String commit,
            List<br.com.febasi.ingot.trust.TrustPolicy.Signer> allowed, String recorded, boolean bound) {
        return fallback.tagSignature(ref, tag, commit, allowed, recorded, bound);
    }

    @Override
    public Optional<br.com.febasi.ingot.source.SignedTag> signedTag(PackageRef ref, String tag, String commit,
            List<br.com.febasi.ingot.trust.TrustPolicy.Signer> allowed, String marker) {
        return fallback.signedTag(ref, tag, commit, allowed, marker);
    }

    /** The sessions of the source this bundle falls back to; reading the bundle keeps nothing open. */
    @Override
    public Session session() {
        return fallback.session();
    }

    /** The bundle, and the offline view of the other source, or nothing beyond the bundle when it has none. */
    @Override
    public Optional<PackageSource> offline() {
        return Optional.of(new BundleSource(bundle, fallback.offline().orElse(NOWHERE)));
    }

    @Override
    public Optional<java.nio.file.Path> home() {
        return fallback.home();
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }

    /** A source with nothing in it, behind a bundle when the other source has no offline view. */
    private static final PackageSource NOWHERE = new PackageSource() {
        private IngotException missing(PackageRef ref) {
            return new IngotException(ref.path() + " (" + ref.url() + ") is not in the bundle and cannot be fetched offline");
        }

        @Override
        public List<TaggedVersion> versions(PackageRef ref) {
            throw missing(ref);
        }

        @Override
        public String revision(PackageRef ref, String commit) {
            throw missing(ref);
        }

        @Override
        public Manifest manifest(PackageRef ref, String commit) {
            throw missing(ref);
        }

        @Override
        public Materialized materialize(PackageRef ref, String label, String commit) {
            throw missing(ref);
        }
    };
}
