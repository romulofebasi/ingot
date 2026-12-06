package br.com.febasi.ingot.lock;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.source.GitUrl;
import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Version;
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
 * @param maven the Maven section written by ingot-maven-resolver for standalone mode (ING-34),
 *     {@link MavenLock#EMPTY} when there is none. The core keeps it as it is when it rewrites
 *     the git entries; it is part of neither the inputs digest nor {@link #digest()}.
 * @param processors the {@code [[processor]]} section (ADR-0020): every jar of every package's
 *     annotation processor path, sorted by package, artifact and version. Additive like
 *     {@code maven}, and part of neither digest.
 * @param processorPaths the {@code [[processor-path]]} records: for each package with entries,
 *     the processors its path was resolved for and the digest of its entries, sorted by package
 * @param classpaths the {@code [[classpath]]} section (ING-74, ADR-0032): the Maven artifacts of
 *     the compile class path a bridge resolved for each package it compiled into the output cache,
 *     sorted by package, artifact and version. Additive like {@code processors}, and part of
 *     neither digest
 */
public record Lockfile(List<LockEntry> entries, String inputs, MavenLock maven, List<ProcessorLockEntry> processors,
        List<ProcessorPath> processorPaths, List<ClasspathLockEntry> classpaths) {
    public static final String FILE_NAME = "ingot.lock";
    public static final int FORMAT = 1;
    private static final Set<String> KEYS = Set.of("path", "version", "source", "subdir", "tag", "commit", "hash", "signer", "binding",
            "prebuilt", "dependencies");
    /** A recorded signer (ADR-0022): an SSH key fingerprint or a full OpenPGP fingerprint. */
    private static final java.util.regex.Pattern SIGNER = java.util.regex.Pattern.compile(
            "ssh:SHA256:[A-Za-z0-9+/]{43}|openpgp:([0-9A-F]{40}|[0-9A-F]{64})");
    private static final Set<String> MAVEN_KEYS = Set.of("artifact", "version", "scope", "repository", "hash", "dependencies");
    private static final Set<String> PROCESSOR_KEYS = Set.of("package", "artifact", "version", "hash");
    private static final Set<String> PROCESSOR_PATH_KEYS = Set.of("package", "processors", "digest");
    private static final Set<String> CLASSPATH_KEYS = Set.of("package", "artifact", "version", "hash");
    /** Names what the inputs digest covers; change it whenever resolution reads something new. */
    private static final String INPUTS_DOMAIN = "ingot.lock inputs 1\n";
    /** Names what {@link #digest()} covers. */
    private static final String PACKAGES_DOMAIN = "ingot.lock packages 1\n";

    public Lockfile {
        List<LockEntry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparing(LockEntry::path));
        entries = List.copyOf(sorted);
        inputs = inputs == null ? "" : inputs;
        maven = maven == null ? MavenLock.EMPTY : maven;
        List<ProcessorLockEntry> pinned = new ArrayList<>(processors == null ? List.of() : processors);
        pinned.sort(ProcessorLockEntry.ORDER);
        processors = List.copyOf(pinned);
        List<ProcessorPath> paths = new ArrayList<>(processorPaths == null ? List.of() : processorPaths);
        paths.sort(Comparator.comparing(ProcessorPath::pkg));
        processorPaths = List.copyOf(paths);
        List<ClasspathLockEntry> resolved = new ArrayList<>(classpaths == null ? List.of() : classpaths);
        resolved.sort(ClasspathLockEntry.ORDER);
        classpaths = List.copyOf(resolved);
    }

    /** A lock without a class path section. */
    public Lockfile(List<LockEntry> entries, String inputs, MavenLock maven, List<ProcessorLockEntry> processors,
            List<ProcessorPath> processorPaths) {
        this(entries, inputs, maven, processors, processorPaths, List.of());
    }

    /** A lock without a processor section. */
    public Lockfile(List<LockEntry> entries, String inputs, MavenLock maven) {
        this(entries, inputs, maven, List.of(), List.of());
    }

    /** A lock without a Maven section. */
    public Lockfile(List<LockEntry> entries, String inputs) {
        this(entries, inputs, MavenLock.EMPTY);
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
        if (root.trust().declared()) {
            // Only with trust declarations (ADR-0022), so the digest of every earlier lock is unchanged.
            sb.append(root.trust().canonical());
        }
        if (root.usesSignedPrebuilts()) {
            // Only with the opt-in (ADR-0027), so the digest of every earlier lock is unchanged.
            sb.append("prebuilt signed\n");
        }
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
        return new Lockfile(entries, inputs(root, entries), maven, processors, processorPaths, classpaths);
    }

    /** This lock with {@code section} as its Maven section. */
    public Lockfile withMaven(MavenLock section) {
        return new Lockfile(entries, inputs, section, processors, processorPaths, classpaths);
    }

    /** This lock with {@code section} and {@code paths} as its processor section. */
    public Lockfile withProcessors(List<ProcessorLockEntry> section, List<ProcessorPath> paths) {
        return new Lockfile(entries, inputs, maven, section, paths, classpaths);
    }

    /** This lock with {@code entries} as the {@code [[classpath]]} entries of {@code pkg}, replacing the ones it had. */
    public Lockfile withClasspath(String pkg, List<ClasspathLockEntry> entries) {
        List<ClasspathLockEntry> next = new ArrayList<>(classpaths.stream().filter(e -> !e.pkg().equals(pkg)).toList());
        next.addAll(entries);
        return new Lockfile(this.entries, inputs, maven, processors, processorPaths, next);
    }

    /** The {@code [[classpath]]} entries of {@code pkg}, in lock order. */
    public List<ClasspathLockEntry> classpath(String pkg) {
        return classpaths.stream().filter(e -> e.pkg().equals(pkg)).toList();
    }

    /** The {@code [[processor-path]]} record of {@code pkg}. */
    public Optional<ProcessorPath> processorPath(String pkg) {
        return processorPaths.stream().filter(p -> p.pkg().equals(pkg)).findFirst();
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
        if (!maven.inputs().isEmpty()) {
            field(sb, "maven-inputs", maven.inputs());
        }
        sb.append(packages(entries));
        for (MavenLockEntry m : maven.artifacts()) {
            sb.append("\n[[maven]]\n");
            field(sb, "artifact", m.artifact());
            field(sb, "version", m.version());
            field(sb, "scope", m.scope());
            if (!m.repository().isEmpty()) {
                field(sb, "repository", m.repository());
            }
            field(sb, "hash", m.hash());
            list(sb, "dependencies", m.dependencies());
        }
        for (ProcessorLockEntry p : processors) {
            sb.append("\n[[processor]]\n");
            field(sb, "package", p.pkg());
            field(sb, "artifact", p.artifact());
            field(sb, "version", p.version());
            field(sb, "hash", p.hash());
        }
        for (ProcessorPath p : processorPaths) {
            sb.append("\n[[processor-path]]\n");
            field(sb, "package", p.pkg());
            list(sb, "processors", p.processors());
            field(sb, "digest", p.digest());
        }
        for (ClasspathLockEntry c : classpaths) {
            sb.append("\n[[classpath]]\n");
            field(sb, "package", c.pkg());
            field(sb, "artifact", c.artifact());
            field(sb, "version", c.version());
            field(sb, "hash", c.hash());
        }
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
            if (!e.signer().isEmpty()) {
                // Written only for a tag a trust policy verified (ADR-0022): every other entry is
                // byte for byte what Ingot 0.8 wrote.
                field(sb, "signer", e.signer());
            }
            if (!e.binding().isEmpty()) {
                // Only for a signer verified under bind = "message" (ING-60).
                field(sb, "binding", e.binding());
            }
            if (!e.prebuilt().isEmpty()) {
                // Written only for a binary a verified tag vouches for (ADR-0027): every other entry is
                // byte for byte what Ingot 0.9 wrote.
                field(sb, "prebuilt", e.prebuilt());
            }
            list(sb, "dependencies", e.dependencies());
        }
        return sb.toString();
    }

    private static void list(StringBuilder sb, String key, List<String> values) {
        sb.append(key).append(" = [");
        for (int i = 0; i < values.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(quote(values.get(i)));
        }
        sb.append("]\n");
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
        List<MavenLockEntry> maven = new ArrayList<>();
        Object artifacts = root.get("maven");
        if (artifacts instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof TomlTable t) {
                    maven.add(mavenEntry(t));
                }
            }
        } else if (artifacts != null) {
            throw new TomlException(root.entry("maven").keyPosition(), "maven must be written as [[maven]] tables");
        }
        List<ProcessorLockEntry> processors = new ArrayList<>();
        Object pinned = root.get("processor");
        if (pinned instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof TomlTable t) {
                    keys(t, PROCESSOR_KEYS, "processor");
                    processors.add(new ProcessorLockEntry(required(t, "package", "processor"), required(t, "artifact", "processor"),
                            required(t, "version", "processor"), required(t, "hash", "processor")));
                }
            }
        } else if (pinned != null) {
            throw new TomlException(root.entry("processor").keyPosition(), "processor must be written as [[processor]] tables");
        }
        List<ProcessorPath> paths = new ArrayList<>();
        Object records = root.get("processor-path");
        if (records instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof TomlTable t) {
                    keys(t, PROCESSOR_PATH_KEYS, "processor-path");
                    paths.add(new ProcessorPath(required(t, "package", "processor-path"), strings(t, "processors"),
                            required(t, "digest", "processor-path")));
                }
            }
        } else if (records != null) {
            throw new TomlException(root.entry("processor-path").keyPosition(), "processor-path must be written as [[processor-path]] tables");
        }
        List<ClasspathLockEntry> classpaths = new ArrayList<>();
        Object resolved = root.get("classpath");
        if (resolved instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof TomlTable t) {
                    keys(t, CLASSPATH_KEYS, "classpath");
                    classpaths.add(new ClasspathLockEntry(required(t, "package", "classpath"), required(t, "artifact", "classpath"),
                            required(t, "version", "classpath"), required(t, "hash", "classpath")));
                }
            }
        } else if (resolved != null) {
            throw new TomlException(root.entry("classpath").keyPosition(), "classpath must be written as [[classpath]] tables");
        }
        return new Lockfile(entries, inputs, new MavenLock(optional(root, "maven-inputs"), maven), processors, paths, classpaths);
    }

    private static LockEntry entry(TomlTable t) {
        keys(t, KEYS, "package");
        String subdir = optional(t, "subdir");
        if (!subdir.isEmpty()) {
            String problem = PackagePath.subdirectoryProblem(subdir);
            if (problem != null) {
                throw new TomlException(t.entry("subdir").valuePosition(), "subdir: " + problem);
            }
        }
        String source = required(t, "source", "package");
        String bad = GitUrl.problem(source);
        if (bad != null) {
            // A tampered lock must not hand git an option either (ING-71).
            throw new TomlException(t.entry("source").valuePosition(), "source must be " + GitUrl.FORMS + ": " + bad);
        }
        String signer = optional(t, "signer");
        if (!signer.isEmpty() && !SIGNER.matcher(signer).matches()) {
            throw new TomlException(t.entry("signer").valuePosition(),
                    "signer must be ssh:SHA256:<fingerprint> or openpgp:<full fingerprint>; regenerate the file with `ingot lock`");
        }
        String binding = optional(t, "binding");
        if (!binding.isEmpty() && (!binding.equals(LockEntry.BOUND) || signer.isEmpty())) {
            throw new TomlException(t.entry("binding").valuePosition(), "binding must be \"" + LockEntry.BOUND
                    + "\", next to a signer; regenerate the file with `ingot lock`");
        }
        String prebuilt = optional(t, "prebuilt");
        if (!prebuilt.isEmpty() && (signer.isEmpty() || !LockEntry.PREBUILT.matcher(prebuilt).matches())) {
            throw new TomlException(t.entry("prebuilt").valuePosition(), "prebuilt must be \"java=<release> recipe=<n>"
                    + " closure=sha256:<hex> jar=sha256:<hex> sources=sha256:<hex>\", next to a signer; regenerate the file with `ingot lock`");
        }
        String version = required(t, "version", "package");
        String tag = optional(t, "tag");
        if (!tag.isEmpty() && !Version.fromTag(tag, subdir).map(Version::toString).filter(version::equals).isPresent()) {
            // A tagged entry is the release its tag names: a lock must not call v1.0.0 version 9.9.9 (ING-82).
            throw new TomlException(t.entry("version").valuePosition(), "version \"" + version + "\" is not the version of its tag \""
                    + tag + "\"" + (subdir.isEmpty() ? "" : " in " + subdir) + "; regenerate the file with `ingot lock`");
        }
        return new LockEntry(required(t, "path", "package"), version, source,
                subdir, tag, required(t, "commit", "package"), required(t, "hash", "package"),
                strings(t, "dependencies"), signer, binding, prebuilt);
    }

    private static MavenLockEntry mavenEntry(TomlTable t) {
        keys(t, MAVEN_KEYS, "maven");
        return new MavenLockEntry(required(t, "artifact", "maven"), required(t, "version", "maven"), required(t, "scope", "maven"),
                optional(t, "repository"), required(t, "hash", "maven"), strings(t, "dependencies"));
    }

    private static void keys(TomlTable t, Set<String> allowed, String table) {
        for (String k : t.keys()) {
            if (!allowed.contains(k)) {
                throw new TomlException(t.entry(k).keyPosition(), "unknown key \"" + k + "\" in [[" + table + "]]");
            }
        }
    }

    private static List<String> strings(TomlTable t, String key) {
        List<String> out = new ArrayList<>();
        TomlTable.Entry d = t.entry(key);
        if (d != null) {
            if (!(d.value() instanceof List<?> list)) {
                throw new TomlException(d.valuePosition(), key + " must be an array of strings");
            }
            for (Object o : list) {
                if (!(o instanceof String s)) {
                    throw new TomlException(d.valuePosition(), key + " must be an array of strings");
                }
                out.add(s);
            }
        }
        return out;
    }

    private static String required(TomlTable t, String key, String table) {
        String v = optional(t, key);
        if (v.isEmpty()) {
            throw new TomlException(t.position(), "[[" + table + "]] is missing " + key);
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
