package br.com.febasi.ingot.lock;

import br.com.febasi.ingot.source.PackageRef;
import java.util.List;

/**
 * One {@code [[package]]} of {@code ingot.lock} (docs/lockfile.md). {@code tag} is empty for a
 * revision; {@code subdir} is empty for a package at the root of its repository (ADR-0016);
 * {@code signer} is empty unless a trust policy verified the tag's signature (ADR-0022), and
 * otherwise {@code ssh:SHA256:...} or {@code openpgp:<fingerprint>}.
 */
public record LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
        List<String> dependencies, String signer) {
    public LockEntry {
        subdir = subdir == null ? "" : subdir;
        dependencies = List.copyOf(dependencies);
        signer = signer == null ? "" : signer;
    }

    /** An entry without a recorded signer. */
    public LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
            List<String> dependencies) {
        this(path, version, source, subdir, tag, commit, hash, dependencies, "");
    }

    /** An entry of a package at the root of its repository. */
    public LockEntry(String path, String version, String source, String tag, String commit, String hash, List<String> dependencies) {
        this(path, version, source, "", tag, commit, hash, dependencies);
    }

    /** This entry with {@code id} as its signer. */
    public LockEntry withSigner(String id) {
        return new LockEntry(path, version, source, subdir, tag, commit, hash, dependencies, id);
    }

    /** The reference sources are asked for. */
    public PackageRef ref() {
        return new PackageRef(path, source, subdir);
    }
}
