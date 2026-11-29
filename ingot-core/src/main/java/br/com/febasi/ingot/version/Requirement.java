package br.com.febasi.ingot.version;

/** What a manifest asks for: a minimum version (ADR-0003) or an exact commit (root only, ADR-0002). */
public sealed interface Requirement {
    /** At least {@code version}, within its major. */
    record Minimum(Version version) implements Requirement {
        @Override
        public String toString() {
            return version.toString();
        }
    }

    /** Exactly this commit: a full 40 or 64 hex digit object id. */
    record Revision(String commit) implements Requirement {
        @Override
        public String toString() {
            return "rev " + commit;
        }
    }
}
