package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/**
 * The compile recipe of binary mode: {@code javax.tools} in the calling thread, class files
 * kept in memory, and jars written with sorted entries and a fixed time, so the same inputs
 * on the same JDK always give the same bytes. Annotation processors run only when the package
 * declares them (ADR-0020): then {@code -proc:full} with the declared processor path set
 * explicitly, so a processor on the class path never runs, and the files they generate are kept
 * in memory too. Otherwise {@code -proc:none}.
 */
final class JavaCompilation {
    /** The options every package is compiled with, besides {@code --release}. Part of the key. */
    static final List<String> OPTIONS = List.of("-g", "-proc:none", "-encoding", "UTF-8", "-sourcepath", "");

    private static final String JAVA = "src/main/java";
    private static final String RESOURCES = "src/main/resources";
    private static final LocalDateTime TIME = LocalDateTime.of(1980, 2, 1, 0, 0);
    private static final int MAX_ERRORS = 20;

    /** The jar and the sources jar of one package. */
    record Jars(byte[] jar, byte[] sources) {}

    /** What one {@code javac} run wrote: class files and other class output by jar entry, generated sources by path. */
    private record Written(SortedMap<String, byte[]> classes, SortedMap<String, byte[]> sources) {}

    private JavaCompilation() {}

    /** The vendor and version of the JDK whose {@code javac} this process runs. Part of the key. */
    static String compilerId() {
        return System.getProperty("java.vendor") + " " + System.getProperty("java.runtime.version");
    }

    /**
     * Compiles {@code o}'s {@code src/main/java} against {@code classpath} and packs its classes
     * and {@code src/main/resources}.
     *
     * @throws CompileException with javac's errors when the package does not compile
     */
    static Jars compile(Output o, List<Path> classpath) {
        return compile(o, classpath, List.of());
    }

    /**
     * {@link #compile(Output, List)} with {@code processorPath}, the jars of {@code o}'s declared
     * annotation processors and their dependencies. Generated sources go into the sources jar,
     * under their package path, and other files a processor writes as class output into the jar.
     */
    static Jars compile(Output o, List<Path> classpath, List<Path> processorPath) {
        Path root = o.sources();
        // ING-111: a package with nothing this recipe builds fails here, not in its consumer.
        JavaSources.require(o.path() + " " + o.version(), root);
        List<Path> sources = files(root.resolve(JAVA)).stream().filter(p -> p.toString().endsWith(".java")).toList();
        Written written = sources.isEmpty() ? new Written(new TreeMap<>(), new TreeMap<>()) : javac(o, sources, classpath, processorPath);
        SortedMap<String, byte[]> jar = new TreeMap<>(written.classes());
        SortedMap<String, byte[]> sourcesJar = new TreeMap<>(written.sources());
        for (Path p : files(root.resolve(RESOURCES))) {
            byte[] content = read(p);
            String name = relative(root.resolve(RESOURCES), p);
            jar.putIfAbsent(name, content);
            sourcesJar.putIfAbsent(name, content);
        }
        for (Path p : files(root.resolve(JAVA))) {
            sourcesJar.putIfAbsent(relative(root.resolve(JAVA), p), read(p));
        }
        // ING-75: a jar that is not an explicit module takes its name from [package] module, so a
        // modular consumer can require it; an explicit module names itself in module-info.class.
        String automatic = jar.containsKey(MODULE_INFO) ? "" : o.moduleName();
        return new Jars(zip(jar, manifest(automatic)), zip(sourcesJar));
    }

    /**
     * The manifest of a jar: {@code Manifest-Version}, {@code Created-By} and, when
     * {@code automaticModuleName} is not empty, {@code Automatic-Module-Name}, in that order.
     * A line longer than 72 bytes continues on the next one, after a space (the JAR file
     * specification); a module name is ASCII.
     */
    static byte[] manifest(String automaticModuleName) {
        StringBuilder sb = new StringBuilder("Manifest-Version: 1.0\r\nCreated-By: Ingot\r\n");
        if (!automaticModuleName.isEmpty()) {
            String line = "Automatic-Module-Name: " + automaticModuleName;
            sb.append(line, 0, Math.min(72, line.length())).append("\r\n");
            for (int i = 72; i < line.length(); i += 71) {
                sb.append(' ').append(line, i, Math.min(i + 71, line.length())).append("\r\n");
            }
        }
        return sb.append("\r\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    /** The options of a package that runs processors: {@link #OPTIONS} with {@code -proc:full}, then each {@code -A}. */
    static List<String> options(Output o) {
        if (o.processors().isEmpty()) {
            return OPTIONS;
        }
        List<String> out = new ArrayList<>();
        for (String option : OPTIONS) {
            out.add(option.equals("-proc:none") ? "-proc:full" : option);
        }
        o.processorOptions().forEach(a -> out.add("-A" + a));
        return out;
    }

    private static Written javac(Output o, List<Path> sources, List<Path> classpath, List<Path> processorPath) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new IngotException("binary mode compiles packages with javax.tools, and the Java runtime "
                    + System.getProperty("java.home") + " has no compiler: run the build on a JDK");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        SortedMap<String, byte[]> classes = new TreeMap<>();
        SortedMap<String, byte[]> generated = new TreeMap<>();
        boolean module = sources.stream().anyMatch(p -> p.getFileName().toString().equals("module-info.java"));
        try (StandardJavaFileManager standard = javac.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            standard.setLocationFromPaths(module ? StandardLocation.MODULE_PATH : StandardLocation.CLASS_PATH, classpath);
            if (!o.processors().isEmpty()) {
                standard.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, processorPath);
            }
            JavaFileManager memory = new ForwardingJavaFileManager<>(standard) {
                @Override
                public JavaFileObject getJavaFileForOutput(JavaFileManager.Location location, String className,
                        JavaFileObject.Kind kind, FileObject sibling) throws IOException {
                    if (kind == JavaFileObject.Kind.CLASS) {
                        return new MemoryFile(className.replace('.', '/') + ".class", kind, classes);
                    }
                    if (kind == JavaFileObject.Kind.SOURCE) {
                        // A source a processor generates (ADR-0020): compiled with the package and shipped in its sources jar.
                        return new MemoryFile(className.replace('.', '/') + ".java", kind, generated);
                    }
                    return super.getJavaFileForOutput(location, className, kind, sibling);
                }

                @Override
                public FileObject getFileForOutput(JavaFileManager.Location location, String packageName, String relativeName,
                        FileObject sibling) throws IOException {
                    String dir = packageName.isEmpty() ? "" : packageName.replace('.', '/') + "/";
                    if (location == StandardLocation.CLASS_OUTPUT) {
                        return new MemoryFile(dir + relativeName, JavaFileObject.Kind.OTHER, classes);
                    }
                    if (location == StandardLocation.SOURCE_OUTPUT) {
                        return new MemoryFile(dir + relativeName, JavaFileObject.Kind.OTHER, generated);
                    }
                    throw new IOException("a processor may write only class or source output, not to " + location.getName());
                }
            };
            List<String> options = new ArrayList<>(List.of("--release", o.release()));
            options.addAll(options(o));
            if (module) {
                // javac compiles a module-info.java only from a source path: the package's own
                // tree, whose every source is on the command line already.
                options.set(options.indexOf("-sourcepath") + 1, o.sources().resolve(JAVA).toString());
            }
            StringWriter notes = new StringWriter();
            Boolean ok = javac.getTask(notes, memory, diagnostics, options, null, standard.getJavaFileObjectsFromPaths(sources))
                    .call();
            if (!Boolean.TRUE.equals(ok)) {
                throw new CompileException(o.path(), "cannot compile " + o.path() + " " + o.version() + " (javac --release " + o.release()
                        + " of " + compilerId() + "):\n" + errors(o.sources(), diagnostics, notes.toString()));
            }
        } catch (IOException e) {
            throw new IngotException("cannot compile " + o.path() + " " + o.version() + ": " + e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            // javac rejects an option, such as a --release this JDK does not support.
            throw new IngotException("cannot compile " + o.path() + " " + o.version() + ": " + e.getMessage(), e);
        }
        return new Written(classes, generated);
    }

    /**
     * A file {@code javac} writes, kept in {@code into} under {@code entry} when it is closed and
     * readable again, as {@code javac} reads the sources processors generate.
     */
    private static final class MemoryFile extends SimpleJavaFileObject {
        private final String entry;
        private final SortedMap<String, byte[]> into;

        MemoryFile(String entry, JavaFileObject.Kind kind, SortedMap<String, byte[]> into) {
            super(URI.create("memory:///" + entry), kind);
            this.entry = entry;
            this.into = into;
        }

        @Override
        public OutputStream openOutputStream() {
            return new ByteArrayOutputStream() {
                @Override
                public void close() {
                    into.put(entry, toByteArray());
                }
            };
        }

        @Override
        public Writer openWriter() {
            return new OutputStreamWriter(openOutputStream(), StandardCharsets.UTF_8);
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) throws IOException {
            byte[] content = into.get(entry);
            if (content == null) {
                throw new IOException(entry + " was not written");
            }
            return new String(content, StandardCharsets.UTF_8);
        }

        @Override
        public java.io.InputStream openInputStream() throws IOException {
            return new java.io.ByteArrayInputStream(getCharContent(false).toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String errors(Path root, DiagnosticCollector<JavaFileObject> diagnostics, String notes) {
        List<String> lines = new ArrayList<>();
        int errors = 0;
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getKind() != Diagnostic.Kind.ERROR) {
                continue;
            }
            if (++errors > MAX_ERRORS) {
                continue;
            }
            String where = "";
            if (d.getSource() != null && "file".equals(d.getSource().toUri().getScheme())) {
                Path file = Path.of(d.getSource().toUri());
                where = (file.startsWith(root) ? root.relativize(file).toString().replace('\\', '/') : file.toString())
                        + ":" + d.getLineNumber() + ": ";
            } else if (d.getSource() != null) {
                // A source a processor generated, kept in memory.
                where = "generated " + d.getSource().toUri().getPath().substring(1) + ":" + d.getLineNumber() + ": ";
            }
            lines.add("  " + where + "error: " + d.getMessage(Locale.ROOT));
        }
        if (errors > MAX_ERRORS) {
            lines.add("  ... and " + (errors - MAX_ERRORS) + " more errors");
        }
        if (lines.isEmpty()) {
            lines.add("  " + notes.strip());
        }
        return String.join("\n", lines);
    }

    /** Regular files under {@code dir}, sorted by path; links are not followed. */
    private static List<Path> files(Path dir) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
    }

    private static byte[] read(Path p) {
        try {
            return Files.readAllBytes(p);
        } catch (IOException e) {
            throw new IngotException("cannot read " + p + ": " + e.getMessage(), e);
        }
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final String MODULE_INFO = "module-info.class";

    /** {@link #zip(SortedMap, byte[])} with the plain manifest, which names no module. */
    static byte[] zip(SortedMap<String, byte[]> files) {
        return zip(files, manifest(""));
    }

    /**
     * A jar with {@code manifest} first, a directory entry for every parent, entries sorted and
     * every time fixed: the bytes depend on the content only.
     */
    static byte[] zip(SortedMap<String, byte[]> files, byte[] manifest) {
        SortedMap<String, byte[]> all = new TreeMap<>(files);
        all.remove(MANIFEST);
        TreeSet<String> directories = new TreeSet<>();
        for (String name : all.keySet()) {
            for (int i = name.indexOf('/'); i >= 0; i = name.indexOf('/', i + 1)) {
                directories.add(name.substring(0, i + 1));
            }
        }
        directories.remove("META-INF/");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip, "META-INF/", null);
            entry(zip, MANIFEST, manifest);
            SortedMap<String, byte[]> entries = new TreeMap<>();
            directories.forEach(d -> entries.put(d, null));
            entries.putAll(all);
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                entry(zip, e.getKey(), e.getValue());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTimeLocal(TIME);
        zip.putNextEntry(e);
        if (content != null) {
            zip.write(content);
        }
        zip.closeEntry();
    }
}
