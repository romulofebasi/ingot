package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads {@code ingot.toml} into a {@link Manifest}, rejecting unknown keys (docs/manifest.md). */
public final class ManifestParser {
    public static final String FILE_NAME = "ingot.toml";

    private static final Set<String> TOP_LEVEL = Set.of("package", "dependencies", "dev-dependencies");
    private static final Set<String> PACKAGE_KEYS = Set.of("name", "module", "java", "description", "license", "provides", "transport");
    private static final Set<String> TRANSPORTS = Set.of(PackageInfo.GIT, PackageInfo.VENDOR, PackageInfo.IMPORT);
    private static final Set<String> GIT_KEYS = Set.of("version", "tag", "rev", "git");
    private static final Set<String> MAVEN_KEYS = Set.of("version");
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
                        "unknown key \"" + key + "\" (expected [package], [dependencies] or [dev-dependencies])");
            }
        }
        TomlTable pkg = table(root, "package");
        if (pkg == null) {
            throw new TomlException(new Position(source, 1, 1), "missing [package] table");
        }
        PackageInfo info = packageInfo(pkg);
        List<Dependency> deps = dependencies(table(root, "dependencies"));
        List<Dependency> dev = dependencies(table(root, "dev-dependencies"));
        return new Manifest(source, info, deps, dev);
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
            check(pkg, "module", MODULE.matcher(module).matches(), "module must be a Java module name such as com.acme.money");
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
        return new PackageInfo(name, module, java == null ? PackageInfo.DEFAULT_JAVA : java,
                string(pkg, "description"), string(pkg, "license"), provides, transport);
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

    private static List<Dependency> dependencies(TomlTable table) {
        List<Dependency> out = new ArrayList<>();
        if (table == null) {
            return out;
        }
        for (String key : table.keys()) {
            TomlTable.Entry e = table.entry(key);
            out.add(key.startsWith("maven:") ? maven(key, e) : git(key, e));
        }
        return out;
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

    private static MavenDependency maven(String key, TomlTable.Entry e) {
        String[] ga = mavenCoordinate(key);
        if (ga == null) {
            throw new TomlException(e.keyPosition(), "\"" + key + "\" is not a Maven coordinate; write \"maven:group:artifact\"");
        }
        String version;
        if (e.value() instanceof String s) {
            version = s;
        } else if (e.value() instanceof TomlTable t) {
            unknownKeys(t, MAVEN_KEYS, key);
            version = string(t, "version");
            if (version == null) {
                throw new TomlException(t.position(), "\"" + key + "\" needs a version");
            }
        } else {
            throw new TomlException(e.valuePosition(), "expected a version string or an inline table for \"" + key + "\"");
        }
        if (version.isBlank()) {
            throw new TomlException(e.valuePosition(), "\"" + key + "\" needs a version");
        }
        return new MavenDependency(ga[0], ga[1], version);
    }

    private static GitDependency git(String key, TomlTable.Entry e) {
        String problem = PackagePath.problem(key);
        if (problem != null) {
            throw new TomlException(e.keyPosition(), "\"" + key + "\": " + problem
                    + (key.contains(":") ? " (Maven coordinates start with \"maven:\")" : ""));
        }
        if (e.value() instanceof String s) {
            return new GitDependency(key, minimum(s, e.valuePosition()), null);
        }
        if (!(e.value() instanceof TomlTable t)) {
            throw new TomlException(e.valuePosition(), "expected a string, an inline table or a version, found "
                    + describe(e.value()));
        }
        unknownKeys(t, GIT_KEYS, key);
        int forms = (t.has("version") ? 1 : 0) + (t.has("tag") ? 1 : 0) + (t.has("rev") ? 1 : 0);
        if (forms != 1) {
            throw new TomlException(t.position(), "\"" + key + "\" needs exactly one of version, tag or rev");
        }
        Requirement req;
        if (t.has("version")) {
            req = minimum(string(t, "version"), t.entry("version").valuePosition());
        } else if (t.has("tag")) {
            String tag = string(t, "tag");
            req = new Requirement.Minimum(Version.fromTag(tag).orElseThrow(() -> new TomlException(
                    t.entry("tag").valuePosition(), "tag \"" + tag + "\" is not a version tag such as v1.4.0")));
        } else {
            String rev = string(t, "rev");
            if (!COMMIT.matcher(rev).matches()) {
                throw new TomlException(t.entry("rev").valuePosition(),
                        "rev must be a full lowercase commit id (40 or 64 hex digits)");
            }
            req = new Requirement.Revision(rev);
        }
        String git = string(t, "git");
        if (git != null && git.isBlank()) {
            throw new TomlException(t.entry("git").valuePosition(), "git must be a URL");
        }
        return new GitDependency(key, req, git);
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
