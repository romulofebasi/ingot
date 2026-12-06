package br.com.febasi.ingot.bundle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.GitUrl;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The export policy of a trusted worker (ADR-0034, docs/trusted-export.md#the-export-policy):
 * which repositories {@code ingot fetch --export --policy} may read for a lock it did not write,
 * such as a pull request's. It is decided from the lock alone, before any git process starts.
 *
 * <pre>
 * packages = "base"          # optional: "any" (the default) or "base"
 *
 * [[allow]]
 * host = "github.com"        # exact host, with ":port" when the URL names one
 * prefix = "acme/"           # path prefix, compared on whole segments
 * schemes = ["https", "ssh"] # optional, the default; "git" may be added, never "file"
 * </pre>
 *
 * A repository is allowed when its URL is in a strict canonical form (no percent-encoding, no
 * {@code .} or {@code ..} segment, no empty segment, no query or fragment, ASCII letters, digits
 * and {@code . _ ~ -} only) and one {@code [[allow]]} rule names its host, a prefix of its path
 * and its scheme. A local path or {@code file://} URL is never allowed. With
 * {@code packages = "base"}, every package must also be in the base lock with the same source
 * and subdirectory, at the same commit for the same version or at a higher version, unless the
 * maintainer allows it as new by name.
 */
public final class ExportPolicy {
    /** What a lock may hold besides allowed repositories. */
    public enum Packages {
        /** Any package whose repository is allowed. */
        ANY("any"),
        /** Only packages of the base lock, unchanged or at a higher version, plus packages allowed as new by name. */
        BASE("base");

        private final String label;

        Packages(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * One {@code [[allow]]} rule.
     *
     * @param host the host in lower case, with {@code :port} when the URL must name that port
     * @param prefix the path segments a repository path starts with
     * @param under whether the prefix ends with {@code /}: the repository is below it, never equal to it
     * @param schemes the schemes allowed: {@code https}, {@code ssh} (including {@code user@host:path}), {@code git}
     */
    public record Rule(String host, List<String> prefix, boolean under, Set<String> schemes) {
        public Rule {
            prefix = List.copyOf(prefix);
            schemes = Set.copyOf(schemes);
        }

        boolean covers(List<String> path) {
            if (path.size() < prefix.size() || (under && path.size() == prefix.size())) {
                return false;
            }
            return path.subList(0, prefix.size()).equals(prefix);
        }

        String describe() {
            return host + "/" + String.join("/", prefix) + (under ? "/" : "");
        }
    }

    /**
     * Why a package is refused.
     *
     * @param pkg the package path
     * @param rule {@code url}, {@code local}, {@code host}, {@code prefix}, {@code scheme},
     *     {@code revision}, {@code new-package}, {@code source}, {@code same-version} or
     *     {@code raised-version}; the worker adds {@code tag} after reading the hosts
     */
    public record Violation(String pkg, String rule, String detail) {
        public String message() {
            return pkg + ": rule " + rule + ": " + detail;
        }
    }

    /** A repository URL in canonical form. */
    private record Repository(String scheme, String host, List<String> path) {}

    private static final Set<String> KEYS = Set.of("packages", "allow");
    private static final Set<String> RULE_KEYS = Set.of("host", "prefix", "schemes");
    private static final Set<String> SCHEMES = Set.of("https", "ssh", "git");
    private static final Set<String> DEFAULT_SCHEMES = Set.of("https", "ssh");
    private static final Pattern URL = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*)://([^/]*)(/.*)?$", Pattern.DOTALL);
    private static final Pattern SCP = Pattern.compile("^(?:[^@/:]+@)?([^@/:]+):(.*)$", Pattern.DOTALL);
    private static final Pattern HOST = Pattern.compile("(?:[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?|\\[[0-9a-f:.]+\\])(?::[0-9]{1,5})?");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9._~-]+");

    private final Packages packages;
    private final List<Rule> rules;

    public ExportPolicy(Packages packages, List<Rule> rules) {
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("no rule");
        }
        this.packages = packages;
        this.rules = List.copyOf(rules);
    }

    public Packages packages() {
        return packages;
    }

    public List<Rule> rules() {
        return rules;
    }

    /** Reads a policy file. */
    public static ExportPolicy read(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot read the export policy " + file + ": " + e.getMessage(), e);
        }
        return parse(file.toString(), text);
    }

    public static ExportPolicy parse(String source, String text) {
        TomlTable t = TomlParser.parse(source, text);
        for (String k : t.keys()) {
            if (!KEYS.contains(k)) {
                throw new TomlException(t.entry(k).keyPosition(), "unknown key \"" + k + "\" in the export policy; use packages or [[allow]]");
            }
        }
        Packages packages = Packages.ANY;
        TomlTable.Entry p = t.entry("packages");
        if (p != null) {
            if (!(p.value() instanceof String s) || !(s.equals("any") || s.equals("base"))) {
                throw new TomlException(p.valuePosition(), "packages must be \"any\" or \"base\"");
            }
            packages = s.equals("base") ? Packages.BASE : Packages.ANY;
        }
        Object list = t.get("allow");
        if (!(list instanceof List<?> tables) || tables.isEmpty()) {
            throw new TomlException(t.has("allow") ? t.entry("allow").keyPosition() : t.position(),
                    "the export policy needs at least one [[allow]] table with a host and a prefix");
        }
        List<Rule> rules = new ArrayList<>();
        for (Object o : tables) {
            if (!(o instanceof TomlTable r)) {
                throw new TomlException(t.entry("allow").keyPosition(), "allow must be written as [[allow]] tables");
            }
            rules.add(rule(r));
        }
        return new ExportPolicy(packages, rules);
    }

    private static Rule rule(TomlTable r) {
        for (String k : r.keys()) {
            if (!RULE_KEYS.contains(k)) {
                throw new TomlException(r.entry(k).keyPosition(), "unknown key \"" + k + "\" in [[allow]]; use host, prefix and schemes");
            }
        }
        TomlTable.Entry h = r.entry("host");
        if (h == null || !(h.value() instanceof String host) || !HOST.matcher(host.toLowerCase(Locale.ROOT)).matches()) {
            throw new TomlException(h == null ? r.position() : h.valuePosition(),
                    "[[allow]] needs a host: a host name or bracketed address, with \":port\" if the URLs name one, without a user or a path");
        }
        TomlTable.Entry pe = r.entry("prefix");
        String why = "[[allow]] needs a prefix: one or more path segments such as \"acme/\" (letters, digits, '.', '_', '~' and '-',"
                + " no '.' or '..' segment, no percent-encoding)";
        if (pe == null || !(pe.value() instanceof String prefix)) {
            throw new TomlException(pe == null ? r.position() : pe.valuePosition(), why);
        }
        String trimmed = prefix.startsWith("/") ? prefix.substring(1) : prefix;
        boolean under = trimmed.endsWith("/");
        if (under) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        List<String> segments = segments(trimmed);
        if (segments == null) {
            throw new TomlException(pe.valuePosition(), why);
        }
        Set<String> schemes = DEFAULT_SCHEMES;
        TomlTable.Entry se = r.entry("schemes");
        if (se != null) {
            if (!(se.value() instanceof List<?> values) || values.isEmpty()) {
                throw new TomlException(se.valuePosition(), "schemes must be a non-empty array of \"https\", \"ssh\" or \"git\"");
            }
            Set<String> out = new LinkedHashSet<>();
            for (Object v : values) {
                if (!(v instanceof String s) || !SCHEMES.contains(s)) {
                    throw new TomlException(se.valuePosition(), "schemes must be a non-empty array of \"https\", \"ssh\" or \"git\";"
                            + " local repositories are never allowed");
                }
                out.add(s);
            }
            schemes = out;
        }
        return new Rule(host.toLowerCase(Locale.ROOT), segments, under, schemes);
    }

    /** The segments of a path, or {@code null} when one is empty, {@code .}, {@code ..} or has another character. */
    private static List<String> segments(String path) {
        if (path.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (String s : path.split("/", -1)) {
            if (!SEGMENT.matcher(s).matches() || s.equals(".") || s.equals("..")) {
                return null;
            }
            out.add(s);
        }
        return out;
    }

    /**
     * Every reason this policy refuses {@code lock}, in lock order; empty when it may be exported.
     *
     * @param base the lock of the protected branch, needed with {@code packages = "base"}
     * @param allowNew package paths the maintainer allows as new, with {@code packages = "base"} only
     */
    public List<Violation> check(Lockfile lock, Optional<Lockfile> base, Set<String> allowNew) {
        List<Violation> out = new ArrayList<>();
        for (LockEntry e : lock.entries()) {
            Optional<Violation> v = repository(e);
            if (v.isEmpty()) {
                v = revision(e, packages == Packages.BASE ? base : Optional.empty());
            }
            if (v.isEmpty() && packages == Packages.BASE) {
                v = base.flatMap(b -> against(e, b, allowNew));
            }
            v.ifPresent(out::add);
        }
        return out;
    }

    /**
     * A {@code rev} entry names a commit that no tag vouches for, so a reviewer of the lock diff
     * cannot tell what it is: it passes only unchanged from the base lock.
     */
    private static Optional<Violation> revision(LockEntry e, Optional<Lockfile> base) {
        if (!e.tag().isEmpty()) {
            return Optional.empty();
        }
        boolean unchanged = base.flatMap(b -> b.find(e.path())).filter(b -> b.tag().isEmpty() && b.source().equals(e.source())
                && b.subdir().equals(e.subdir()) && b.commit().equals(e.commit())).isPresent();
        return unchanged ? Optional.empty() : Optional.of(new Violation(e.path(), "revision", "it pins commit " + e.commit()
                + " without a tag; an export policy exports tagged versions, and a revision only unchanged from the base lock"));
    }

    /**
     * Fails with every violation, naming each package and rule, unless {@code lock} may be
     * exported. It reads nothing but its arguments, so it runs before any git process.
     */
    public void enforce(Lockfile lock, Optional<Lockfile> base, Set<String> allowNew) {
        if (packages == Packages.BASE && base.isEmpty()) {
            throw new IngotException("the export policy says packages = \"base\", so the export needs the base lock"
                    + " (--base-lock <file>, the ingot.lock of the protected branch)");
        }
        if (packages == Packages.ANY && (base.isPresent() || !allowNew.isEmpty())) {
            throw new IngotException("--base-lock and --allow-new need packages = \"base\" in the export policy");
        }
        for (String path : new TreeSet<>(allowNew)) {
            if (lock.find(path).isEmpty()) {
                throw new IngotException("--allow-new names " + path + ", which " + Lockfile.FILE_NAME + " does not have");
            }
        }
        List<Violation> violations = check(lock, base, allowNew);
        if (!violations.isEmpty()) {
            StringBuilder sb = new StringBuilder("the export policy refuses " + violations.size()
                    + (violations.size() == 1 ? " package" : " packages") + " of " + Lockfile.FILE_NAME
                    + "; no repository was read (docs/trusted-export.md#the-export-policy):");
            for (Violation v : violations) {
                sb.append("\n  ").append(v.message());
            }
            throw new IngotException(sb.toString());
        }
    }

    private Optional<Violation> repository(LockEntry e) {
        String url = e.source();
        String shown = GitUrl.redact(url);
        String problem = GitUrl.problem(url);
        if (problem != null) {
            return Optional.of(new Violation(e.path(), "url", "the source is refused: " + problem));
        }
        Repository r = canonical(url);
        if (r == null) {
            return Optional.of(new Violation(e.path(), "url", shown + " is not in canonical form: path segments of letters, digits,"
                    + " '.', '_', '~' and '-', no '.' or '..' segment, no empty segment, no percent-encoding, query or fragment"));
        }
        if (r.scheme().equals("file")) {
            return Optional.of(new Violation(e.path(), "local", shown + " is a local repository, which an export policy never allows"));
        }
        List<Rule> host = rules.stream().filter(rule -> rule.host().equals(r.host())).toList();
        if (host.isEmpty()) {
            return Optional.of(new Violation(e.path(), "host", shown + ": the host " + r.host() + " is not allowed (allowed: "
                    + String.join(", ", rules.stream().map(Rule::host).distinct().toList()) + ")"));
        }
        List<Rule> prefix = host.stream().filter(rule -> rule.covers(r.path())).toList();
        if (prefix.isEmpty()) {
            return Optional.of(new Violation(e.path(), "prefix", shown + ": the path " + String.join("/", r.path())
                    + " is under no allowed prefix (allowed: " + String.join(", ", host.stream().map(Rule::describe).toList()) + ")"));
        }
        if (prefix.stream().noneMatch(rule -> rule.schemes().contains(r.scheme()))) {
            return Optional.of(new Violation(e.path(), "scheme", shown + ": the scheme " + r.scheme() + " is not allowed for "
                    + String.join(", ", prefix.stream().map(Rule::describe).toList())));
        }
        return Optional.empty();
    }

    /** The canonical form of a URL that {@link GitUrl#problem} accepts, or {@code null} when it is not strict enough. */
    private static Repository canonical(String url) {
        Matcher m = URL.matcher(url);
        String scheme;
        String host;
        String path;
        if (m.matches()) {
            scheme = m.group(1).toLowerCase(Locale.ROOT);
            if (scheme.equals("file")) {
                return new Repository("file", "", List.of());
            }
            String authority = m.group(2);
            host = authority.substring(authority.lastIndexOf('@') + 1);
            path = m.group(3) == null ? "" : m.group(3).substring(1);
        } else if (url.startsWith("/") || url.matches("^[A-Za-z]:[\\\\/].*")) {
            return new Repository("file", "", List.of());
        } else {
            Matcher scp = SCP.matcher(url);
            if (!scp.matches()) {
                return null;
            }
            scheme = "ssh";
            host = scp.group(1);
            path = scp.group(2).startsWith("/") ? scp.group(2).substring(1) : scp.group(2);
        }
        host = host.toLowerCase(Locale.ROOT);
        if (!HOST.matcher(host).matches()) {
            return null;
        }
        List<String> segments = segments(path);
        return segments == null ? null : new Repository(scheme, host, segments);
    }

    /** Why {@code e} is not a package of {@code base} at the same or a higher version, if it is not. */
    private static Optional<Violation> against(LockEntry e, Lockfile base, Set<String> allowNew) {
        if (allowNew.contains(e.path())) {
            return Optional.empty();
        }
        Optional<LockEntry> found = base.find(e.path());
        if (found.isEmpty()) {
            return Optional.of(new Violation(e.path(), "new-package", "the base lock does not have it; a maintainer allows a new"
                    + " package by name with --allow-new " + e.path()));
        }
        LockEntry b = found.get();
        if (!b.source().equals(e.source()) || !b.subdir().equals(e.subdir())) {
            return Optional.of(new Violation(e.path(), "source", "its source or subdirectory differs from the base lock ("
                    + GitUrl.redact(b.source()) + (b.subdir().isEmpty() ? "" : " " + b.subdir()) + "); a maintainer allows it"
                    + " with --allow-new " + e.path()));
        }
        if (b.version().equals(e.version())) {
            return b.commit().equals(e.commit()) ? Optional.empty()
                    : Optional.of(new Violation(e.path(), "same-version", "version " + e.version() + " names commit " + e.commit()
                            + ", the base lock " + b.commit()));
        }
        Optional<Version> now = Version.tryParse(e.version());
        Optional<Version> before = Version.tryParse(b.version());
        if (now.isEmpty() || before.isEmpty() || now.get().compareTo(before.get()) <= 0) {
            return Optional.of(new Violation(e.path(), "raised-version", "version " + e.version() + " is not higher than "
                    + b.version() + " in the base lock"));
        }
        return Optional.empty();
    }
}
