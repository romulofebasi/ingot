package br.com.febasi.ingot.lock;

import java.util.List;

/** One {@code [[package]]} of {@code ingot.lock} (docs/lockfile.md). {@code tag} is empty for a revision. */
public record LockEntry(String path, String version, String source, String tag, String commit, String hash, List<String> dependencies) {
    public LockEntry {
        dependencies = List.copyOf(dependencies);
    }
}
