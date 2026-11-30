package br.com.febasi.ingot.lock;

import java.util.Comparator;

/**
 * One {@code [[processor]]} entry of {@code ingot.lock} (ADR-0020, docs/lockfile.md): a jar of
 * the processor path of one package, with the SHA-256 of its file. The integration resolves the
 * path; the core records and checks the bytes ({@code br.com.febasi.ingot.processor.Processors}).
 *
 * @param pkg the package path whose processor path holds the jar
 * @param artifact {@code group:artifact}, followed by {@code :extension[:classifier]} for other than a plain jar
 * @param version the resolved version, never a range
 * @param hash {@code sha256:} and the hex SHA-256 of the file
 */
public record ProcessorLockEntry(String pkg, String artifact, String version, String hash) {
    /** The order of entries in the lock: package, artifact, version. */
    public static final Comparator<ProcessorLockEntry> ORDER = Comparator.comparing(ProcessorLockEntry::pkg)
            .thenComparing(ProcessorLockEntry::artifact).thenComparing(ProcessorLockEntry::version);

    /** {@code artifact:version}, for messages. */
    public String gav() {
        return artifact + ":" + version;
    }
}
