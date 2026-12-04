package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.LockEntry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prebuilt binaries (ING-19, ADR-0027, docs/prebuilt.md): the statement a signed release tag makes
 * about the jar a package publishes, the names of its assets, when an asset may stand for an
 * output of binary mode, and how a maintainer builds one.
 *
 * <p>A statement is one line of the tag message:
 * {@code ingot-prebuilt: <path> <version> java=<release> recipe=<n> closure=sha256:<hex>
 * jar=sha256:<hex> sources=sha256:<hex>}. The tag's signature covers it; nothing here trusts a
 * statement on its own.
 */
public final class Prebuilt {
    /** What starts a statement line in a tag message. */
    public static final String MARKER = "ingot-prebuilt: ";

    /** The largest asset Ingot downloads: a jar beyond this is not used, and the package is compiled. */
    public static final long MAX_BYTES = 256L * 1024 * 1024;

    private static final Pattern LINE = Pattern.compile(Pattern.quote(MARKER) + "(\\S+) (\\S+) (.*)");

    private Prebuilt() {}

    /** The jar and the sources jar of an asset. */
    public record Jars(byte[] jar, byte[] sources) {}

    /**
     * What a signed tag says about the jar of {@code path} at {@code version}.
     *
     * @param release the {@code javac --release} the jar targets, the package's {@code java} key
     * @param recipe the version of binary mode's compile recipe ({@link OutputCache#RECIPE})
     * @param closure {@link #closure} of the packages it was compiled against
     * @param jar {@code sha256:<hex>} of the jar
     * @param sources {@code sha256:<hex>} of the sources jar
     */
    public record Statement(String path, String version, String release, int recipe, String closure, String jar, String sources) {
        /** What ingot.lock records: the statement without the package path and version, which the entry has. */
        public String lockValue() {
            return "java=" + release + " recipe=" + recipe + " closure=" + closure + " jar=" + jar + " sources=" + sources;
        }

        /** The line of the tag message. */
        public String line() {
            return MARKER + path + " " + version + " " + lockValue();
        }

        /** The statement {@code value} of a lock entry ({@link LockEntry#prebuilt()}) records, if any. */
        public static Optional<Statement> of(LockEntry e) {
            return e.prebuilt().isEmpty() ? Optional.empty() : Optional.of(parse(e.path(), e.version(), e.prebuilt()));
        }

        static Statement parse(String path, String version, String value) {
            Matcher m = LockEntry.PREBUILT.matcher(value);
            if (!m.matches()) {
                throw new IngotException("not a prebuilt statement: \"" + value + "\"");
            }
            return new Statement(path, version, m.group(1), Integer.parseInt(m.group(2)), m.group(3), m.group(4), m.group(5));
        }
    }

    /**
     * The statements of a tag message: every line that starts with {@link #MARKER}.
     *
     * @throws IngotException when such a line is malformed, so a typo in a release is noticed
     */
    public static List<Statement> statements(String message) {
        List<Statement> out = new ArrayList<>();
        for (String line : message.split("\n", -1)) {
            String l = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (!l.startsWith(MARKER)) {
                continue;
            }
            Matcher m = LINE.matcher(l);
            if (!m.matches()) {
                throw new IngotException("a malformed prebuilt statement: \"" + l + "\"");
            }
            out.add(Statement.parse(m.group(1), m.group(2), m.group(3)));
        }
        return out;
    }

    /** The asset name of the jar of {@code path} at {@code version}: {@code <name>-<version>-ingot.jar}. */
    public static String jarName(String path, String version) {
        return path.substring(path.lastIndexOf('/') + 1) + "-" + version + "-ingot.jar";
    }

    /** The asset name of the sources jar: {@code <name>-<version>-ingot-sources.jar}. */
    public static String sourcesName(String path, String version) {
        return path.substring(path.lastIndexOf('/') + 1) + "-" + version + "-ingot-sources.jar";
    }

    /** {@code sha256:<hex>} of {@code content}. */
    public static String sha256(byte[] content) {
        return "sha256:" + OutputCache.sha256(content);
    }

    /**
     * The digest of what a package is compiled against: the SHA-256 of the sorted lines
     * {@code <path> <version> <commit> release <java>} of every package of {@code closure}, each
     * an output of {@code plan}. The commit fixes the content of a package at its path.
     */
    public static String closure(List<String> closure, Map<String, Output> plan) {
        List<String> lines = new ArrayList<>();
        for (String c : closure) {
            Output d = plan.get(c);
            if (d == null) {
                throw new IngotException(c + " is not in the build list");
            }
            lines.add(d.path() + " " + d.version() + " " + d.commit() + " release " + d.release() + "\n");
        }
        lines.sort(null);
        return "sha256:" + OutputCache.sha256(String.join("", lines));
    }

    /**
     * Why the asset {@code s} cannot stand for {@code o}, the output binary mode would compile
     * (ADR-0027 rule 3), or empty when it can.
     */
    public static Optional<String> ineligible(Statement s, Output o, Map<String, Output> plan) {
        if (!s.path().equals(o.path()) || !s.version().equals(o.version())) {
            return Optional.of("it is declared for " + s.path() + " " + s.version());
        }
        if (!o.selfContained()) {
            return Optional.of("the package needs Maven artifacts or annotation processors to compile");
        }
        if (s.recipe() != OutputCache.RECIPE) {
            return Optional.of("it was compiled with recipe " + s.recipe() + ", and this Ingot compiles with recipe " + OutputCache.RECIPE);
        }
        if (!s.release().equals(o.release())) {
            return Optional.of("it targets Java " + s.release() + ", and the package is compiled for Java " + o.release());
        }
        if (!s.closure().equals(closure(o.closure(), plan))) {
            return Optional.of("it was compiled against other versions of the packages it depends on than this build selects");
        }
        return Optional.empty();
    }

    /** A jar built for a release: its statement and its two files. */
    public record Published(Statement statement, byte[] jar, byte[] sources) {}

    /**
     * Compiles the package in {@code directory} as binary mode compiles it for a consumer that
     * selects the versions of {@code plan} (the package's own lock): against the jars of
     * {@code closure}, which the output cache compiles first when it lacks them.
     *
     * @param module the package's {@code [package] module}, or {@code null}: the jar names it as
     *     {@code Automatic-Module-Name} as binary mode does (ING-75), so it is part of the jar's digest
     * @param closure the packages of its compile class path ({@code Classpaths.rootCompile})
     * @throws IngotException when a package of the closure needs Maven artifacts to compile
     */
    public static Published build(String path, String version, String release, String module, Path directory,
            List<String> closure, Map<String, Output> plan, OutputCache cache) {
        List<Path> classpath = new ArrayList<>();
        for (String c : closure) {
            Output d = plan.get(c);
            if (d == null || !d.selfContained()) {
                throw new IngotException("cannot build a prebuilt jar of " + path + ": " + c + " needs Maven artifacts or annotation"
                        + " processors to compile, and prebuilt jars are compiled by Ingot alone (docs/prebuilt.md#what-qualifies)");
            }
            cache.ensure(d, plan);
            classpath.add(cache.jar(d));
        }
        String coordinate = Output.coordinate(path);
        int colon = coordinate.indexOf(':');
        Output self = new Output("0".repeat(64), path, version, "", coordinate.substring(0, colon), coordinate.substring(colon + 1),
                release, directory, List.of(), List.copyOf(closure), List.of(), List.of(), "", List.of(), List.of(), List.of(), List.of(),
                module);
        JavaCompilation.Jars jars = JavaCompilation.compile(self, classpath);
        Statement s = new Statement(path, version, release, OutputCache.RECIPE, closure(closure, plan), sha256(jars.jar()),
                sha256(jars.sources()));
        return new Published(s, jars.jar(), jars.sources());
    }
}
