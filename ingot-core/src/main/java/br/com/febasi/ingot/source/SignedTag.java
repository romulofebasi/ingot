package br.com.febasi.ingot.source;

/**
 * The message of a tag object whose signature was just verified (ADR-0027): what a trusted
 * signer wrote, word for word, for a tag that names the expected commit.
 *
 * @param signer the id of the signer that verified ({@code ssh:SHA256:...} or {@code openpgp:...})
 * @param message the tag message, without the signature block
 */
public record SignedTag(String signer, String message) {}
