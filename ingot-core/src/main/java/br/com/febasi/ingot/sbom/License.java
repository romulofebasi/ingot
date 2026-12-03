package br.com.febasi.ingot.sbom;

import java.util.List;
import java.util.Optional;

/**
 * What Ingot knows about the license of one component (docs/sbom.md#licenses).
 *
 * @param status {@link Status#SPDX} when {@code expression} is an SPDX expression whose
 *     identifiers are all known; {@link Status#UNKNOWN} when something was declared that could
 *     not be normalized; {@link Status#NONE} when nothing was found
 * @param expression the normalized SPDX expression, present only with {@link Status#SPDX}
 * @param declared the licenses as written: the manifest's {@code license} value, or each POM
 *     {@code <license>} as its name (and URL in parentheses when it has one)
 * @param source where it was read: {@code manifest}, {@code pom}, or {@code none}
 * @param note why there is nothing, for {@link Status#NONE}; otherwise empty
 */
public record License(Status status, Optional<LicenseExpression> expression, List<Declared> declared, String source, String note) {
    /** How far a license could be normalized. */
    public enum Status {
        SPDX("spdx"),
        UNKNOWN("unknown"),
        NONE("none");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** One license as declared: a name (or expression) and an optional URL. */
    public record Declared(String name, String url) {
        public Declared {
            name = name == null ? "" : name.strip();
            url = url == null ? "" : url.strip();
        }

        /** The name, or the URL when there is no name. */
        public String label() {
            return name.isEmpty() ? url : name;
        }
    }

    public License {
        declared = List.copyOf(declared);
        note = note == null ? "" : note;
    }

    /** Nothing was found; {@code note} says why. */
    public static License none(String source, String note) {
        return new License(Status.NONE, Optional.empty(), List.of(), source, note);
    }

    /** The manifest's {@code license} value: an SPDX expression, or kept as written and unknown. */
    public static License fromManifest(String value) {
        if (value == null || value.isBlank()) {
            return none("manifest", "the manifest declares no license");
        }
        List<Declared> declared = List.of(new Declared(value, ""));
        Optional<LicenseExpression> e = LicenseExpression.parse(value);
        if (e.isPresent() && e.get().known()) {
            return new License(Status.SPDX, e, declared, "manifest", "");
        }
        return new License(Status.UNKNOWN, Optional.empty(), declared, "manifest", "");
    }

    /**
     * Whether the license was read from content the lock verifies: a manifest at its locked
     * commit, whose tree matches the content hash. A POM from a local cache is not covered by the
     * lock, so what it says is information, not a verified fact.
     */
    public boolean verified() {
        return source.equals("manifest");
    }

    /** The normalized expression, or empty. */
    public String spdx() {
        return expression.map(LicenseExpression::render).orElse("");
    }

    /** One line for a person: the expression, or the declared names, or {@code none}. */
    public String describe() {
        return switch (status) {
            case SPDX -> spdx();
            case UNKNOWN -> "unknown: " + String.join(" | ", declared.stream().map(d -> "\"" + d.label() + "\"").toList());
            case NONE -> "none";
        };
    }
}
