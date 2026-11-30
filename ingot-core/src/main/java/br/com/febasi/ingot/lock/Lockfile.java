package br.com.febasi.ingot.lock;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * {@code ingot.lock}: the integrity record of a resolution (ADR-0004). Rendering is
 * deterministic (sorted entries, fixed field order), so an unchanged resolution produces a
 * byte-identical file and review diffs show only real changes.
 *
 * @param inputs the {@link #inputs(Manifest, List) inputs digest} this lock was written for,
 *     or empty for a lock written by Ingot 0.2.0 or edited by hand without one
 */
public record Lockfile(List<LockEntry> entries, String inputs) {
    public static final String FILE_NAME = "ingot.lock";
    public static final int FORMAT = 1;
    private static final Set<String> KEYS = Set.of("path", "version", "source", "subdir", "tag", "commit", "hash", "dependencies");
    /** Names what the inputs digest covers; change it whenever resolution reads something new. */
    private static final String INPUTS_DOMAIN = "ingot.lock inputs 1\n";
    /** Names what {@link #digest()} covers. */
    private static final String PACKAGES_DOMAIN = "ingot.lock packages 1\n";

    public Lockfile {
        List<LockEntry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparing(LockEntry::path));
        entries = List.copyOf(sorted);
        inputs = inputs == null ? "" : inputs;
    }

    /** A lock without an inputs digest. */
    public Lockfile(List<LockEntry> entries) {
        this(entries, "");
    }

    /**
     * The digest that lets a command trust this file without asking the git hosts again
     * (docs/lockfile.md, "The fast path"). It covers everything resolution reads from the
     * root manifest (each git dependency and dev-dependency: path, requirement and URL, in
     * a canonical order) and the {@code [[package]]} entries themselves, so a changed
     * manifest, a hand-edited entry or a lock rewritten by an older Ingot no longer matches.
     * Dependency manifests are not hashed separately: each is fixed by its locked commit.
     */
    public static String inputs(Manifest root, List<LockEntry> entries) {
        List<String> lines = new ArrayList<>();
        for (GitDependency d : root.gitDependencies()) {
            lines.add(line("dependency", d));
        }
        for (GitDependency d : root.gitDevDependencies()) {
            lines.add(line("dev-dependency", d));
        }
        lines.sort(Comparator.naturalOrder());
        StringBuilder sb = new StringBuilder(INPUTS_DOMAIN);
        lines.forEach(sb::append);
        sb.append(packages(new Lockfile(entries).entries()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }

    /** The subdirectory is added only when there is one, so the digest of every earlier lock is unchanged. */
    private static String line(String kind, GitDependency d) {
        return kind + " " + quote(d.path()) + " " + quote(d.requirement().toString()) + " " + quote(d.url())
                + (d.subdir().isEmpty() ? "" : " " + quote(d.subdir())) + "\n";
    }

    /**
     * The digest of the {@code [[package]]} entries alone, without the inputs digest. A vendored
     * tree or an exported bundle records it (docs/bundle.md), so a bundle written for another
     * lock is recognized even when the manifest that produced the lock is not at hand.
     */
    public String digest() {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest((PACKAGES_DOMAIN + packages(entries)).getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }

    /** This lock with its inputs digest recomputed for {@code root}. */
    public Lockfile withInputs(Manifest root) {
        return new Lockfile(entries, inputs(root, entries));
    }

    public Optional<LockEntry> find(String path) {
        return entries.stream().filter(e -> e.path().equals(path)).findFirst();
    }

    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("# ingot.lock: generated by `ingot lock`. Do not edit.\n");
        sb.append("lock-version = ").append(FORMAT).append('\n');
        if (!inputs.isEmpty()) {
            field(sb, "inputs", inputs);
        }
        sb.append(packages(entries));
        return sb.toString();
    }

    private static String packages(List<LockEntry> entries) {
        StringBuilder sb = new StringBuilder();
        for (LockEntry e : entries) {
            sb.append("\n[[package]]\n");
            field(sb, "path", e.path());
            field(sb, "version", e.version());
            field(sb, "source", e.source());
            if (!e.subdir().isEmpty()) {
                // Written only for a package in a subdirectory (ADR-0016): every other entry, and
                // so every lock without such a package, is byte for byte what Ingot 0.5 wrote.
                field(sb, "subdir", e.subdir());
            }
            field(sb, "tag", e.tag());
            field(sb, "commit", e.commit());
            field(sb, "hash", e.hash());
            sb.append("dependencies = [");
            for (int i = 0; i < e.dependencies().size(); i++) {
                sb.append(i == 0 ? "" : ", ").append(quote(e.dependencies().get(i)));
            }
            sb.append("]\n");
        }
        return sb.toString();
    }

    private static void field(StringBuilder sb, String key, String value) {
        sb.append(key).append(" = ").append(quote(value)).append('\n');
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /** Reads {@code dir/ingot.lock}, or returns empty when it does not exist. */
    public static Optional<Lockfile> read(Path dir) {
        Path file = dir.resolve(FILE_NAME);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(parse(file.toString(), Files.readString(file, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    public static Lockfile parse(String source, String text) {
        TomlTable root = TomlParser.parse(source, text);
        TomlTable.Entry format = root.entry("lock-version");
        if (format == null) {
            throw new TomlException(new Position(source, 1, 1), "missing lock-version; regenerate the file with `ingot lock`");
        }
        if (!(format.value() instanceof Long v) || v != FORMAT) {
            throw new TomlException(format.valuePosition(), "unsupported lock-version " + format.value()
                    + "; this ingot reads version " + FORMAT);
        }
        String inputs = optional(root, "inputs");
        List<LockEntry> entries = new ArrayList<>();
        Object packages = root.get("package");
        if (packages instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof TomlTable t) {
                    entries.add(entry(t));
                }
            }
        } else if (packages != null) {
            throw new TomlException(root.entry("package").keyPosition(), "package must be written as [[package]] tables");
        }
        return new Lockfile(entries, inputs);
    }

    private static LockEntry entry(TomlTable t) {
        for (String k : t.keys()) {
            if (!KEYS.contains(k)) {
                throw new TomlException(t.entry(k).keyPosition(), "unknown key \"" + k + "\" in [[package]]");
            }
        }
        List<String> deps = new ArrayList<>();
        TomlTable.Entry d = t.entry("dependencies");
        if (d != null) {
            if (!(d.value() instanceof List<?> list)) {
                throw new TomlException(d.valuePosition(), "dependencies must be an array of strings");
            }
            for (Object o : list) {
                if (!(o instanceof String s)) {
                    throw new TomlException(d.valuePosition(), "dependencies must be an array of strings");
                }
                deps.add(s);
            }
        }
        String subdir = optional(t, "subdir");
        if (!subdir.isEmpty()) {
            String problem = PackagePath.subdirectoryProblem(subdir);
            if (problem != null) {
                throw new TomlException(t.entry("subdir").valuePosition(), "subdir: " + problem);
            }
        }
        return new LockEntry(required(t, "path"), required(t, "version"), required(t, "source"), subdir, optional(t, "tag"),
                required(t, "commit"), required(t, "hash"), deps);
    }

    private static String required(TomlTable t, String key) {
        String v = optional(t, key);
        if (v.isEmpty()) {
            throw new TomlException(t.position(), "[[package]] is missing " + key);
        }
        return v;
    }

    private static String optional(TomlTable t, String key) {
        TomlTable.Entry e = t.entry(key);
        if (e == null) {
            return "";
        }
        if (e.value() instanceof String s) {
            return s;
        }
        throw new TomlException(e.valuePosition(), key + " must be a string");
    }
}
