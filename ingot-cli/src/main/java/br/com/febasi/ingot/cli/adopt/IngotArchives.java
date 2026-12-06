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
 */
final class IngotArchives {
    /** A release and the SHA-256 of {@code ingot-<version>-linux-x64.tar.gz}. */
    record Pin(String version, String sha256) {}

    static final Map<String, String> LINUX_X64 = Map.of(
            "0.11.1", "055a96712495c61761724683138e3a33d78a47b92392d6c0f95fe1bd78e5f920",
            "0.12.0", "e621f312eada3a44c3f474c8826adefa83aac248dfb7612cefabd2a19e253a8b");

    private IngotArchives() {}

    /**
     * The release the workflows install: {@code running} when its hash is known, else the newest
     * known release not newer than it (a development build pins the release before it).
     */
    static Pin pin(String running) {
        Optional<Version> self = Version.tryParse(running);
        Version best = null;
        for (String v : LINUX_X64.keySet()) {
            Version candidate = Version.parse(v);
            boolean allowed = self.isEmpty() || candidate.compareTo(self.get()) <= 0;
            if (allowed && (best == null || candidate.compareTo(best) > 0)) {
                best = candidate;
            }
        }
        if (best == null) {
            // Older than every known release: the oldest one is still the best guess.
            best = LINUX_X64.keySet().stream().map(Version::parse).min(Version::compareTo).orElseThrow();
        }
        return new Pin(best.toString(), LINUX_X64.get(best.toString()));
    }
}
