package br.com.febasi.ingot.source;

/**
 * What a source found about the signature of a tag (ADR-0022, docs/trust.md).
 *
 * @param signer for {@link Status#VERIFIED}, the id of the trusted signer, as ingot.lock records it
 * @param key the key that made the signature, as far as it is known ({@code ssh:SHA256:...},
 *     {@code openpgp:<fingerprint or key id>}), or empty
 * @param detail what the verifier said, for messages; may be empty
 */
public record TagSignature(Status status, String signer, String key, String detail) {
    /** The outcome of a check. */
    public enum Status {
        /** Signed by one of the allowed signers, and the signature is valid. */
        VERIFIED,
        /** A lightweight tag, or an annotated tag without a signature. */
        UNSIGNED,
        /** Signed, but not by an allowed signer, or the signature is not valid. */
        UNTRUSTED,
        /**
         * Signed, but the signed tag message does not name the package, which a binding rule
         * requires (ING-60). The signature is not checked further.
         */
        UNBOUND,
        /** Signed with a kind of signature Ingot does not verify (X.509, such as gitsign). */
        UNSUPPORTED,
        /** The cache holds the commit but not the tag, so it cannot be checked offline. */
        MISSING,
        /** This source cannot read tags for this package (a bundle without a mirror). */
        UNAVAILABLE
    }

    public TagSignature {
        signer = signer == null ? "" : signer;
        key = key == null ? "" : key;
        detail = detail == null ? "" : detail;
    }

    public static TagSignature verified(String signer, String key) {
        return new TagSignature(Status.VERIFIED, signer, key, "");
    }

    public static TagSignature of(Status status, String key, String detail) {
        return new TagSignature(status, "", key, detail);
    }
}
