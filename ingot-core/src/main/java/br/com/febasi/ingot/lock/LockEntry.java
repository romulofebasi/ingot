package br.com.febasi.ingot.lock;

import br.com.febasi.ingot.source.PackageRef;
import java.util.List;

/**
 * One {@code [[package]]} of {@code ingot.lock} (docs/lockfile.md). {@code tag} is empty for a
 * revision; {@code subdir} is empty for a package at the root of its repository (ADR-0016);
 * {@code signer} is empty unless a trust policy verified the tag's signature (ADR-0022), and
 * otherwise {@code ssh:SHA256:...} or {@code openpgp:<fingerprint>}. {@code binding} is
 * {@value #BOUND} when that signer was verified under a rule with {@code bind = "message"}, so the
 * signed message named the package (ING-60), and empty otherwise.
 */
public record LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
        List<String> dependencies, String signer, String binding) {
    /** The value of {@code binding} for a signer verified under a binding rule. */
    public static final String BOUND = "message";

    public LockEntry {
        subdir = subdir == null ? "" : subdir;
        dependencies = List.copyOf(dependencies);
        signer = signer == null ? "" : signer;
        binding = binding == null ? "" : binding;
    }

    /** An entry whose signer, if any, was verified without a binding. */
    public LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
            List<String> dependencies, String signer) {
        this(path, version, source, subdir, tag, commit, hash, dependencies, signer, "");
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

    /** This entry with {@code id} as its signer, keeping its binding. */
    public LockEntry withSigner(String id) {
        return new LockEntry(path, version, source, subdir, tag, commit, hash, dependencies, id, binding);
    }

    /** Whether the signer was verified under a binding rule. */
    public boolean bound() {
        return binding.equals(BOUND);
    }

    /** The reference sources are asked for. */
    public PackageRef ref() {
        return new PackageRef(path, source, subdir);
    }
}
