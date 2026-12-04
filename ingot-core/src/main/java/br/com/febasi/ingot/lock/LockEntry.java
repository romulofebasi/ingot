package br.com.febasi.ingot.lock;

import br.com.febasi.ingot.source.PackageRef;
import java.util.List;

/**
 * One {@code [[package]]} of {@code ingot.lock} (docs/lockfile.md). {@code tag} is empty for a
 * revision; {@code subdir} is empty for a package at the root of its repository (ADR-0016);
 * {@code signer} is empty unless a trust policy verified the tag's signature (ADR-0022), and
 * otherwise {@code ssh:SHA256:...} or {@code openpgp:<fingerprint>}. {@code binding} is
 * {@value #BOUND} when that signer was verified under a rule with {@code bind = "message"}, so the
 * signed message named the package (ING-60), and empty otherwise. {@code prebuilt} is empty
 * unless the root opted in to prebuilt binaries and the verified tag declares one (ADR-0027),
 * and otherwise the statement of the tag without its package path and version
 * ({@code Prebuilt.Statement#lockValue}).
 */
public record LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
        List<String> dependencies, String signer, String binding, String prebuilt) {
    /** The value of {@code binding} for a signer verified under a binding rule. */
    public static final String BOUND = "message";

    /**
     * The form of {@code prebuilt}: the release the jar targets, the compile recipe, the digest of
     * the compile class path it was compiled against, and the SHA-256 of the jar and of the
     * sources jar (ADR-0027, docs/prebuilt.md).
     */
    public static final java.util.regex.Pattern PREBUILT = java.util.regex.Pattern.compile(
            "java=([1-9][0-9]{0,3}) recipe=([1-9][0-9]{0,3}) closure=(sha256:[0-9a-f]{64}) jar=(sha256:[0-9a-f]{64})"
                    + " sources=(sha256:[0-9a-f]{64})");

    public LockEntry {
        subdir = subdir == null ? "" : subdir;
        dependencies = List.copyOf(dependencies);
        signer = signer == null ? "" : signer;
        binding = binding == null ? "" : binding;
        prebuilt = prebuilt == null ? "" : prebuilt;
    }

    /** An entry without a prebuilt binary. */
    public LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
            List<String> dependencies, String signer, String binding) {
        this(path, version, source, subdir, tag, commit, hash, dependencies, signer, binding, "");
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

    /** This entry with {@code id} as its signer, keeping its binding and its prebuilt binary. */
    public LockEntry withSigner(String id) {
        return new LockEntry(path, version, source, subdir, tag, commit, hash, dependencies, id, binding, prebuilt);
    }

    /** This entry with {@code statement} as its prebuilt binary, or none when it is empty. */
    public LockEntry withPrebuilt(String statement) {
        return new LockEntry(path, version, source, subdir, tag, commit, hash, dependencies, signer, binding, statement);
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
