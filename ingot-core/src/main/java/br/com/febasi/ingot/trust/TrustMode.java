package br.com.febasi.ingot.trust;

import java.util.Locale;
import java.util.Optional;

/**
 * How a project applies its trust policy to tag signatures (ADR-0022, docs/trust.md).
 */
public enum TrustMode {
    /** Tags are not checked and no signer is recorded: the behavior before ING-50. */
    OFF,
    /** Tags are checked and signers recorded; an unsigned or untrusted tag is reported, not refused. */
    REPORT,
    /** An unsigned or untrusted tag fails the command. */
    REQUIRE;

    /** The word used in {@code ingot.toml}: {@code off}, {@code report} or {@code require}. */
    public String word() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The mode a manifest word names. */
    public static Optional<TrustMode> of(String word) {
        for (TrustMode m : values()) {
            if (m.word().equals(word)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }
}
