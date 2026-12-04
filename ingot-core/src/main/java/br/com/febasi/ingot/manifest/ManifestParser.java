package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.source.GitUrl;
import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.trust.TrustParser;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads {@code ingot.toml} into a {@link Manifest}, rejecting unknown keys (docs/manifest.md). */
public final class ManifestParser {
    public static final String FILE_NAME = "ingot.toml";

    private static final Set<String> TOP_LEVEL = Set.of("package", "dependencies", "dev-dependencies", "workspace", "maven-repositories",
            "build", "allow-processors", TrustParser.TRUST, TrustParser.SIGNERS, TrustParser.PACKAGES, "prebuilt");
    private static final Set<String> BUILD_KEYS = Set.of("annotation-processors", "processor-options");
    /** A {@code javac -A} key: Java identifiers separated by dots. */
    private static final Pattern OPTION_KEY = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Set<String> WORKSPACE_KEYS = Set.of("repository", "members");
    private static final Set<String> PACKAGE_KEYS = Set.of("name", "module", "java", "description", "license", "provides", "transport", "main");
    private static final Set<String> TRANSPORTS = Set.of(PackageInfo.GIT, PackageInfo.VENDOR, PackageInfo.IMPORT);
    private static final Set<String> GIT_KEYS = Set.of("version", "tag", "rev", "git", "path", "kind", "optional");
    private static final Set<String> MAVEN_KEYS = Set.of("version", "kind", "optional");
    private static final Set<String> REPOSITORY_KEYS = Set.of("url", "allow-http", "groups");
    private static final Pattern GROUP = Pattern.compile("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*");
    private static final Pattern REPOSITORY_ID = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]*");
    private static final Pattern MODULE = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Pattern JAVA = Pattern.compile("[1-9][0-9]*");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern MAVEN_PART = Pattern.compile("[A-Za-z0-9._-]+");

    private ManifestParser() {}

    /** Reads {@code dir/ingot.toml}. */
    public static Manifest read(Path dir) {
        Path file = dir.resolve(FILE_NAME);
        try {
            return parse(file.toString(), Files.readString(file, StandardCharsets.UTF_8));
        } catch (NoSuchFileException e) {
            throw new br.com.febasi.ingot.IngotException("no " + FILE_NAME + " in " + dir + " (run `ingot init` to create one)");
        } catch (IOException e) {
            throw new br.com.febasi.ingot.IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    public static Manifest parse(String source, String text) {
        TomlTable root = TomlParser.parse(source, text);
        for (String key : root.keys()) {
            if (!TOP_LEVEL.contains(key)) {
                throw new TomlException(root.entry(key).keyPosition(),
                        "unknown key \"" + key + "\" (expected [package], [dependencies], [dev-dependencies], [workspace]"
                        + ", [maven-repositories], [build], [allow-processors], [trust], [trust-signers], [trust-packages] or [prebuilt])");
            }
        }
        TomlTable pkg = table(root, "package");
        if (pkg == null) {
            throw new TomlException(new Position(source, 1, 1), "missing [package] table");
        }
        PackageInfo info = packageInfo(pkg);
        List<Dependency> deps = dependencies(table(root, "dependencies"), false);
        List<Dependency> dev = dependencies(table(root, "dev-dependencies"), true);
        return new Manifest(source, info, deps, dev, workspace(table(root, "workspace")),
                repositories(table(root, "maven-repositories")), build(table(root, "build")),
                allowedProcessors(table(root, "allow-processors")), TrustParser.manifest(table(root, TrustParser.TRUST),
                        table(root, TrustParser.SIGNERS), table(root, TrustParser.PACKAGES)), prebuilt(table(root, "prebuilt")));
    }

    /**
     * {@code [prebuilt]} (ADR-0027): {@code use = "off"} (the default) or {@code "signed"}. Any
     * other key or value fails, so a typo never leaves prebuilt binaries on or off unnoticed.
     */
    private static String prebuilt(TomlTable t) {
        if (t == null) {
            return Manifest.PREBUILT_OFF;
        }
        for (String key : t.keys()) {
            if (!key.equals("use")) {
                throw new TomlException(t.entry(key).keyPosition(), "unknown key \"" + key + "\" in [prebuilt] (expected use)");
            }
        }
        String use = string(t, "use");
        if (use == null) {
            throw new TomlException(t.position(), "[prebuilt] needs use = \"signed\" or \"off\"");
        }
        if (!use.equals(Manifest.PREBUILT_OFF) && !use.equals(Manifest.PREBUILT_SIGNED)) {
            throw new TomlException(t.entry("use").valuePosition(), "[prebuilt] use must be \"signed\" or \"off\", not \"" + use + "\"");
        }
        return use;
    }

    /**
     * {@code [build]} (ADR-0020): {@code annotation-processors}, each {@code maven:group:artifact:version}
     * at an exact version and listed once, and {@code processor-options}, an inline table of
     * strings whose keys are {@code javac -A} keys.
     */
    private static BuildInfo build(TomlTable t) {
        if (t == null) {
            return BuildInfo.EMPTY;
        }
        for (String key : t.keys()) {
            if (!BUILD_KEYS.contains(key)) {
                throw new TomlException(t.entry(key).keyPosition(), "unknown key \"" + key + "\" in [build] (expected one of "
                        + String.join(", ", BUILD_KEYS.stream().sorted().toList()) + ")");
            }
        }
        List<AnnotationProcessor> processors = new ArrayList<>();
        TomlTable.Entry p = t.entry("annotation-processors");
        if (p != null) {
            if (!(p.value() instanceof List<?> list)) {
                throw new TomlException(p.valuePosition(),
                        "annotation-processors must be an array of \"maven:group:artifact:version\" strings");
            }
            for (Object o : list) {
                if (!(o instanceof String s)) {
                    throw new TomlException(p.valuePosition(),
                            "annotation-processors must be an array of \"maven:group:artifact:version\" strings");
                }
                AnnotationProcessor ap = processor(s, p.valuePosition());
                for (AnnotationProcessor other : processors) {
                    if (other.coordinate().equals(ap.coordinate())) {
                        throw new TomlException(p.valuePosition(), "annotation processor \"maven:" + ap.coordinate()
                                + "\" is listed twice");
                    }
                }
                processors.add(ap);
            }
        }
        Map<String, String> options = new TreeMap<>();
        TomlTable.Entry o = t.entry("processor-options");
        if (o != null) {
            if (!(o.value() instanceof TomlTable table)) {
                throw new TomlException(o.valuePosition(), "processor-options must be an inline table of strings,"
                        + " for example { \"mapstruct.defaultComponentModel\" = \"spring\" }");
            }
            for (String key : table.keys()) {
                TomlTable.Entry e = table.entry(key);
                if (!OPTION_KEY.matcher(key).matches()) {
                    throw new TomlException(e.keyPosition(), "processor option \"" + key
                            + "\" must be Java identifiers separated by dots, as javac -A requires");
                }
                if (!(e.value() instanceof String value)) {
                    throw new TomlException(e.valuePosition(), "processor option \"" + key + "\" must be a string");
                }
                if (value.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                    throw new TomlException(e.valuePosition(), "processor option \"" + key
                            + "\" must not contain line breaks or control characters");
                }
                options.put(key, value);
            }
        }
        return new BuildInfo(processors, options);
    }

    private static AnnotationProcessor processor(String s, Position at) {
        if (!s.startsWith("maven:")) {
            throw new TomlException(at, "annotation-processors entries must look like \"maven:group:artifact:version\";"
                    + " git packages as processors are not supported (ADR-0020), found " + s);
        }
        String[] parts = s.substring("maven:".length()).split(":", -1);
        if (parts.length != 3 || !MAVEN_PART.matcher(parts[0]).matches() || !MAVEN_PART.matcher(parts[1]).matches()
                || parts[2].isBlank()) {
            throw new TomlException(at, "annotation-processors entries must look like \"maven:group:artifact:version\", found " + s);
        }
        String version = parts[2];
        String upper = version.toUpperCase(Locale.ROOT);
        if (!MAVEN_PART.matcher(version).matches() || upper.endsWith("-SNAPSHOT") || upper.equals("LATEST")
                || upper.equals("RELEASE")) {
            throw new TomlException(at, "annotation processor \"" + s + "\" needs an exact version: ingot.lock pins its bytes"
                    + " (no range, snapshot, LATEST or RELEASE)");
        }
        return new AnnotationProcessor(parts[0], parts[1], version);
    }

    /**
     * {@code [allow-processors]} (ADR-0020): package path to the {@code maven:group:artifact} of
     * each processor it may run, without a version and without wildcards. Kept in declaration
     * order; the values lose their {@code maven:} prefix.
     */
    private static Map<String, List<String>> allowedProcessors(TomlTable t) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (t == null) {
            return out;
        }
        for (String path : t.keys()) {
            TomlTable.Entry e = t.entry(path);
            String problem = PackagePath.problem(path);
            if (problem != null) {
                throw new TomlException(e.keyPosition(), "[allow-processors] \"" + path + "\": " + problem);
            }
            if (!(e.value() instanceof List<?> list)) {
                throw new TomlException(e.valuePosition(), "[allow-processors] \"" + path
                        + "\" must be an array of \"maven:group:artifact\" strings");
            }
            List<String> allowed = new ArrayList<>();
            for (Object o : list) {
                String[] ga = o instanceof String s ? mavenCoordinate(s) : null;
                if (ga == null) {
                    throw new TomlException(e.valuePosition(), "[allow-processors] entries name a processor without a version,"
                            + " such as \"maven:org.projectlombok:lombok\", found " + o + "; there is no wildcard");
                }
                allowed.add(ga[0] + ":" + ga[1]);
            }
            out.put(path, allowed);
        }
        return out;
    }

    /**
     * {@code [workspace]} (ADR-0016): the repository path the members are published from and
     * the member subdirectories, each a safe relative path, distinct and not inside another.
     */
    private static WorkspaceInfo workspace(TomlTable t) {
        if (t == null) {
            return null;
        }
        unknownKeys(t, WORKSPACE_KEYS, "[workspace]");
        String repository = string(t, "repository");
        if (repository == null) {
            throw new TomlException(t.position(), "[workspace] needs the repository its members are published from,"
                    + " for example repository = \"github.com/acme/mono\"");
        }
        String problem = PackagePath.problem(repository);
        if (problem != null) {
            throw new TomlException(t.entry("repository").valuePosition(), "repository \"" + repository + "\": " + problem);
        }
        TomlTable.Entry m = t.entry("members");
        if (m == null || !(m.value() instanceof List<?> list) || list.isEmpty()) {
            throw new TomlException(m == null ? t.position() : m.valuePosition(),
                    "[workspace] needs members, an array of subdirectories such as members = [\"lib\", \"app\"]");
        }
        List<String> members = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof String s)) {
                throw new TomlException(m.valuePosition(), "members must be an array of subdirectory strings");
            }
            String bad = PackagePath.subdirectoryProblem(s);
            if (bad != null) {
                throw new TomlException(m.valuePosition(), "member \"" + s + "\": " + bad);
            }
            for (String other : members) {
                if (other.equals(s)) {
                    throw new TomlException(m.valuePosition(), "member \"" + s + "\" is listed twice");
                }
                if (s.startsWith(other + "/") || other.startsWith(s + "/")) {
                    throw new TomlException(m.valuePosition(), "member \"" + s + "\" and member \"" + other
                            + "\" are nested; a member cannot contain another");
                }
            }
            members.add(s);
        }
        return new WorkspaceInfo(repository, members);
    }

    /**
     * {@code [maven-repositories]}: {@code id = "url"} or {@code id = { url = "...", allow-http = true }}.
     * Only {@code https} is accepted unless {@code allow-http} is set, and a URL never carries
     * credentials, a query or a fragment (docs/maven-artifacts.md).
     */
    private static List<MavenRepository> repositories(TomlTable table) {
        List<MavenRepository> out = new ArrayList<>();
        if (table == null) {
            return out;
        }
        for (String id : table.keys()) {
            TomlTable.Entry e = table.entry(id);
            if (!REPOSITORY_ID.matcher(id).matches()) {
                throw new TomlException(e.keyPosition(), "maven repository id \"" + id + "\" must be letters, digits, '.', '_' and '-'");
            }
            String url;
            boolean allowHttp = false;
            List<String> groups = new ArrayList<>();
            if (e.value() instanceof String s) {
                url = s;
            } else if (e.value() instanceof TomlTable t) {
                for (String k : t.keys()) {
                    if (!REPOSITORY_KEYS.contains(k)) {
                        throw new TomlException(t.entry(k).keyPosition(), "unknown key \"" + k + "\" for maven repository \"" + id
                                + "\" (expected one of " + String.join(", ", REPOSITORY_KEYS.stream().sorted().toList()) + ")");
                    }
                }
                url = string(t, "url");
                if (url == null) {
                    throw new TomlException(e.valuePosition(), "maven repository \"" + id + "\" needs a url");
                }
                TomlTable.Entry allow = t.entry("allow-http");
                if (allow != null) {
                    if (!(allow.value() instanceof Boolean b)) {
                        throw new TomlException(allow.valuePosition(), "allow-http must be true or false");
                    }
                    allowHttp = b;
                }
                TomlTable.Entry g = t.entry("groups");
                if (g != null) {
                    if (!(g.value() instanceof List<?> list)) {
                        throw new TomlException(g.valuePosition(), "groups must be an array of group ids such as [\"com.acme\"]");
                    }
                    for (Object o : list) {
                        if (!(o instanceof String s) || !GROUP.matcher(s).matches()) {
                            throw new TomlException(g.valuePosition(), "groups entries must be group ids such as \"com.acme\", found " + o);
                        }
                        for (MavenRepository other : out) {
                            if (other.pins(s) || other.groups().stream().anyMatch(p -> p.startsWith(s + "."))) {
                                throw new TomlException(g.valuePosition(), "group \"" + s + "\" is also pinned to maven repository \""
                                        + other.id() + "\"; a group can be pinned to one repository only");
                            }
                        }
                        groups.add(s);
                    }
                }
            } else {
                throw new TomlException(e.valuePosition(), "maven repository \"" + id + "\" must be a URL string or an inline table with url");
            }
            String problem = repositoryProblem(id, url, allowHttp);
            if (problem != null) {
                throw new TomlException(e.valuePosition(), problem);
            }
            out.add(new MavenRepository(id, url, allowHttp, groups));
        }
        return out;
    }

    private static String repositoryProblem(String id, String url, boolean allowHttp) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException ex) {
            return "maven repository \"" + id + "\" is not a URL: " + ex.getMessage();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(scheme.equals("http") && allowHttp)) {
            return "maven repository \"" + id + "\" must use https; plain http needs { url = \"http://...\", allow-http = true }";
        }
        if (uri.getRawUserInfo() != null) {
            return "maven repository \"" + id + "\" has credentials in its URL; credentials never go in ingot.toml"
                    + " (docs/maven-artifacts.md#credentials)";
        }
        if (uri.getHost() == null || uri.getHost().isEmpty()) {
            return "maven repository \"" + id + "\" needs a host";
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return "maven repository \"" + id + "\" must be a plain URL without query or fragment";
        }
        return null;
    }

    private static TomlTable table(TomlTable root, String key) {
        TomlTable.Entry e = root.entry(key);
        if (e == null) {
            return null;
        }
        if (e.value() instanceof TomlTable t) {
            return t;
        }
        throw new TomlException(e.keyPosition(), "\"" + key + "\" must be a table, written [" + key + "]");
    }

    private static PackageInfo packageInfo(TomlTable pkg) {
        for (String key : pkg.keys()) {
            if (!PACKAGE_KEYS.contains(key)) {
                throw new TomlException(pkg.entry(key).keyPosition(), "unknown key \"" + key + "\" in [package] (expected one of "
                        + String.join(", ", PACKAGE_KEYS.stream().sorted().toList()) + ")");
            }
        }
        String name = string(pkg, "name");
        if (name == null) {
            throw new TomlException(pkg.position(), "[package] needs a name, for example name = \"money-java\"");
        }
        check(pkg, "name", NAME.matcher(name).matches(), "name must be lowercase letters, digits and '-', starting with a letter");
        String module = string(pkg, "module");
        if (module != null) {
            check(pkg, "module", MODULE.matcher(module).matches() && moduleName(module),
                    "module must be a Java module name such as com.acme.money");
        }
        String java = string(pkg, "java");
        if (java != null) {
            check(pkg, "java", JAVA.matcher(java).matches(), "java must be a release number such as \"25\"");
        }
        List<String> provides = new ArrayList<>();
        TomlTable.Entry p = pkg.entry("provides");
        if (p != null) {
            if (!(p.value() instanceof List<?> list)) {
                throw new TomlException(p.valuePosition(), "provides must be an array of \"maven:group:artifact\" strings");
            }
            for (Object o : list) {
                if (!(o instanceof String s) || mavenCoordinate(s) == null) {
                    throw new TomlException(p.valuePosition(), "provides entries must look like \"maven:group:artifact\", found " + o);
                }
                String[] ga = mavenCoordinate(s);
                provides.add(ga[0] + ":" + ga[1]);
            }
        }
        String transport = string(pkg, "transport");
        if (transport != null) {
            check(pkg, "transport", TRANSPORTS.contains(transport), "transport must be \"git\", \"vendor\" or \"import\" (docs/manifest.md)");
        }
        String main = string(pkg, "main");
        if (main != null) {
            check(pkg, "main", MODULE.matcher(main).matches() && main.indexOf('.') > 0,
                    "main must be a fully qualified class name such as com.acme.Main");
        }
        return new PackageInfo(name, module, java == null ? PackageInfo.DEFAULT_JAVA : java,
                string(pkg, "description"), string(pkg, "license"), provides, transport, main);
    }

    /**
     * Whether the JDK accepts {@code name} as a module name: no segment is a reserved word such
     * as {@code class} or {@code _}. A jar whose {@code Automatic-Module-Name} it refuses cannot be
     * on a module path at all (ING-75).
     */
    private static boolean moduleName(String name) {
        try {
            java.lang.module.ModuleDescriptor.newAutomaticModule(name);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void check(TomlTable t, String key, boolean ok, String message) {
        if (!ok) {
            throw new TomlException(t.entry(key).valuePosition(), message);
        }
    }

    private static String string(TomlTable t, String key) {
        TomlTable.Entry e = t.entry(key);
        if (e == null) {
            return null;
        }
        if (e.value() instanceof String s) {
            return s;
        }
        throw new TomlException(e.valuePosition(), key + " must be a string");
    }

    private static List<Dependency> dependencies(TomlTable table, boolean dev) {
        List<Dependency> out = new ArrayList<>();
        if (table == null) {
            return out;
        }
        for (String key : table.keys()) {
            TomlTable.Entry e = table.entry(key);
            out.add(key.startsWith("maven:") ? maven(key, e, dev) : git(key, e, dev));
        }
        return out;
    }

    /**
     * {@code kind} and {@code optional} of an inline table (ADR-0017): {@code compile} unless
     * written. {@code optional = true} applies to {@code compile} only, and neither key is
     * accepted in {@code [dev-dependencies]}, which consumers never inherit.
     */
    private static DependencyKind kind(TomlTable t, boolean dev) {
        if (dev) {
            for (String k : List.of("kind", "optional")) {
                if (t.has(k)) {
                    throw new TomlException(t.entry(k).valuePosition(), "kind and optional are not accepted in [dev-dependencies]:"
                            + " they are never inherited, and they are on the test compile and test runtime class paths");
                }
            }
            return DependencyKind.COMPILE;
        }
        String kind = string(t, "kind");
        if (kind != null && DependencyKind.of(kind, false).isEmpty()) {
            throw new TomlException(t.entry("kind").valuePosition(), "kind must be \"compile\", \"compile-only\" or \"runtime-only\""
                    + (kind.equals("provided") ? " (for Maven's provided scope write \"compile-only\")"
                    : kind.equals("runtime") ? " (for Maven's runtime scope write \"runtime-only\")" : ""));
        }
        boolean optional = false;
        TomlTable.Entry o = t.entry("optional");
        if (o != null) {
            if (!(o.value() instanceof Boolean b)) {
                throw new TomlException(o.valuePosition(), "optional must be true or false");
            }
            optional = b;
        }
        DependencyKind base = DependencyKind.of(kind == null ? DependencyKind.COMPILE.key() : kind, false).orElseThrow();
        if (optional && base != DependencyKind.COMPILE) {
            throw new TomlException(o.valuePosition(), "optional = true applies to compile dependencies; " + (base == DependencyKind.COMPILE_ONLY
                    ? "a compile-only dependency is never inherited by consumers already"
                    : "an optional runtime-only dependency would reach no class path of a consumer, so declare it as runtime-only"
                    + " in the project that runs it"));
        }
        return optional ? DependencyKind.OPTIONAL : base;
    }

    /** Returns {@code [group, artifact]} for {@code maven:group:artifact}, or {@code null}. */
    private static String[] mavenCoordinate(String key) {
        if (!key.startsWith("maven:")) {
            return null;
        }
        String[] parts = key.substring("maven:".length()).split(":", -1);
        if (parts.length != 2 || !MAVEN_PART.matcher(parts[0]).matches() || !MAVEN_PART.matcher(parts[1]).matches()) {
            return null;
        }
        return parts;
    }

    private static MavenDependency maven(String key, TomlTable.Entry e, boolean dev) {
        String[] ga = mavenCoordinate(key);
        if (ga == null) {
            throw new TomlException(e.keyPosition(), "\"" + key + "\" is not a Maven coordinate; write \"maven:group:artifact\"");
        }
        String version;
        DependencyKind kind = DependencyKind.COMPILE;
        if (e.value() instanceof String s) {
            version = s;
        } else if (e.value() instanceof TomlTable t) {
            unknownKeys(t, MAVEN_KEYS, key);
            version = string(t, "version");
            if (version == null) {
                throw new TomlException(t.position(), "\"" + key + "\" needs a version");
            }
            kind = kind(t, dev);
        } else {
            throw new TomlException(e.valuePosition(), "expected a version string or an inline table for \"" + key + "\"");
        }
        if (version.isBlank()) {
            throw new TomlException(e.valuePosition(), "\"" + key + "\" needs a version");
        }
        return new MavenDependency(ga[0], ga[1], version, kind, e.keyPosition());
    }

    private static GitDependency git(String key, TomlTable.Entry e, boolean dev) {
        String problem = PackagePath.problem(key);
        if (problem != null) {
            throw new TomlException(e.keyPosition(), "\"" + key + "\": " + problem
                    + (key.contains(":") ? " (Maven coordinates start with \"maven:\")" : ""));
        }
        if (e.value() instanceof String s) {
            return new GitDependency(key, minimum(s, e.valuePosition()), null, "", DependencyKind.COMPILE, e.keyPosition());
        }
        if (!(e.value() instanceof TomlTable t)) {
            throw new TomlException(e.valuePosition(), "expected a string, an inline table or a version, found "
                    + describe(e.value()));
        }
        unknownKeys(t, GIT_KEYS, key);
        String subdir = subdirectory(key, t);
        int forms = (t.has("version") ? 1 : 0) + (t.has("tag") ? 1 : 0) + (t.has("rev") ? 1 : 0);
        if (forms != 1) {
            throw new TomlException(t.position(), "\"" + key + "\" needs exactly one of version, tag or rev");
        }
        Requirement req;
        if (t.has("version")) {
            req = minimum(string(t, "version"), t.entry("version").valuePosition());
        } else if (t.has("tag")) {
            String tag = string(t, "tag");
            req = new Requirement.Minimum(Version.fromTag(tag, subdir).orElseThrow(() -> new TomlException(
                    t.entry("tag").valuePosition(), "tag \"" + tag + "\" is not a version tag such as "
                    + Version.tagPrefix(subdir) + "v1.4.0" + (subdir.isEmpty() ? "" : " (the tags of a package in a"
                    + " subdirectory start with the subdirectory)"))));
        } else {
            String rev = string(t, "rev");
            if (!COMMIT.matcher(rev).matches()) {
                throw new TomlException(t.entry("rev").valuePosition(),
                        "rev must be a full lowercase commit id (40 or 64 hex digits)");
            }
            req = new Requirement.Revision(rev);
        }
        String git = string(t, "git");
        String unsafe = git == null ? null : GitUrl.problem(git);
        if (unsafe != null) {
            // A dependency's manifest is untrusted: git must never read its URL as an option (ING-71).
            throw new TomlException(t.entry("git").valuePosition(), "git must be " + GitUrl.FORMS + ": " + unsafe);
        }
        return new GitDependency(key, req, git, subdir, kind(t, dev), e.keyPosition());
    }

    /**
     * The {@code path} of a git dependency: a safe repository subdirectory that ends the package
     * path, so the identity names the repository and the subdirectory together (ADR-0016).
     * Empty when there is no {@code path}.
     */
    private static String subdirectory(String key, TomlTable t) {
        String subdir = string(t, "path");
        if (subdir == null) {
            return "";
        }
        Position at = t.entry("path").valuePosition();
        String problem = PackagePath.subdirectoryProblem(subdir);
        if (problem != null) {
            throw new TomlException(at, "path: " + problem);
        }
        String repository = PackagePath.repository(key, subdir);
        if (repository == null) {
            throw new TomlException(at, "\"" + key + "\" must end with /" + subdir + ": a package in a subdirectory is"
                    + " named by its repository path followed by the subdirectory");
        }
        String bad = PackagePath.problem(repository);
        if (bad != null) {
            throw new TomlException(at, "the repository path \"" + repository + "\" of \"" + key + "\" is not valid: " + bad);
        }
        return subdir;
    }

    private static Requirement minimum(String text, Position at) {
        if (text.startsWith("v") && Version.fromTag(text).isPresent()) {
            throw new TomlException(at, "write the version without the v (\"" + text.substring(1) + "\"), or use { tag = \"" + text + "\" }");
        }
        return new Requirement.Minimum(Version.tryParse(text).orElseThrow(() -> new TomlException(at,
                "\"" + text + "\" is not a semantic version (expected MAJOR.MINOR.PATCH, for example 1.4.0)")));
    }

    private static void unknownKeys(TomlTable t, Set<String> allowed, String dep) {
        for (String k : t.keys()) {
            if (!allowed.contains(k)) {
                throw new TomlException(t.entry(k).keyPosition(), "unknown key \"" + k + "\" for \"" + dep + "\" (expected one of "
                        + String.join(", ", allowed.stream().sorted().toList()) + ")");
            }
        }
    }

    private static String describe(Object value) {
        if (value instanceof List<?>) {
            return "an array";
        }
        if (value instanceof Long) {
            return "an integer";
        }
        if (value instanceof Boolean) {
            return "a boolean";
        }
        return String.valueOf(value);
    }
}
