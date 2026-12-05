package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.DependencyKind;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One package as binary mode compiles it (ING-32, docs/gradle-plugin.md#binary-mode): the key
 * of its entry in the output cache and everything the compile and the Maven metadata need.
 *
 * <p>It is written as text into its entry ({@value OutputCache#RECORD}), where prune reads the
 * trees it was compiled from, and it travels to a Gradle task in the same form.
 *
 * @param key the hex SHA-256 of the compile inputs ({@link OutputCache#plan}), the entry's name
 * @param group the module coordinate's group ({@link #coordinate})
 * @param name the module coordinate's name
 * @param release the {@code javac --release} value, the package's {@code java} key
 * @param sources the package's source tree
 * @param dependencies {@code group:artifact:version} of what the package requires directly, for
 *     the Maven metadata: other packages by their module coordinate and selected version, and
 *     the Maven artifacts it passes through
 * @param closure the package paths it compiles against, transitively, sorted
 * @param trees the tree names ({@code GitSource.treeName}) of the package and its closure
 * @param maven the Maven artifacts ({@code group:artifact:version}) of the package and its
 *     closure that no package provides, sorted: an output with any is compiled by the host
 *     build, which resolves them ({@link OutputCache#store})
 * @param compiler the JDK identity that entered the key ({@code JavaCompilation.compilerId}),
 *     so the key can be computed again from the record (ING-33); empty in records written
 *     before Ingot 0.6
 * @param kinds {@code <label> <group:artifact:version>} for each entry of {@code dependencies}
 *     whose kind is not {@code compile} ({@link DependencyKind#label()}, ADR-0017), so the
 *     metadata gives it its scope and variants; empty when every dependency is compile
 * @param processors the package's own annotation processors ({@code group:artifact:version}),
 *     in processor path order (ADR-0020); the host resolves their path, so an output with any
 *     is not {@link #selfContained()}; empty without processors
 * @param processorOptions {@code key=value} of each processor option, sorted, passed as {@code -A}
 * @param processorJars {@code artifact:version sha256:<hex>} of every jar of the processor path,
 *     as {@code ingot.lock} pins it (lock order); in the key, so outputs compiled by other
 *     processor bytes never share an entry. Empty while the path is not pinned: such an output
 *     is compiled but never stored ({@link OutputCache#store})
 * @param moduleName the package's JPMS module name, its {@code [package] module} key (ING-75):
 *     the jar's manifest names it as {@code Automatic-Module-Name} unless the jar has a
 *     {@code module-info.class}. In the key; empty when the package declares none
 * @param classpath the effective compile class path the host compiled against (ING-74), one
 *     line per entry in class path order ({@link CompileClasspath}); {@link #key} is then the
 *     effective key ({@link OutputCache#effective}). Empty for an output Ingot compiles alone,
 *     whose key the plan already gives
 */
public record Output(String key, String path, String version, String commit, String group, String name, String release,
        Path sources, List<String> dependencies, List<String> closure, List<String> trees, List<String> maven, String compiler,
        List<String> kinds, List<String> processors, List<String> processorOptions, List<String> processorJars,
        String moduleName, List<String> classpath) {
    public Output {
        classpath = List.copyOf(classpath);
        dependencies = List.copyOf(dependencies);
        closure = List.copyOf(closure);
        trees = List.copyOf(trees);
        maven = List.copyOf(maven);
        kinds = List.copyOf(kinds);
        processors = List.copyOf(processors);
        processorOptions = List.copyOf(processorOptions);
        processorJars = List.copyOf(processorJars);
        moduleName = moduleName == null ? "" : moduleName;
    }

    /** An output whose class path the plan gives (no effective class path). */
    public Output(String key, String path, String version, String commit, String group, String name, String release,
            Path sources, List<String> dependencies, List<String> closure, List<String> trees, List<String> maven, String compiler,
            List<String> kinds, List<String> processors, List<String> processorOptions, List<String> processorJars,
            String moduleName) {
        this(key, path, version, commit, group, name, release, sources, dependencies, closure, trees, maven, compiler, kinds,
                processors, processorOptions, processorJars, moduleName, List.of());
    }

    /** An output without a module name. */
    public Output(String key, String path, String version, String commit, String group, String name, String release,
            Path sources, List<String> dependencies, List<String> closure, List<String> trees, List<String> maven, String compiler,
            List<String> kinds, List<String> processors, List<String> processorOptions, List<String> processorJars) {
        this(key, path, version, commit, group, name, release, sources, dependencies, closure, trees, maven, compiler, kinds,
                processors, processorOptions, processorJars, "");
    }

    /** An output with processors whose path is not pinned yet. */
    public Output(String key, String path, String version, String commit, String group, String name, String release,
            Path sources, List<String> dependencies, List<String> closure, List<String> trees, List<String> maven, String compiler,
            List<String> kinds, List<String> processors, List<String> processorOptions) {
        this(key, path, version, commit, group, name, release, sources, dependencies, closure, trees, maven, compiler, kinds,
                processors, processorOptions, List.of());
    }

    /** An output without annotation processors. */
    public Output(String key, String path, String version, String commit, String group, String name, String release,
            Path sources, List<String> dependencies, List<String> closure, List<String> trees, List<String> maven, String compiler,
            List<String> kinds) {
        this(key, path, version, commit, group, name, release, sources, dependencies, closure, trees, maven, compiler, kinds,
                List.of(), List.of(), List.of());
    }

    /** An output whose dependencies are all {@code compile}. */
    public Output(String key, String path, String version, String commit, String group, String name, String release,
            Path sources, List<String> dependencies, List<String> closure, List<String> trees, List<String> maven, String compiler) {
        this(key, path, version, commit, group, name, release, sources, dependencies, closure, trees, maven, compiler, List.of());
    }

    /** The kind of the dependency {@code group:artifact:version} of {@link #dependencies}. */
    public DependencyKind kindOf(String dependency) {
        for (String k : kinds) {
            int space = k.indexOf(' ');
            if (k.substring(space + 1).equals(dependency)) {
                return DependencyKind.ofLabel(k.substring(0, space)).orElseThrow(
                        () -> new IngotException("unknown dependency kind in " + SCHEMA + ": " + k));
            }
        }
        return DependencyKind.COMPILE;
    }

    /**
     * The module coordinate ({@code group:name}) that stands for a package path: the last
     * segment is the name and the rest, with {@code /} turned into {@code .}, is the group.
     * {@code github.com/acme/money-java} is {@code github.com.acme:money-java}.
     */
    public static String coordinate(String path) {
        int slash = path.lastIndexOf('/');
        return path.substring(0, slash).replace('/', '.') + ":" + path.substring(slash + 1);
    }

    /**
     * Whether Ingot compiles it alone: nothing in its closure comes from a Maven repository, and
     * it runs no annotation processor (the host resolves processor paths, ADR-0020).
     */
    public boolean selfContained() {
        return maven.isEmpty() && processors.isEmpty();
    }

    /** {@code group:name:version}. */
    public String module() {
        return group + ":" + name + ":" + version;
    }

    /** The jar's path inside the entry's Maven repository. */
    String jar() {
        return file("");
    }

    /** {@code repo/<group as path>/<name>/<version>/<name>-<version><suffix>} inside the entry. */
    String file(String suffix) {
        return OutputCache.REPOSITORY + "/" + group.replace('.', '/') + "/" + name + "/" + version + "/" + name + "-" + version
                + (suffix.isEmpty() ? ".jar" : suffix);
    }

    /** One {@code field value} line per value; lists repeat their field. */
    public String encode() {
        StringBuilder sb = new StringBuilder("schema ").append(SCHEMA).append('\n');
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("key", key);
        fields.put("path", path);
        fields.put("version", version);
        fields.put("commit", commit);
        fields.put("group", group);
        fields.put("name", name);
        fields.put("release", release);
        fields.put("sources", sources.toString());
        if (!compiler.isEmpty()) {
            fields.put("compiler", compiler);
        }
        if (!moduleName.isEmpty()) {
            fields.put("module", moduleName);
        }
        fields.forEach((f, v) -> line(sb, f, v));
        dependencies.forEach(v -> line(sb, "dependency", v));
        closure.forEach(v -> line(sb, "closure", v));
        trees.forEach(v -> line(sb, "tree", v));
        maven.forEach(v -> line(sb, "maven", v));
        kinds.forEach(v -> line(sb, "kind", v));
        processors.forEach(v -> line(sb, "processor", v));
        processorOptions.forEach(v -> line(sb, "processor-option", v));
        processorJars.forEach(v -> line(sb, "processor-jar", v));
        classpath.forEach(v -> line(sb, "classpath", v));
        return sb.toString();
    }

    private static void line(StringBuilder sb, String field, String value) {
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("a line break is not supported in " + field + " " + value);
        }
        sb.append(field).append(' ').append(value).append('\n');
    }

    /** Reads {@link #encode()}. */
    public static Output decode(String text) {
        Map<String, String> single = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        for (String f : Arrays.asList("dependency", "closure", "tree", "maven", "kind", "processor", "processor-option", "processor-jar", "classpath")) {
            lists.put(f, new ArrayList<>());
        }
        for (String line : text.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            int space = line.indexOf(' ');
            String field = space < 0 ? line : line.substring(0, space);
            String value = space < 0 ? "" : line.substring(space + 1);
            if (lists.containsKey(field)) {
                lists.get(field).add(value);
            } else {
                single.put(field, value);
            }
        }
        if (!SCHEMA.equals(single.get("schema"))) {
            throw new IngotException("not an " + SCHEMA + " record: " + single.get("schema"));
        }
        return new Output(field(single, "key"), field(single, "path"), field(single, "version"), field(single, "commit"),
                field(single, "group"), field(single, "name"), field(single, "release"), Path.of(field(single, "sources")),
                lists.get("dependency"), lists.get("closure"), lists.get("tree"), lists.get("maven"), single.getOrDefault("compiler", ""), lists.get("kind"),
                lists.get("processor"), lists.get("processor-option"), lists.get("processor-jar"), single.getOrDefault("module", ""),
                lists.get("classpath"));
    }

    private static String field(Map<String, String> fields, String name) {
        String v = fields.get(name);
        if (v == null) {
            throw new IngotException("the " + SCHEMA + " record has no " + name);
        }
        return v;
    }

    /** The format of {@link #encode()}. */
    static final String SCHEMA = "ingot.output/1";
}
