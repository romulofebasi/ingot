package br.com.febasi.ingot.cli.adopt;

import br.com.febasi.ingot.version.Version;
import java.util.Map;
import java.util.Optional;

/**
 * The SHA-256 of the Linux x64 archive of each Ingot release, from that release's
 * {@code SHA256SUMS}, for the workflows {@code ingot init --library} writes (ING-92). The workflow
 * states the hash, so a reviewer sees it in the pull request that adds the workflow and a changed
 * archive fails the install.
 *
 * <p>An archive cannot hold its own hash, so a release carries the hashes of the releases before
 * it: after publishing {@code vX.Y.Z}, add its line here (RELEASING.md). The table is compiled in
 * rather than fetched, so {@code init} stays offline and the native binary needs no HTTPS client.
 *
 * <p>A release whose archives {@code release.yml} attested (ING-105) is marked {@code attested}:
 * the workflows then also verify the archive's build provenance with {@code gh attestation
 * verify}. The releases before that carry no attestation to verify.
 */
final class IngotArchives {
    /**
     * The SHA-256 of a release's {@code ingot-<version>-linux-x64.tar.gz}, and whether the release
     * carries build provenance attestations for its archives.
     */
    record Archive(String sha256, boolean attested) {}

    /** A release, the SHA-256 of its Linux x64 archive, and whether that archive is attested. */
    record Pin(String version, String sha256, boolean attested) {}

    static final Map<String, Archive> LINUX_X64 = Map.of(
            "0.11.1", new Archive("055a96712495c61761724683138e3a33d78a47b92392d6c0f95fe1bd78e5f920", false),
            "0.12.0", new Archive("e621f312eada3a44c3f474c8826adefa83aac248dfb7612cefabd2a19e253a8b", false));

    private IngotArchives() {}

    /**
     * The release the workflows install: {@code running} when its hash is known, else the newest
     * known release not newer than it (a development build pins the release before it).
     */
    static Pin pin(String running) {
        return pin(running, LINUX_X64);
    }

    /** {@link #pin(String)} from {@code archives} instead of the compiled-in table. */
    static Pin pin(String running, Map<String, Archive> archives) {
        Optional<Version> self = Version.tryParse(running);
        Version best = null;
        for (String v : archives.keySet()) {
            Version candidate = Version.parse(v);
            boolean allowed = self.isEmpty() || candidate.compareTo(self.get()) <= 0;
            if (allowed && (best == null || candidate.compareTo(best) > 0)) {
                best = candidate;
            }
        }
        if (best == null) {
            // Older than every known release: the oldest one is still the best guess.
            best = archives.keySet().stream().map(Version::parse).min(Version::compareTo).orElseThrow();
        }
        Archive archive = archives.get(best.toString());
        return new Pin(best.toString(), archive.sha256(), archive.attested());
    }
}
