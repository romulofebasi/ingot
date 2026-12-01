package br.com.febasi.ingot.lock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * One {@code [[processor-path]]} entry of {@code ingot.lock} (ADR-0020 rule 7): the processors a
 * package declared when its processor path was last resolved, and the digest of that path's
 * {@code [[processor]]} entries. A lock answers for a processor path only when this record names
 * exactly the processors the manifest declares and its digest matches the entries, so a hand edit
 * of the entries (an added, swapped or removed jar) never takes the fast path.
 *
 * @param pkg the package path, or {@code .} for the root package
 * @param processors the declared processors ({@code group:artifact:version}), in declaration order
 * @param digest {@link #digest} of the package's entries for those processors
 */
public record ProcessorPath(String pkg, List<String> processors, String digest) {
    /** Names what {@link #digest} covers; change it whenever the entries gain a field. */
    private static final String DOMAIN = "ingot.lock processor-path 1\n";

    public ProcessorPath {
        processors = List.copyOf(processors);
    }

    /** The record of {@code pkg} whose path, resolved for {@code processors}, is {@code entries}. */
    public static ProcessorPath of(String pkg, List<String> processors, List<ProcessorLockEntry> entries) {
        return new ProcessorPath(pkg, processors, digest(pkg, processors, entries));
    }

    /** Whether this record vouches for {@code entries} (the package's) as the path of {@code declared}. */
    public boolean answers(List<String> declared, List<ProcessorLockEntry> entries) {
        return processors.equals(declared) && digest.equals(digest(pkg, declared, entries));
    }

    /**
     * The SHA-256 of the package, its declared processors in order, and every entry of the
     * package (artifact, version, hash), in lock order.
     */
    public static String digest(String pkg, List<String> processors, List<ProcessorLockEntry> entries) {
        List<ProcessorLockEntry> sorted = new ArrayList<>(entries.stream().filter(e -> e.pkg().equals(pkg)).toList());
        sorted.sort(ProcessorLockEntry.ORDER);
        StringBuilder sb = new StringBuilder(DOMAIN).append("package ").append(pkg).append('\n');
        processors.forEach(p -> sb.append("processor ").append(p).append('\n'));
        sorted.forEach(e -> sb.append("jar ").append(e.artifact()).append(' ').append(e.version()).append(' ').append(e.hash()).append('\n'));
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
