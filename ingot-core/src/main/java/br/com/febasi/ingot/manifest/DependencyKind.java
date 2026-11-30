package br.com.febasi.ingot.manifest;

import java.util.Optional;

/**
 * How a dependency reaches the package's class paths and its consumers' (ADR-0017,
 * docs/manifest.md#dependency-kinds). Written in {@code ingot.toml} as {@code kind} and
 * {@code optional}; {@link #OPTIONAL} is {@code optional = true} on a {@code compile}
 * dependency.
 *
 * <pre>
 * kind           the package compiles  the package runs  consumers compile  consumers run
 * compile        yes                   yes               yes                yes
 * compile-only   yes                   no                no                 no
 * runtime-only   no                    yes               no                 yes
 * optional       yes                   yes               no                 no
 * </pre>
 *
 * <p>The kind never changes resolution: every dependency of a package in the build list is
 * resolved, selected by minimal version selection and locked, whatever its kind, because the
 * package is compiled in the build that consumes it. Kinds only decide which class paths a
 * selected package is on.
 */
public enum DependencyKind {
    /** The default: compiled against, run with, and inherited by consumers for both. */
    COMPILE("compile", true, true, true, true),
    /** Provided by the runtime (Maven {@code provided}, Gradle {@code compileOnly}). */
    COMPILE_ONLY("compile-only", true, false, false, false),
    /** Needed only to run (Maven {@code runtime}, Gradle {@code runtimeOnly}). */
    RUNTIME_ONLY("runtime-only", false, true, false, true),
    /** {@code optional = true}: the package uses it, consumers opt in by declaring it (Maven {@code <optional>}). */
    OPTIONAL("compile", true, true, false, false);

    private final String key;
    private final boolean compile;
    private final boolean runtime;
    private final boolean exportsCompile;
    private final boolean exportsRuntime;

    DependencyKind(String key, boolean compile, boolean runtime, boolean exportsCompile, boolean exportsRuntime) {
        this.key = key;
        this.compile = compile;
        this.runtime = runtime;
        this.exportsCompile = exportsCompile;
        this.exportsRuntime = exportsRuntime;
    }

    /** The value of {@code kind} in {@code ingot.toml} and {@code ingot.model/1}. */
    public String key() {
        return key;
    }

    /** Whether this is {@code optional = true}. */
    public boolean optional() {
        return this == OPTIONAL;
    }

    /** On the compile class path of the package that declares it. */
    public boolean compile() {
        return compile;
    }

    /** On the runtime class path of the package that declares it, when it is the root. */
    public boolean runtime() {
        return runtime;
    }

    /** On the compile class path of the declaring package's consumers. */
    public boolean exportsCompile() {
        return exportsCompile;
    }

    /** On the runtime class path of the declaring package's consumers. */
    public boolean exportsRuntime() {
        return exportsRuntime;
    }

    /** The kind spelled {@code kind = key} with {@code optional}, or empty for an unknown key or a combination that is refused. */
    public static Optional<DependencyKind> of(String key, boolean optional) {
        for (DependencyKind k : values()) {
            if (k != OPTIONAL && k.key.equals(key)) {
                if (!optional) {
                    return Optional.of(k);
                }
                return k == COMPILE ? Optional.of(OPTIONAL) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * The kind of one edge declared twice by one manifest: a git dependency on a package and a
     * {@code maven:} dependency the package {@code provides}. Equal kinds stay; {@link #COMPILE}
     * covers every other kind, so it wins; any other pair is ambiguous and gives empty.
     */
    public static Optional<DependencyKind> merge(DependencyKind a, DependencyKind b) {
        if (a == b) {
            return Optional.of(a);
        }
        if (a == COMPILE || b == COMPILE) {
            return Optional.of(COMPILE);
        }
        return Optional.empty();
    }

    /** One word for each kind: its {@link #key()}, or {@code optional}; {@link #ofLabel} reads it back. */
    public String label() {
        return this == OPTIONAL ? "optional" : key;
    }

    /** The kind whose {@link #label()} is {@code label}. */
    public static Optional<DependencyKind> ofLabel(String label) {
        for (DependencyKind k : values()) {
            if (k.label().equals(label)) {
                return Optional.of(k);
            }
        }
        return Optional.empty();
    }

    /** {@code kind = "..."} or {@code optional = true}, as a manifest spells it, for messages. */
    public String spelling() {
        return this == OPTIONAL ? "optional = true" : "kind = \"" + key + "\"";
    }
}
