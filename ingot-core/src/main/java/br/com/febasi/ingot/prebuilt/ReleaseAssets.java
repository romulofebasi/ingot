package br.com.febasi.ingot.prebuilt;

import java.util.Optional;

/**
 * Where the assets of a package's releases are downloaded from (ADR-0027 rule 6). An
 * implementation knows one kind of git host; it is given the locked source URL and tag and the
 * asset name Ingot derived, never a name or URL the host chose.
 */
@FunctionalInterface
public interface ReleaseAssets {
    /**
     * The bytes of {@code asset} of the release of {@code tag} in the repository {@code source},
     * or empty when this host does not serve that repository, the release has no such asset, or
     * the asset is larger than {@code maxBytes}.
     *
     * @throws br.com.febasi.ingot.IngotException when the host fails in another way
     */
    Optional<byte[]> fetch(String source, String tag, String asset, long maxBytes);

    /** No host: every package is compiled. */
    ReleaseAssets NONE = (source, tag, asset, maxBytes) -> Optional.empty();
}
