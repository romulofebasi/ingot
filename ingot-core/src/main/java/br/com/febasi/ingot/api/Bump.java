package br.com.febasi.ingot.api;

import java.util.Locale;
import java.util.Optional;

/**
 * A semantic versioning level (ING-51, ADR-0021): what an API change requires, and what a
 * release bumps. Ordered from the smallest to the largest, so {@code a.compareTo(b) < 0} means
 * {@code a} is not enough for a change that requires {@code b}.
 */
public enum Bump {
    /** No visible API change. */
    PATCH,
    /** Additions only: every program that compiled and linked against the old API still does. */
    MINOR,
    /** A removal or an incompatible change. */
    MAJOR;

    /** {@code major}, {@code minor} or {@code patch}, as the command line and JSON write it. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The level named {@code text} ({@link #id()}), if it is one. */
    public static Optional<Bump> parse(String text) {
        for (Bump b : values()) {
            if (b.id().equals(text)) {
                return Optional.of(b);
            }
        }
        return Optional.empty();
    }
}
