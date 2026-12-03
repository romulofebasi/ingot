package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.AnnotationProcessor;
import br.com.febasi.ingot.manifest.Dependency;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.version.Version;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Why each package of a build list is at its version, and why another version is not
 * ({@code ingot why} and {@code ingot why-not}, ING-48, docs/why.md).
 *
 * <p>It answers from a {@link Resolver.Trace}: every requirement the resolver read, in the
 * order it read them. Under MVS (ADR-0003) the selected version of a package is the highest
 * minimum any visited manifest states, so the requirement that names exactly that version is
 * the decisive one; the first in traversal order is shown, which also gives the shortest chain
 * from the root. A visited version was reached by the first requirement that named it, so each
 * chain is followed back to the root through those requirements. A root {@code rev} pins its
 * package and overrides every other requirement on it.
 */
public final class Explanation {
    public static final String WHY_SCHEMA = "ingot.why/1";
    public static final String WHY_NOT_SCHEMA = "ingot.why-not/1";

    /** A workspace member: its package path, the file its manifest was read from, and the manifest. */
    public record Member(String path, String file, Manifest manifest) {}

    /** Who states a requirement. */
    public enum By {
        ROOT, MEMBER, PACKAGE;

        String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** What a requirement did to the version of the package it names. */
    public enum Effect {
        /** It names the selected version: MVS took its minimum, the highest of all. */
        DECISIVE("decisive"),
        /** A minimum at or below the selected version: met, but another requirement decided. */
        SATISFIED("satisfied"),
        /** A root {@code rev}: it fixes the package to a commit. */
        PIN("pin"),
        /** A minimum on a package the root pins by {@code rev}: ignored. */
        OVERRIDDEN("overridden"),
        /** A {@code maven:} requirement a selected package {@code provides}: the package replaces it. */
        REPLACED("replaced"),
        /** A {@code maven:} requirement handed to Gradle or Maven, which choose its version. */
        PASSED_THROUGH("passed-through");

        private final String key;

        Effect(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

    /**
     * One requirement as a manifest states it.
     *
     * @param from the requiring package or member; {@code null} for the root manifest
     * @param fromVersion the requiring package's version, {@value ResolvedPackage#REVISION}, or
     *     {@code null} for the root and members
     * @param fromSelected the requiring version is in the build list; false when a higher version
     *     of that package superseded it (MVS still counts its requirements)
     * @param file the manifest, relative to the project for the root and members, else
     *     {@code path@commit/ingot.toml}; {@code null} when unknown
     * @param line its line in {@code file}, or 0 when unknown
     * @param kind {@code compile}, {@code compile-only}, {@code runtime-only}, {@code optional} or {@code dev}
     */
    public record Requirement(By by, String from, String fromVersion, boolean fromSelected, String file, int line, String path,
            String requirement, String kind, Effect effect) {

        /** The requirement in one line: who states it, where, and what. */
        public String describe() {
            String who = switch (by) {
                case ROOT -> "the root";
                case MEMBER -> "member " + from;
                case PACKAGE -> from + " " + fromVersion + (fromSelected ? "" : " (superseded)");
            };
            return who + " requires " + path + " " + requirement + (kind.equals("compile") ? "" : " [" + kind + "]")
                    + (file == null ? "" : " (" + location() + ")");
        }

        /** {@code file:line}, or the file alone when the line is unknown. */
        public String location() {
            return file == null ? "" : line > 0 ? file + ":" + line : file;
        }

        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("by", by.key());
            m.put("package", from);
            m.put("version", fromVersion);
            m.put("selected", fromSelected);
            m.put("file", file);
            m.put("line", line > 0 ? line : null);
            m.put("requires", path);
            m.put("requirement", requirement);
            m.put("kind", kind);
            m.put("effect", effect.key());
            return m;
        }
    }

    /** Where a package of the explanation stands. */
    public enum Status {
        /** In the build list at a tagged version MVS selected. */
        SELECTED,
        /** In the build list at a commit the root pins by {@code rev}. */
        PINNED,
        /** A workspace member: built from the workspace, never selected from git (ADR-0016). */
        MEMBER,
        /** A {@code maven:} coordinate a selected package {@code provides} (ADR-0006). */
        PROVIDED,
        /** A {@code maven:} coordinate handed to Gradle or Maven. */
        MAVEN,
        /** An annotation processor: resolved apart from the build list (ADR-0020). */
        PROCESSOR,
        /** Nothing reached requires it. */
        ABSENT;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Whether {@code ingot.lock} records the build list explained here. */
    public enum LockState {
        CURRENT, STALE, ABSENT;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The answer of {@code ingot why}.
     *
     * @param version the selected version, {@value ResolvedPackage#REVISION} for a pin, or {@code null}
     * @param chain from the root to {@code decisive}, which is last; empty without one
     * @param others every other requirement on it, in traversal order
     * @param replaces for a package that {@code provides} Maven coordinates, the requirements on them it replaces
     * @param providedBy for a {@link Status#PROVIDED} coordinate, the package that replaces it
     */
    public record Why(String path, Status status, String version, String commit, Requirement decisive, List<Requirement> chain,
            List<Requirement> others, Map<String, List<Requirement>> replaces, String providedBy, LockState lock) {

        public Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schema", WHY_SCHEMA);
            m.put("path", path);
            m.put("status", status.key());
            m.put("version", version);
            m.put("commit", commit);
            m.put("lock", lock.key());
            m.put("decisive", decisive == null ? null : decisive.json());
            m.put("chain", chain.stream().map(Requirement::json).toList());
            m.put("others", others.stream().map(Requirement::json).toList());
            List<Object> replaced = new ArrayList<>();
            replaces.forEach((c, rs) -> {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("coordinate", c);
                r.put("requirements", rs.stream().map(Requirement::json).toList());
                replaced.add(r);
            });
            m.put("replaces", replaced);
            m.put("providedBy", providedBy);
            return m;
        }
    }

    /** Why a version is not selected. */
    public enum Reason {
        /** It is the selected version. */
        SELECTED,
        /** It is below the selected version: a requirement asks for more, and MVS never goes down. */
        BELOW,
        /** It is of another major than every requirement: MVS never crosses a major. */
        MAJOR,
        /** A pre-release nothing names: pre-releases are selected only when required exactly. */
        PRERELEASE,
        /** The host has no tag for it, as far as the listing at hand tells. */
        NO_TAG,
        /** Nothing requires it: MVS never selects a version nobody asked for. */
        ABOVE,
        /** The root pins the package by {@code rev}. */
        PINNED,
        /** The package is a workspace member, built from the workspace. */
        MEMBER,
        /** Nothing in the build list requires the package. */
        ABSENT;

        public String key() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /** What the listing at hand says about the tag of a version. */
    public enum TagState {
        PRESENT, ABSENT, UNKNOWN;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The tag of a version and what is known of it.
     *
     * @param name the tag ({@code v2.0.0}, or {@code lib/v2.0.0} for a package in a subdirectory)
     * @param source {@code host} (read now with {@code --refresh}), {@code freshness} (the
     *     freshness record of the last host read) or {@code mirror} (the tags of the local
     *     mirror as last fetched); {@code null} when nothing at hand lists the tags
     * @param read when that listing was read from the host, when known
     */
    public record Tag(String name, TagState state, String source, Instant read) {
        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("state", state.key());
            m.put("source", source);
            m.put("read", read == null ? null : read.toString());
            return m;
        }
    }

    /**
     * The answer of {@code ingot why-not}.
     *
     * @param selected the selected version, {@value ResolvedPackage#REVISION}, or {@code null}
     * @param blocking the requirements that keep the version out: for {@link Reason#BELOW} every
     *     requirement above it, for {@link Reason#MAJOR} every requirement on the package (each
     *     names the selected major), for {@link Reason#PINNED} the pin, for
     *     {@link Reason#SELECTED} the decisive requirement; empty otherwise
     * @param direct the root or a member requires the package, so {@code ingot update} can raise it
     * @param tag the tag of the version; {@code null} for a package outside the build list
     */
    public record WhyNot(String path, Version version, String selected, Reason reason, List<Requirement> blocking, boolean direct,
            Tag tag, LockState lock) {

        public Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schema", WHY_NOT_SCHEMA);
            m.put("path", path);
            m.put("version", version.toString());
            m.put("selected", selected);
            m.put("reason", reason.key());
            m.put("blocking", blocking.stream().map(Requirement::json).toList());
            m.put("direct", direct);
            m.put("tag", tag == null ? null : tag.json());
            m.put("lock", lock.key());
            return m;
        }
    }

    private final Resolution resolution;
    private final List<Resolver.Edge> edges;
    private final Map<String, Member> membersByFile = new HashMap<>();
    private final List<Member> members;
    private final Path dir;
    private final LockState lock;
    /** The first requirement that named each visited {@code path@version}: why it was visited. */
    private final Map<String, Integer> visitedBy = new HashMap<>();
    private final Set<String> pinned = new HashSet<>();

    /**
     * @param trace the resolution of the project's root (in a workspace, the root with every
     *     member's requirements) and the requirements it read
     * @param dir the project directory, which manifest files are shown relative to
     * @param members the workspace members, empty for a single package
     * @param lock the project's {@code ingot.lock}, to say whether it records this build list
     */
    public Explanation(Resolver.Trace trace, Path dir, List<Member> members, Optional<Lockfile> lock) {
        this.resolution = trace.outcome().resolution();
        this.edges = trace.edges();
        this.members = List.copyOf(members);
        this.dir = dir;
        members.forEach(m -> membersByFile.put(m.file(), m));
        for (ResolvedPackage p : resolution.packages()) {
            if (ResolvedPackage.REVISION.equals(p.version())) {
                pinned.add(p.path());
            }
        }
        for (int i = 0; i < edges.size(); i++) {
            GitDependency d = edges.get(i).dependency();
            if (!pinned.contains(d.path()) && d.requirement() instanceof br.com.febasi.ingot.version.Requirement.Minimum min) {
                visitedBy.putIfAbsent(d.path() + "@" + min.version(), i);
            }
        }
        this.lock = lock.map(this::state).orElse(LockState.ABSENT);
    }

    public Resolution resolution() {
        return resolution;
    }

    public LockState lock() {
        return lock;
    }

    private LockState state(Lockfile l) {
        List<String> locked = l.entries().stream().map(e -> e.path() + " " + e.version() + " " + e.commit()).sorted().toList();
        List<String> resolved = resolution.packages().stream().map(p -> p.path() + " " + p.version() + " " + p.commit()).sorted().toList();
        return locked.equals(resolved) ? LockState.CURRENT : LockState.STALE;
    }

    /** Why {@code path} (a package path, or {@code maven:group:artifact}) is where it is. */
    public Why why(String path) {
        if (path.startsWith("maven:")) {
            return whyMaven(path.substring("maven:".length()));
        }
        Optional<ResolvedPackage> found = resolution.find(path);
        if (found.isEmpty()) {
            Status status = memberPath(path) ? Status.MEMBER : Status.ABSENT;
            return new Why(path, status, null, null, null, List.of(), memberRequirements(path), Map.of(), null, lock);
        }
        ResolvedPackage p = found.get();
        List<Integer> on = edgesOn(path);
        Integer decisive = decisive(p);
        List<Requirement> others = new ArrayList<>();
        for (int i : on) {
            if (decisive == null || i != decisive) {
                others.add(requirement(i, effect(i, p)));
            }
        }
        Map<String, List<Requirement>> replaces = new LinkedHashMap<>();
        for (String coordinate : p.manifest().pkg().provides()) {
            replaces.put(coordinate, mavenRequirements(coordinate, Effect.REPLACED));
        }
        Status status = pinned.contains(path) ? Status.PINNED : Status.SELECTED;
        List<Requirement> chain = decisive == null ? List.of() : chain(decisive);
        return new Why(path, status, p.version(), p.commit(), decisive == null ? null : requirement(decisive, effect(decisive, p)),
                chain, others, replaces, null, lock);
    }

    /** The requirement that set the version of {@code p}: its pin, or the first that names the selected version. */
    private Integer decisive(ResolvedPackage p) {
        for (int i : edgesOn(p.path())) {
            GitDependency d = edges.get(i).dependency();
            if (pinned.contains(p.path()) ? d.requirement() instanceof br.com.febasi.ingot.version.Requirement.Revision
                    : d.requirement() instanceof br.com.febasi.ingot.version.Requirement.Minimum min
                    && min.version().toString().equals(p.version())) {
                return i;
            }
        }
        return null;
    }

    private Effect effect(int i, ResolvedPackage p) {
        GitDependency d = edges.get(i).dependency();
        if (d.requirement() instanceof br.com.febasi.ingot.version.Requirement.Revision) {
            return Effect.PIN;
        }
        if (pinned.contains(p.path())) {
            return Effect.OVERRIDDEN;
        }
        Integer decisive = decisive(p);
        return decisive != null && decisive == i ? Effect.DECISIVE : Effect.SATISFIED;
    }

    /** The requirements from the root to edge {@code last}, each the one that brought its package's version in. */
    private List<Requirement> chain(int last) {
        List<Integer> path = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        Integer at = last;
        while (at != null && seen.add(at)) {
            path.addFirst(at);
            Resolver.Edge e = edges.get(at);
            if (e.from() == null) {
                break;
            }
            if (ResolvedPackage.REVISION.equals(e.fromVersion())) {
                at = edgesOn(e.from()).stream().filter(i -> edges.get(i).from() == null && edges.get(i).dependency().requirement()
                        instanceof br.com.febasi.ingot.version.Requirement.Revision).findFirst().orElse(null);
            } else {
                at = visitedBy.get(e.from() + "@" + e.fromVersion());
            }
        }
        List<Requirement> out = new ArrayList<>();
        for (int i : path) {
            Resolver.Edge e = edges.get(i);
            ResolvedPackage target = resolution.find(e.dependency().path()).orElse(null);
            out.add(requirement(i, target == null ? Effect.SATISFIED : effect(i, target)));
        }
        return out;
    }

    private List<Integer> edgesOn(String path) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < edges.size(); i++) {
            if (edges.get(i).dependency().path().equals(path)) {
                out.add(i);
            }
        }
        return out;
    }

    private Requirement requirement(int i, Effect effect) {
        Resolver.Edge e = edges.get(i);
        GitDependency d = e.dependency();
        String kind = e.dev() ? "dev" : d.kind().label();
        if (e.from() == null) {
            return rootRequirement(d.at(), d.path(), d.requirement().toString(), kind, effect);
        }
        boolean selected = resolution.find(e.from()).map(p -> p.version().equals(e.fromVersion())).orElse(false);
        return new Requirement(By.PACKAGE, e.from(), e.fromVersion(), selected, file(d.at()), line(d.at()), d.path(),
                d.requirement().toString(), kind, effect);
    }

    /** A requirement of the root manifest or, in a workspace, of the member whose file declares it. */
    private Requirement rootRequirement(Position at, String path, String requirement, String kind, Effect effect) {
        Member member = at == null ? null : membersByFile.get(at.source());
        return new Requirement(member == null ? By.ROOT : By.MEMBER, member == null ? null : member.path(), null, true, file(at),
                line(at), path, requirement, kind, effect);
    }

    private String file(Position at) {
        if (at == null) {
            return null;
        }
        try {
            Path p = Path.of(at.source());
            if (p.isAbsolute() && dir != null) {
                Path base = dir.toAbsolutePath().normalize();
                Path file = p.normalize();
                if (file.startsWith(base)) {
                    return base.relativize(file).toString().replace('\\', '/');
                }
            }
        } catch (InvalidPathException e) {
            // A label such as path@commit/ingot.toml is shown as it is.
        }
        return at.source();
    }

    private static int line(Position at) {
        return at == null ? 0 : at.line();
    }

    private boolean memberPath(String path) {
        return members.stream().anyMatch(m -> m.path().equals(path));
    }

    /** What the members' manifests state about another member; those requirements never reach resolution. */
    private List<Requirement> memberRequirements(String path) {
        List<Requirement> out = new ArrayList<>();
        for (Member m : members) {
            for (GitDependency d : m.manifest().gitDependencies()) {
                if (d.path().equals(path)) {
                    out.add(new Requirement(By.MEMBER, m.path(), null, true, file(d.at()), line(d.at()), path,
                            d.requirement().toString(), d.kind().label(), Effect.SATISFIED));
                }
            }
            for (GitDependency d : m.manifest().gitDevDependencies()) {
                if (d.path().equals(path)) {
                    out.add(new Requirement(By.MEMBER, m.path(), null, true, file(d.at()), line(d.at()), path,
                            d.requirement().toString(), "dev", Effect.SATISFIED));
                }
            }
        }
        return out;
    }

    private Why whyMaven(String coordinate) {
        String path = "maven:" + coordinate;
        Optional<String> provider = resolution.providerOf(coordinate);
        if (provider.isPresent()) {
            Why p = why(provider.get());
            return new Why(path, Status.PROVIDED, p.version(), p.commit(), p.decisive(), p.chain(), mavenRequirements(coordinate,
                    Effect.REPLACED), Map.of(), provider.get(), lock);
        }
        List<Requirement> requirements = mavenRequirements(coordinate, Effect.PASSED_THROUGH);
        if (requirements.isEmpty() && processor(coordinate)) {
            return new Why(path, Status.PROCESSOR, null, null, null, List.of(), List.of(), Map.of(), null, lock);
        }
        return new Why(path, requirements.isEmpty() ? Status.ABSENT : Status.MAVEN, null, null, null, List.of(), requirements,
                Map.of(), null, lock);
    }

    private boolean processor(String coordinate) {
        List<Manifest> all = new ArrayList<>();
        all.add(resolution.root());
        members.forEach(m -> all.add(m.manifest()));
        resolution.packages().forEach(p -> all.add(p.manifest()));
        for (Manifest m : all) {
            for (AnnotationProcessor ap : m.build().processors()) {
                if (ap.coordinate().equals(coordinate)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The {@code maven:} requirements on {@code coordinate}: the root's (and members'), then each selected package's. */
    private List<Requirement> mavenRequirements(String coordinate, Effect effect) {
        List<Requirement> out = new ArrayList<>();
        for (Dependency dep : resolution.root().dependencies()) {
            if (dep instanceof MavenDependency m && m.coordinate().equals(coordinate)) {
                out.add(rootRequirement(m.at(), "maven:" + coordinate, m.version(), m.kind().label(), effect));
            }
        }
        for (Dependency dep : resolution.root().devDependencies()) {
            if (dep instanceof MavenDependency m && m.coordinate().equals(coordinate)) {
                out.add(rootRequirement(m.at(), "maven:" + coordinate, m.version(), "dev", effect));
            }
        }
        for (ResolvedPackage p : resolution.packages()) {
            for (MavenDependency m : p.manifest().mavenDependencies()) {
                if (m.coordinate().equals(coordinate)) {
                    out.add(new Requirement(By.PACKAGE, p.path(), p.version(), true, file(m.at()), line(m.at()), "maven:" + coordinate,
                            m.version(), m.kind().label(), effect));
                }
            }
        }
        return out;
    }

    /**
     * Why {@code version} of {@code path} is not selected. {@code tag} says what is known of its
     * tag; the caller reads it from the freshness record, the mirror or (with {@code --refresh})
     * the host, and passes {@code null} for a package outside the build list.
     */
    public WhyNot whyNot(String path, Version version, Tag tag) {
        boolean direct = edgesOn(path).stream().anyMatch(i -> edges.get(i).from() == null) || !memberRequirements(path).isEmpty();
        Optional<ResolvedPackage> found = resolution.find(path);
        if (found.isEmpty()) {
            Reason reason = memberPath(path) ? Reason.MEMBER : Reason.ABSENT;
            return new WhyNot(path, version, null, reason, List.of(), direct, tag, lock);
        }
        ResolvedPackage p = found.get();
        if (pinned.contains(path)) {
            List<Requirement> pins = edgesOn(path).stream().filter(i -> effect(i, p) == Effect.PIN)
                    .map(i -> requirement(i, Effect.PIN)).toList();
            return new WhyNot(path, version, p.version(), Reason.PINNED, pins, direct, tag, lock);
        }
        Version selected = Version.parse(p.version());
        int order = version.compareTo(selected);
        List<Integer> on = edgesOn(path).stream().filter(i -> edges.get(i).dependency().requirement()
                instanceof br.com.febasi.ingot.version.Requirement.Minimum).toList();
        Integer decisive = decisive(p);
        if (order == 0) {
            return new WhyNot(path, version, p.version(), Reason.SELECTED, List.of(requirement(decisive, Effect.DECISIVE)), direct, tag,
                    lock);
        }
        if (order < 0) {
            List<Requirement> above = new ArrayList<>();
            above.add(requirement(decisive, Effect.DECISIVE));
            for (int i : on) {
                if (i != decisive && minimum(i).compareTo(version) > 0) {
                    above.add(requirement(i, Effect.SATISFIED));
                }
            }
            return new WhyNot(path, version, p.version(), Reason.BELOW, above, direct, tag, lock);
        }
        if (version.major() != selected.major()) {
            List<Requirement> all = new ArrayList<>();
            all.add(requirement(decisive, Effect.DECISIVE));
            for (int i : on) {
                if (i != decisive) {
                    all.add(requirement(i, Effect.SATISFIED));
                }
            }
            return new WhyNot(path, version, p.version(), Reason.MAJOR, all, direct, tag, lock);
        }
        if (version.isPreRelease()) {
            return new WhyNot(path, version, p.version(), Reason.PRERELEASE, List.of(), direct, tag, lock);
        }
        if (tag != null && tag.state() == TagState.ABSENT) {
            return new WhyNot(path, version, p.version(), Reason.NO_TAG, List.of(), direct, tag, lock);
        }
        return new WhyNot(path, version, p.version(), Reason.ABOVE, List.of(), direct, tag, lock);
    }

    private Version minimum(int i) {
        return ((br.com.febasi.ingot.version.Requirement.Minimum) edges.get(i).dependency().requirement()).version();
    }
}
