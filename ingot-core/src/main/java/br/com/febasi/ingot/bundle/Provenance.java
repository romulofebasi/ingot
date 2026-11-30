package br.com.febasi.ingot.bundle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code ingot.provenance}: the record at the root of a vendored tree or an exported bundle
 * (docs/bundle.md). It says what was copied (package path, version), where it came from
 * (source URL, tag, commit), what it must contain (the content hash and the SHA-256 of every
 * file), which {@code ingot.lock} it was written for, and which Ingot wrote it and when.
 *
 * <p>Parsing validates everything that can be checked without reading the tree: field
 * syntax, safe relative file paths, no duplicates, and that the listed file digests add up
 * to each package's content hash. {@link Bundle} checks the tree on disk against it.
 *
 * @param kind {@value #VENDOR}, {@value #EXPORT} or {@value #CACHE}: the command that wrote it
 * @param tool the Ingot that wrote it, for example {@code ingot 0.6.0}
 * @param created when it was written, an ISO-8601 instant in UTC
 * @param lock {@link br.com.febasi.ingot.lock.Lockfile#digest()} of the lock it was written for
 */
public record Provenance(String kind, String tool, String created, String lock, List<Entry> packages) {
    public static final String FILE_NAME = "ingot.provenance";
    public static final int FORMAT = 1;
    public static final String VENDOR = "vendor";
    public static final String EXPORT = "export";
    /** One package of a cache directory, written by {@code ingot store export} (ING-33, docs/cache.md). */
    public static final String CACHE = "cache";

    private static final Set<String> TOP = Set.of("provenance-version", "kind", "ingot", "created", "lock", "package");
    private static final Set<String> KEYS = Set.of("path", "version", "source", "tag", "commit", "hash", "files");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+-]*");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern HASH = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    /** One file of a package tree: its path relative to the package directory and {@code hex(sha256(content))}. */
    public record FileDigest(String path, String sha256) {}

    /**
     * One package: the fields of its {@code ingot.lock} entry and its files, sorted by the
     * UTF-8 bytes of their paths, as the content hash orders them.
     */
    public record Entry(String path, String version, String source, String tag, String commit, String hash, List<FileDigest> files) {
        public Entry {
            files = List.copyOf(files);
        }

        /** The package directory relative to the bundle root: {@code <path>@<version>}. */
        public String directory() {
            return path + "@" + version;
        }

        /** Whether this entry copies exactly the package {@code e} of a lock (dependencies aside). */
        public boolean copies(LockEntry e) {
            return path.equals(e.path()) && version.equals(e.version()) && source.equals(e.source()) && tag.equals(e.tag())
                    && commit.equals(e.commit()) && hash.equals(e.hash());
        }

        static Entry of(LockEntry e, List<FileDigest> files) {
            return new Entry(e.path(), e.version(), e.source(), e.tag(), e.commit(), e.hash(), sorted(files));
        }
    }

    public Provenance {
        packages = packages.stream().sorted((a, b) -> a.path().compareTo(b.path())).toList();
    }

    static List<FileDigest> sorted(List<FileDigest> files) {
        List<FileDigest> out = new ArrayList<>(files);
        out.sort((a, b) -> Arrays.compareUnsigned(a.path().getBytes(StandardCharsets.UTF_8), b.path().getBytes(StandardCharsets.UTF_8)));
        return List.copyOf(out);
    }

    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(FILE_NAME).append(": written by `")
                .append(switch (kind) {
                    case VENDOR -> "ingot vendor";
                    case CACHE -> "ingot store export";
                    default -> "ingot fetch --export";
                }).append("`. Do not edit.\n");
        sb.append("provenance-version = ").append(FORMAT).append('\n');
        field(sb, "kind", kind);
        field(sb, "ingot", tool);
        field(sb, "created", created);
        field(sb, "lock", lock);
        for (Entry e : packages) {
            sb.append("\n[[package]]\n");
            field(sb, "path", e.path());
            field(sb, "version", e.version());
            field(sb, "source", e.source());
            field(sb, "tag", e.tag());
            field(sb, "commit", e.commit());
            field(sb, "hash", e.hash());
            sb.append("files = [\n");
            for (FileDigest f : e.files()) {
                sb.append("  ").append(quote(f.sha256() + " " + f.path())).append(",\n");
            }
            sb.append("]\n");
        }
        return sb.toString();
    }

    /**
     * Parses and validates a provenance record; {@code source} names it in errors.
     *
     * @throws IngotException when the record is malformed or inconsistent
     */
    public static Provenance parse(String source, String text) {
        TomlTable root;
        try {
            root = TomlParser.parse(source, text);
        } catch (TomlException e) {
            throw new IngotException(e.getMessage(), e);
        }
        for (String k : root.keys()) {
            if (!TOP.contains(k)) {
                throw invalid(source, "unknown key \"" + k + "\"");
            }
        }
        if (!(root.get("provenance-version") instanceof Long v) || v != FORMAT) {
            throw invalid(source, "unsupported provenance-version " + root.get("provenance-version") + "; this ingot reads version " + FORMAT);
        }
        String kind = string(root, "kind", source);
        if (!kind.equals(VENDOR) && !kind.equals(EXPORT) && !kind.equals(CACHE)) {
            throw invalid(source, "kind must be \"" + VENDOR + "\", \"" + EXPORT + "\" or \"" + CACHE + "\"");
        }
        String tool = string(root, "ingot", source);
        String created = string(root, "created", source);
        try {
            Instant.parse(created);
        } catch (DateTimeParseException e) {
            throw invalid(source, "created must be an ISO-8601 instant such as 2026-11-29T12:00:00Z");
        }
        String lock = string(root, "lock", source);
        if (!HASH.matcher(lock).matches()) {
            throw invalid(source, "lock must be a sha256: digest");
        }
        List<Entry> entries = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        Object list = root.get("package");
        if (list != null && !(list instanceof List<?>)) {
            throw invalid(source, "package must be written as [[package]] tables");
        }
        for (Object o : list == null ? List.of() : (List<?>) list) {
            if (!(o instanceof TomlTable t)) {
                throw invalid(source, "package must be written as [[package]] tables");
            }
            Entry e = entry(t, source);
            if (!paths.add(e.path())) {
                throw invalid(source, "package " + e.path() + " is listed twice");
            }
            entries.add(e);
        }
        return new Provenance(kind, tool, created, lock, entries);
    }

    private static Entry entry(TomlTable t, String source) {
        for (String k : t.keys()) {
            if (!KEYS.contains(k)) {
                throw invalid(source, "unknown key \"" + k + "\" in [[package]]");
            }
        }
        String path = string(t, "path", source);
        String version = string(t, "version", source);
        String problem = packageProblem(path, version);
        if (problem != null) {
            throw invalid(source, problem);
        }
        String url = string(t, "source", source);
        String tag = t.has("tag") ? optional(t, "tag", source) : "";
        String commit = string(t, "commit", source);
        if (!COMMIT.matcher(commit).matches()) {
            throw invalid(source, "invalid commit \"" + commit + "\" of " + path);
        }
        String hash = string(t, "hash", source);
        if (!HASH.matcher(hash).matches()) {
            throw invalid(source, "invalid hash \"" + hash + "\" of " + path);
        }
        if (!(t.get("files") instanceof List<?> raw)) {
            throw invalid(source, path + " has no files array");
        }
        List<FileDigest> files = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        ContentHash sum = new ContentHash();
        for (Object o : raw) {
            if (!(o instanceof String line) || line.length() < 66 || line.charAt(64) != ' '
                    || !DIGEST.matcher(line.substring(0, 64)).matches()) {
                throw invalid(source, "each file of " + path + " must be \"<sha256 hex> <path>\"");
            }
            String file = line.substring(65);
            String bad = pathProblem(file);
            if (bad != null) {
                throw invalid(source, "unsafe file path \"" + file + "\" in " + path + ": " + bad);
            }
            if (!seen.add(file)) {
                throw invalid(source, "file " + file + " of " + path + " is listed twice");
            }
            files.add(new FileDigest(file, line.substring(0, 64)));
            sum.addDigest(file, line.substring(0, 64));
        }
        if (!sum.value().equals(hash)) {
            throw invalid(source, "the files listed for " + path + " do not add up to its hash " + hash);
        }
        return new Entry(path, version, url, tag, commit, hash, sorted(files));
    }

    /** Why a package path and version cannot name a directory {@code <path>@<version>}, or {@code null}. */
    static String packageProblem(String path, String version) {
        String problem = PackagePath.problem(path);
        if (problem != null) {
            return "invalid package path \"" + path + "\": " + problem;
        }
        if (!VERSION.matcher(version).matches()) {
            return "invalid version \"" + version + "\" of " + path;
        }
        return null;
    }

    /**
     * Why {@code path} is not a safe path relative to a package directory, or {@code null}:
     * it must be made of non-empty '/' segments other than '.' and '..', without a leading
     * '/', a backslash or a control character, so it can never name a file outside the tree.
     */
    static String pathProblem(String path) {
        if (path.isEmpty()) {
            return "empty path";
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return "control character";
            }
            if (c == '\\') {
                return "backslash";
            }
        }
        if (path.startsWith("/")) {
            return "absolute path";
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return "segment \"" + segment + "\"";
            }
        }
        return null;
    }

    private static String string(TomlTable t, String key, String source) {
        String v = optional(t, key, source);
        if (v.isEmpty()) {
            throw invalid(source, "missing " + key);
        }
        return v;
    }

    private static String optional(TomlTable t, String key, String source) {
        Object v = t.get(key);
        if (v == null) {
            return "";
        }
        if (!(v instanceof String s)) {
            throw invalid(source, key + " must be a string");
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < 0x20) {
                throw invalid(source, key + " contains a control character");
            }
        }
        return s;
    }

    private static IngotException invalid(String source, String message) {
        return new IngotException(source + ": " + message);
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
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
