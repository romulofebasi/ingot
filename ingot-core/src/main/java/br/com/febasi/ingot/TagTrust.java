package br.com.febasi.ingot;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TagSignature;
import br.com.febasi.ingot.trust.TrustInfo;
import br.com.febasi.ingot.trust.TrustMode;
import br.com.febasi.ingot.trust.TrustPolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Applies a {@link TrustPolicy} to the tags a command locks or reads from the lock (ADR-0022,
 * docs/trust.md). In {@code require} mode a tag that is unsigned, signed by a key the rule does
 * not trust, or cannot be checked fails the command; in {@code report} mode it is reported as a
 * warning and no signer is recorded. A signer recorded in ingot.lock is enforced in every mode
 * but off.
 */
final class TagTrust {
    /** The value of {@code --accept-signer} that accepts a package losing its recorded signer. */
    static final String NONE = "none";

    private final TrustPolicy policy;
    private final Consumer<String> warnings;

    TagTrust(TrustPolicy policy, Consumer<String> warnings) {
        this.policy = policy;
        this.warnings = warnings;
    }

    boolean off() {
        return policy.mode() == TrustMode.OFF;
    }

    /** Whether the rule for {@code path} binds signatures to the package (ING-60). */
    boolean bound(String path) {
        return policy.rule(path).map(r -> r.bound() && !r.unsigned()).orElse(false);
    }

    /**
     * The signer to record for {@code tag} of {@code ref} at {@code commit}, or empty when none is
     * recorded (mode off, an exempt package, or a failure reported in report mode).
     *
     * @param fallback a source asked when {@code source} lacks the tag object, or {@code null}
     * @param recorded the signer ingot.lock records for this tag and commit, or empty; a record of
     *     an earlier check of it spares the verification
     * @throws IngotException in require mode, when the tag does not pass
     */
    String check(PackageSource source, PackageSource fallback, PackageRef ref, String version, String tag, String commit,
            String recorded, boolean recordedBound) {
        if (off()) {
            return "";
        }
        String what = ref.path() + " " + version;
        Optional<TrustPolicy.Rule> found = policy.rule(ref.path());
        if (found.isEmpty()) {
            return refuse(what + " has no trust rule: no key of [trust-packages] in ingot.toml or in the trust policy file"
                    + " matches it. Name the signers it is trusted from, or \"unsigned\" to exempt it");
        }
        TrustPolicy.Rule rule = found.get();
        if (rule.unsigned()) {
            return "";
        }
        if (tag == null || tag.isEmpty()) {
            return refuse(what + " is pinned by rev, which has no tag to verify, and " + rule.describe()
                    + " requires a signed tag. Require a version, or exempt the package with \"unsigned\"");
        }
        TagSignature s = source.tagSignature(ref, tag, commit, rule.signers(), recorded, rule.bound());
        if (s.status() == TagSignature.Status.MISSING && fallback != null) {
            // The cache lacks the tag object (a mirror written before ING-50): the host has it.
            s = fallback.tagSignature(ref, tag, commit, rule.signers(), recorded, rule.bound());
        }
        String on = "tag " + tag + " of " + ref.path();
        return switch (s.status()) {
            case VERIFIED -> s.signer();
            case UNAVAILABLE -> {
                // A bundle or an imported tree without a mirror: the lock's signer, verified when it was written,
                // stands; under a binding rule only when it was verified with the binding (review of #129).
                if (!recorded.isEmpty() && rule.trusts(recorded) && (!rule.bound() || recordedBound)) {
                    yield recorded;
                }
                if (!recorded.isEmpty() && rule.trusts(recorded)) {
                    yield refuse(Lockfile.FILE_NAME + " records the signer of " + on + " from a check without the binding that "
                            + rule.describe() + " requires, and this source cannot read the tag to check it (" + s.detail()
                            + "). Run `ingot lock --refresh` where the git host is reachable and commit the result");
                }
                yield refuse("cannot check the signature of " + on + ": " + s.detail());
            }
            case MISSING -> refuse("cannot check the signature of " + on + ": " + s.detail()
                    + ". Run the command with --refresh to fetch it");
            case UNSIGNED -> refuse(on + " is not signed (" + s.detail() + "), and " + rule.describe()
                    + " requires a signature by one of: " + rule.signerList());
            case UNTRUSTED -> refuse(on + " is signed by " + (s.key().isEmpty() ? "a key Ingot cannot name" : s.key())
                    + ", which " + rule.describe() + " does not trust (" + s.detail() + "). Trusted signers: " + rule.signerList());
            case UNBOUND -> refuse(on + " is signed, but its signed message does not name the package, and " + rule.describe()
                    + " binds signatures to the package (bind = \"message\"): the message must hold the line \""
                    + TrustInfo.PACKAGE_LINE + ref.path() + "\" (docs/trust.md#binding-a-signature-to-the-package)");
            case UNSUPPORTED -> refuse(on + " carries " + s.detail() + "; " + rule.describe() + " requires one of: "
                    + rule.signerList());
        };
    }

    /**
     * Checks a locked package as ingot.lock records it, without resolving (the fast path,
     * {@code ingot fetch}): its tag must show the recorded signer. A signer the lock records is
     * enforced in report mode too; a signer the lock lacks while the tag has one means the lock is
     * out of date with the policy.
     */
    void enforce(PackageSource source, LockEntry e) {
        if (off()) {
            return;
        }
        String found = check(source, null, e.ref(), e.version(), e.tag(), e.commit(), e.signer(), e.bound());
        if (!e.signer().isEmpty() && !found.equals(e.signer())) {
            throw new IngotException(Lockfile.FILE_NAME + " records the signer " + e.signer() + " for " + e.path() + " " + e.version()
                    + ", but its tag " + e.tag() + (found.isEmpty() ? " is not verified as signed by it" : " is signed by " + found)
                    + ". A change of signer is never accepted silently (docs/trust.md#signer-changes).");
        }
        if (!found.isEmpty() && bound(e.path()) && !e.bound()) {
            refuse(Lockfile.FILE_NAME + " records the signer of " + e.path() + " " + e.version() + " without the binding its trust"
                    + " rule now requires; run `ingot lock` and commit the result");
        }
        if (e.signer().isEmpty() && !found.isEmpty()) {
            refuse(Lockfile.FILE_NAME + " records no signer for " + e.path() + " " + e.version() + ", which the trust policy verifies as "
                    + found + "; run `ingot lock` and commit the result");
        }
    }

    /**
     * Fails when a package of {@code next} has another signer than {@code before} records for it,
     * unless {@code accepted} acknowledges exactly that change and {@code refresh} is set
     * (docs/trust.md#signer-changes). A package that had no signer may gain one. Acknowledgments
     * that match no change are reported. With the mode off, the signers the lock records are
     * dropped, and one warning says how many, so turning the policy off is never silent.
     */
    void checkChanges(List<LockEntry> before, List<LockEntry> next, Map<String, String> accepted, boolean refresh) {
        long recorded = before.stream().filter(e -> !e.signer().isEmpty()).count();
        if (off() && recorded > 0) {
            warnings.accept(recorded + (recorded == 1 ? " recorded signer is" : " recorded signers are") + " dropped from "
                    + Lockfile.FILE_NAME + ": the trust mode is off or the trust tables were removed from ingot.toml"
                    + " (docs/trust.md#signer-changes)");
        }
        java.util.Set<String> used = new java.util.HashSet<>();
        for (LockEntry n : off() ? List.<LockEntry>of() : next) {
            for (LockEntry o : before) {
                if (!o.path().equals(n.path()) || o.signer().isEmpty() || o.signer().equals(n.signer())) {
                    continue;
                }
                String now = n.signer().isEmpty() ? NONE : n.signer();
                if (refresh && now.equals(accepted.get(n.path()))) {
                    used.add(n.path());
                    continue;
                }
                throw new IngotException("the signer of " + n.path() + " changed: " + Lockfile.FILE_NAME + " records " + o.signer()
                        + " for " + o.version() + ", and " + (n.tag().isEmpty() ? "its revision" : "tag " + n.tag()) + " of "
                        + n.version() + (n.signer().isEmpty() ? " is not verified as signed by a trusted key" : " is signed by "
                        + n.signer()) + ". A change of signer is never accepted silently. If it is expected (a key rotation),"
                        + " run `ingot lock --refresh --accept-signer " + n.path() + "=" + now + "` and commit the result, so the"
                        + " change is visible in review (docs/trust.md#signer-changes).");
            }
        }
        accepted.forEach((path, signer) -> {
            if (!used.contains(path)) {
                warnings.accept("--accept-signer " + path + "=" + signer + " matches no signer change; nothing was accepted for it");
            }
        });
    }

    private String refuse(String message) {
        if (policy.mode() == TrustMode.REQUIRE) {
            throw new IngotException(message + " (docs/trust.md).");
        }
        warnings.accept("trust: " + message + ".");
        return "";
    }
}
