package br.com.febasi.ingot.trust;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The trust declarations of a root manifest or of an organization policy file, as written
 * (docs/trust.md): {@code [trust]} (mode and policy file), {@code [trust-signers]} and
 * {@code [trust-packages]}. {@link TrustPolicy#load} turns them into the policy that applies.
 *
 * @param mode the declared mode, or {@code null} when none is written
 * @param policy the organization policy file the manifest pins, or {@code null}
 * @param signers the signers by name, in declaration order
 * @param packages the rules by package path, path prefix or {@code *}, in declaration order
 */
public record TrustInfo(TrustMode mode, PolicyFile policy, Map<String, Signer> signers, Map<String, Rule> packages) {
    /** A manifest without trust declarations. */
    public static final TrustInfo NONE = new TrustInfo(null, null, Map.of(), Map.of());

    public TrustInfo {
        signers = Collections.unmodifiableMap(new LinkedHashMap<>(signers));
        packages = Collections.unmodifiableMap(new LinkedHashMap<>(packages));
    }

    /**
     * {@code policy = { file = "...", hash = "sha256:..." }}: a policy file relative to the project
     * directory and the SHA-256 of its bytes.
     */
    public record PolicyFile(String file, String hash) {}

    /**
     * A signer: exactly one of {@code ssh} (the public key, {@code <type> <base64>}) and
     * {@code openpgp} (a key file relative to the file that declares it, with its primary key
     * {@code fingerprint}).
     */
    public record Signer(String name, String ssh, String openpgp, String fingerprint) {
        /** What the lock records for this signer; for OpenPGP, the declared fingerprint. */
        public String id() {
            return ssh != null ? "ssh:" + SshKeys.parse(ssh).fingerprint() : "openpgp:" + fingerprint;
        }
    }

    /**
     * A rule: the signers a package, or every package under a path prefix, must be signed by;
     * or {@code unsigned}, which exempts them from the check. With {@code bound}
     * ({@code bind = "message"}, ING-60), the signed tag message must also name the package
     * ({@link #PACKAGE_LINE}).
     */
    public record Rule(String match, List<String> signers, boolean unsigned, boolean bound) {
        public Rule {
            signers = List.copyOf(signers);
        }

        /** A rule without a binding. */
        public Rule(String match, List<String> signers, boolean unsigned) {
            this(match, signers, unsigned, false);
        }
    }

    /**
     * The line a signed tag message holds to name its package under a binding rule (ING-60,
     * docs/trust.md#binding-a-signature-to-the-package): this prefix and the package path, on a
     * line of its own.
     */
    public static final String PACKAGE_LINE = "ingot-package: ";

    /** Whether anything about trust is written; without it the mode is {@link TrustMode#OFF}. */
    public boolean declared() {
        return mode != null || policy != null || !signers.isEmpty() || !packages.isEmpty();
    }

    /** The mode that applies: the declared one, {@code require} when trust is declared without one, otherwise off. */
    public TrustMode effectiveMode() {
        return mode != null ? mode : declared() ? TrustMode.REQUIRE : TrustMode.OFF;
    }

    /**
     * A canonical text of these declarations, for the inputs digest of ingot.lock: a change of
     * mode, policy file hash, signer or rule makes the lock resolve again. The policy file is
     * covered by its pinned hash and each OpenPGP key file by its fingerprint.
     */
    public String canonical() {
        List<String> lines = new ArrayList<>();
        lines.add("trust mode " + effectiveMode().word() + "\n");
        if (policy != null) {
            lines.add("trust policy " + quote(policy.file()) + " " + quote(policy.hash()) + "\n");
        }
        signers.values().forEach(s -> lines.add("trust signer " + quote(s.name()) + " "
                + (s.ssh() != null ? "ssh " + quote(SshKeys.parse(s.ssh()).line()) : "openpgp " + quote(s.openpgp()) + " "
                        + quote(s.fingerprint())) + "\n"));
        packages.values().forEach(r -> lines.add("trust rule " + quote(r.match()) + " "
                + (r.unsigned() ? "unsigned" : String.join(" ", r.signers().stream().map(TrustInfo::quote).toList()))
                // Only a bound rule says so, so the inputs digest of every lock written before ING-60 is unchanged.
                + (r.bound() ? " bind message" : "") + "\n"));
        lines.sort(null);
        return String.join("", lines);
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
