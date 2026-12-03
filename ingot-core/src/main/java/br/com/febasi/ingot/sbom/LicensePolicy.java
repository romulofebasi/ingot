package br.com.febasi.ingot.sbom;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A license policy (docs/sbom.md#license-policy): licenses to allow and to deny, whether a
 * component without a known license passes, and exceptions per package with a reason.
 *
 * <pre>
 * allow = ["Apache-2.0", "MIT", "BSD-3-Clause"]
 * deny = ["GPL-3.0-only", "AGPL-3.0-only"]
 * unknown = "deny"
 *
 * [[exception]]
 * package = "maven:com.example:legacy"
 * version = "1.2.0"
 * reason = "Approved by legal in LEGAL-42"
 * </pre>
 *
 * @param allow identifiers that may be used; empty means every identifier that is not denied
 * @param deny identifiers that are never used
 * @param allowUnknown whether a component whose license is unknown or missing passes
 * @param skipScopes scopes whose components the policy does not check ({@code skip-scopes}), such
 *     as {@code excluded} for tests, compile-only artifacts and build tools; empty by default
 */
public record LicensePolicy(Set<String> allow, Set<String> deny, boolean allowUnknown, List<Waiver> exceptions,
        Set<Inventory.Scope> skipScopes) {
    private static final Set<String> KEYS = Set.of("allow", "deny", "unknown", "skip-scopes", "exception");
    private static final Set<String> EXCEPTION_KEYS = Set.of("package", "version", "reason");

    /**
     * One exception: the package passes whatever its license.
     *
     * @param pkg a package path, or {@code maven:group:artifact[:extension[:classifier]]}
     * @param version the version it applies to, or empty for every version
     */
    public record Waiver(String pkg, String version, String reason) {
        boolean matches(Inventory.Component c) {
            return c.label().equals(pkg) && (version.isEmpty() || version.equals(c.version()));
        }
    }

    /** The outcome for one component. */
    public enum Outcome {
        ALLOWED("allowed"),
        /** Its scope is in {@code skip-scopes}: not checked. */
        SKIPPED("skipped"),
        EXCEPTED("excepted"),
        DENIED("denied"),
        NOT_ALLOWED("not-allowed"),
        UNKNOWN("unknown");

        private final String label;

        Outcome(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        /** Whether the outcome fails the policy. */
        public boolean violation() {
            return this == DENIED || this == NOT_ALLOWED || this == UNKNOWN;
        }
    }

    /** The outcome and, for a violation or an exception, why. */
    public record Verdict(Outcome outcome, String reason) {}

    /** A policy that checks every scope. */
    public LicensePolicy(Set<String> allow, Set<String> deny, boolean allowUnknown, List<Waiver> exceptions) {
        this(allow, deny, allowUnknown, exceptions, Set.of());
    }

    public LicensePolicy {
        skipScopes = Set.copyOf(skipScopes);
        allow = Set.copyOf(allow);
        deny = Set.copyOf(deny);
        exceptions = List.copyOf(exceptions);
    }

    /** Reads a policy file. */
    public static LicensePolicy read(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot read the license policy " + file + ": " + e.getMessage(), e);
        }
        return parse(file.toString(), text);
    }

    public static LicensePolicy parse(String source, String text) {
        TomlTable t = TomlParser.parse(source, text);
        for (String k : t.keys()) {
            if (!KEYS.contains(k)) {
                throw new TomlException(t.entry(k).keyPosition(), "unknown key \"" + k + "\" in the license policy; use allow, deny,"
                        + " unknown, skip-scopes or [[exception]]");
            }
        }
        Set<String> allow = identifiers(t, "allow");
        Set<String> deny = identifiers(t, "deny");
        for (String id : allow) {
            if (deny.contains(id)) {
                throw new TomlException(t.entry("deny").valuePosition(), id + " is both allowed and denied");
            }
        }
        boolean allowUnknown = false;
        TomlTable.Entry unknown = t.entry("unknown");
        if (unknown != null) {
            if (!(unknown.value() instanceof String s) || !(s.equals("deny") || s.equals("allow"))) {
                throw new TomlException(unknown.valuePosition(), "unknown must be \"deny\" or \"allow\"");
            }
            allowUnknown = s.equals("allow");
        }
        List<Waiver> exceptions = new ArrayList<>();
        Object list = t.get("exception");
        if (list != null && !(list instanceof List<?>)) {
            throw new TomlException(t.entry("exception").keyPosition(), "exception must be written as [[exception]] tables");
        }
        if (list instanceof List<?> tables) {
            for (Object o : tables) {
                if (!(o instanceof TomlTable e)) {
                    throw new TomlException(t.entry("exception").keyPosition(), "exception must be written as [[exception]] tables");
                }
                for (String k : e.keys()) {
                    if (!EXCEPTION_KEYS.contains(k)) {
                        throw new TomlException(e.entry(k).keyPosition(), "unknown key \"" + k + "\" in [[exception]]; use package,"
                                + " version and reason");
                    }
                }
                String pkg = string(e, "package");
                String reason = string(e, "reason");
                if (pkg.isBlank()) {
                    throw new TomlException(e.position(), "[[exception]] needs a package");
                }
                if (reason.isBlank()) {
                    throw new TomlException(e.position(), "[[exception]] for " + pkg + " needs a reason");
                }
                exceptions.add(new Waiver(pkg, string(e, "version"), reason));
            }
        }
        Set<Inventory.Scope> skip = new java.util.HashSet<>();
        TomlTable.Entry scopes = t.entry("skip-scopes");
        if (scopes != null) {
            if (!(scopes.value() instanceof List<?> values)) {
                throw new TomlException(scopes.valuePosition(), "skip-scopes must be an array of required, optional or excluded");
            }
            for (Object o : values) {
                Inventory.Scope scope = null;
                for (Inventory.Scope candidate : Inventory.Scope.values()) {
                    if (candidate.label().equals(o)) {
                        scope = candidate;
                    }
                }
                if (scope == null) {
                    throw new TomlException(scopes.valuePosition(), "skip-scopes must be an array of required, optional or excluded");
                }
                skip.add(scope);
            }
        }
        return new LicensePolicy(allow, deny, allowUnknown, exceptions, skip);
    }

    private static String string(TomlTable t, String key) {
        TomlTable.Entry e = t.entry(key);
        if (e == null) {
            return "";
        }
        if (!(e.value() instanceof String s)) {
            throw new TomlException(e.valuePosition(), key + " must be a string");
        }
        return s.strip();
    }

    /** The entries of {@code key}, each one license identifier (with {@code WITH} and an exception, or {@code +}), in canonical spelling. */
    private static Set<String> identifiers(TomlTable t, String key) {
        Set<String> out = new LinkedHashSet<>();
        TomlTable.Entry e = t.entry(key);
        if (e == null) {
            return out;
        }
        if (!(e.value() instanceof List<?> values)) {
            throw new TomlException(e.valuePosition(), key + " must be an array of SPDX license identifiers");
        }
        for (Object o : values) {
            if (!(o instanceof String s)) {
                throw new TomlException(e.valuePosition(), key + " must be an array of SPDX license identifiers");
            }
            Optional<LicenseExpression> id = LicenseExpression.parse(s);
            if (id.isEmpty() || !(id.get() instanceof LicenseExpression.Id) || !id.get().known()) {
                throw new TomlException(e.valuePosition(), "\"" + s + "\" in " + key + " is not an SPDX license identifier of the"
                        + " SPDX License List " + SpdxLicenseList.get().version() + " or a LicenseRef-");
            }
            out.add(id.get().render());
        }
        return out;
    }

    /** The verdict for one component. */
    public Verdict evaluate(Inventory.Component c) {
        if (skipScopes.contains(c.scope())) {
            return new Verdict(Outcome.SKIPPED, "scope " + c.scope().label() + " is in skip-scopes");
        }
        for (Waiver e : exceptions) {
            if (e.matches(c)) {
                return new Verdict(Outcome.EXCEPTED, e.reason());
            }
        }
        License l = c.license();
        if (l.status() != License.Status.SPDX) {
            if (allowUnknown) {
                return new Verdict(Outcome.ALLOWED, "");
            }
            String why = l.status() == License.Status.NONE ? "no license found: " + l.note() : "license not recognized: " + l.describe();
            return new Verdict(Outcome.UNKNOWN, why);
        }
        Optional<Verdict> problem = check(l.expression().orElseThrow());
        return problem.orElse(new Verdict(Outcome.ALLOWED, ""));
    }

    /** Empty when the expression can be complied with under this policy, otherwise the first reason it cannot. */
    private Optional<Verdict> check(LicenseExpression e) {
        return switch (e) {
            case LicenseExpression.Id id -> check(id);
            case LicenseExpression.And and -> {
                for (LicenseExpression p : and.parts()) {
                    Optional<Verdict> v = check(p);
                    if (v.isPresent()) {
                        yield v;
                    }
                }
                yield Optional.empty();
            }
            case LicenseExpression.Or or -> {
                List<Verdict> problems = new ArrayList<>();
                for (LicenseExpression p : or.parts()) {
                    Optional<Verdict> v = check(p);
                    if (v.isEmpty()) {
                        yield Optional.empty();
                    }
                    problems.add(v.get());
                }
                // No choice is acceptable: a denied one is the stronger reason.
                Outcome outcome = problems.stream().anyMatch(v -> v.outcome() == Outcome.DENIED) ? Outcome.DENIED : Outcome.NOT_ALLOWED;
                yield Optional.of(new Verdict(outcome, "no choice of " + or.render() + " is acceptable: "
                        + String.join("; ", problems.stream().map(Verdict::reason).toList())));
            }
        };
    }

    private Optional<Verdict> check(LicenseExpression.Id id) {
        String full = id.render();
        String base = id.license();
        if (deny.contains(full) || deny.contains(base)) {
            return Optional.of(new Verdict(Outcome.DENIED, (deny.contains(full) ? full : base) + " is denied"));
        }
        if (allow.isEmpty() || allow.contains(full) || allow.contains(base)) {
            return Optional.empty();
        }
        return Optional.of(new Verdict(Outcome.NOT_ALLOWED, full + " is not in allow"));
    }

    /** Exceptions that match no component: probably stale, reported as warnings. */
    public List<Waiver> unused(List<Inventory.Component> components) {
        return exceptions.stream().filter(e -> components.stream().noneMatch(e::matches)).toList();
    }
}
