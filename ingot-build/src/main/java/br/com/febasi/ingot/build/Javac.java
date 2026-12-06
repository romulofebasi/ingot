package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.zip.ZipFile;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/**
 * {@code javax.tools} in the calling thread, with the compile recipe of binary mode (ING-32):
 * {@code --release <java> -g -encoding UTF-8}, no implicit source path, and annotation
 * processing off ({@code -proc:none}) unless a processor path is given. Sources with a
 * {@code src/main/java/module-info.java} compile as that module, with the descriptor's directory
 * as the source path (ING-110), as binary mode compiles a git package with one, and the jars it
 * requires on the module path ({@link ModulePath}); other sources compile on the class path.
 *
 * <p>The processor path is that of the package's declared annotation processors (ADR-0020),
 * checked against {@code ingot.lock}; it is empty for a package without them, so no code from a
 * dependency runs at build time unless the root manifest allowed it.
 */
final class Javac {
    /** The options besides {@code --release}, as binary mode compiles packages. Part of the fingerprint. */
    static final List<String> OPTIONS = List.of("-g", "-encoding", "UTF-8", "-sourcepath", "");

    private static final int MAX_DIAGNOSTICS = 20;
    private static final String PROCESSORS = "META-INF/services/javax.annotation.processing.Processor";

    private Javac() {}

    /** The vendor and version of the JDK whose {@code javac} runs. Part of the fingerprint. */
    static String compilerId() {
        return System.getProperty("java.vendor") + " " + System.getProperty("java.runtime.version");
    }

    /** The options for {@code release} and {@code processorPath}, as they enter the fingerprint. */
    static List<String> options(String release, List<Path> processorPath) {
        return options(release, processorPath, List.of());
    }

    /**
     * {@link #options(String, List)} with the processor options ({@code key=value}, ADR-0020),
     * each passed as {@code -Akey=value} when processing is on.
     */
    static List<String> options(String release, List<Path> processorPath, List<String> processorOptions) {
        List<String> options = new ArrayList<>(List.of("--release", release));
        options.addAll(OPTIONS);
        if (processorPath.isEmpty()) {
            options.add("-proc:none");
        } else {
            options.add("-proc:full");
            options.add("-processorpath");
            options.add(String.join(java.io.File.pathSeparator, processorPath.stream().map(Path::toString).toList()));
            processorOptions.forEach(o -> options.add("-A" + o));
        }
        return options;
    }

    /**
     * Compiles {@code sources} into {@code classes}.
     *
     * @param what names the compile in messages, for example {@code app (main)}
     * @param root the directory paths in messages are relative to
     * @param warnings receives javac's warnings, one per line
     * @throws IngotException with javac's errors when the sources do not compile
     */
    static void compile(String what, Path root, List<Path> sources, List<Path> classpath, Path classes, List<String> options,
            Consumer<String> warnings) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new IngotException("ingot build compiles with javax.tools, and the Java runtime " + System.getProperty("java.home")
                    + " has no compiler: run it on a JDK (docs/standalone.md#requirements)");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path descriptor = sources.stream().filter(p -> p.getFileName().toString().equals("module-info.java")).findFirst().orElse(null);
        boolean module = descriptor != null;
        ModulePath path = null;
        if (module) {
            ModulePath.requireLayout(root, descriptor);
            path = ModulePath.of(descriptor, classpath);
        }
        List<String> arguments = module ? sourcePath(options, descriptor.toAbsolutePath().getParent()) : options;
        StringWriter notes = new StringWriter();
        boolean ok;
        try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            Files.createDirectories(classes);
            if (module) {
                files.setLocationFromPaths(StandardLocation.MODULE_PATH, path.modules());
                files.setLocationFromPaths(StandardLocation.CLASS_PATH, path.classpath());
            } else {
                files.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath);
            }
            files.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(classes));
            if (options.contains("-processorpath")) {
                // Sources processors generate go next to the classes, not into them (ADR-0020).
                Path generated = generated(classes);
                delete(generated);
                Files.createDirectories(generated);
                files.setLocationFromPaths(StandardLocation.SOURCE_OUTPUT, List.of(generated));
            }
            ok = Boolean.TRUE.equals(javac.getTask(notes, files, diagnostics, arguments, null, files.getJavaFileObjectsFromPaths(sources))
                    .call());
        } catch (IOException e) {
            throw new IngotException("cannot compile " + what + ": " + e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            // javac rejects an option, such as a --release this JDK does not support.
            throw new IngotException("cannot compile " + what + ": " + e.getMessage(), e);
        }
        List<String> warned = lines(root, diagnostics, false);
        warned.forEach(w -> warnings.accept(what + ": " + w.strip()));
        if (!ok) {
            List<String> errors = lines(root, diagnostics, true);
            if (errors.isEmpty()) {
                errors.add("  " + notes.toString().strip());
            }
            String hint = processorHint(classpath, options) + (module ? path.hint(errors) : "");
            throw new IngotException("cannot compile " + what + " (javac " + String.join(" ", options.subList(0, 2)) + " of "
                    + compilerId() + "):\n" + String.join("\n", errors) + hint);
        }
    }

    /**
     * {@code options} with {@code -sourcepath} set to {@code root} (ING-110): javac compiles a
     * {@code module-info.java} only from a source path, and the directory that holds the
     * descriptor is the root of the module's sources, every one of which is on the command line
     * already. The fingerprint keeps the options without it, so it holds no absolute path.
     */
    private static List<String> sourcePath(List<String> options, Path root) {
        int at = options.indexOf("-sourcepath");
        if (at < 0 || at + 1 >= options.size()) {
            throw new IllegalStateException("the compile options have no -sourcepath to set: " + options);
        }
        List<String> out = new ArrayList<>(options);
        out.set(at + 1, root.toString());
        return out;
    }

    /** {@code build/generated/<set>} for {@code build/classes/<set>}: the sources processors generated. */
    static Path generated(Path classes) {
        return classes.getParent().resolveSibling("generated").resolve(classes.getFileName());
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    private static List<String> lines(Path root, DiagnosticCollector<JavaFileObject> diagnostics, boolean errors) {
        List<String> lines = new ArrayList<>();
        int n = 0;
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            boolean error = d.getKind() == Diagnostic.Kind.ERROR;
            boolean warning = d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING;
            if (errors ? !error : !warning) {
                continue;
            }
            if (++n > MAX_DIAGNOSTICS) {
                continue;
            }
            String where = "";
            if (d.getSource() != null) {
                Path file = Path.of(d.getSource().toUri());
                where = (file.startsWith(root) ? root.relativize(file).toString().replace('\\', '/') : file.toString()) + ":"
                        + d.getLineNumber() + ": ";
            }
            lines.add("  " + where + (error ? "error: " : "warning: ") + d.getMessage(Locale.ROOT));
        }
        if (n > MAX_DIAGNOSTICS) {
            lines.add("  ... and " + (n - MAX_DIAGNOSTICS) + " more");
        }
        return lines;
    }

    /**
     * A note when processing is off and a class path jar declares annotation processors: the
     * errors are probably code the processor would have generated (ING-43).
     */
    private static String processorHint(List<Path> classpath, List<String> options) {
        if (!options.contains("-proc:none")) {
            return "";
        }
        for (Path p : classpath) {
            if (!Files.isRegularFile(p)) {
                continue;
            }
            try (ZipFile zip = new ZipFile(p.toFile())) {
                if (zip.getEntry(PROCESSORS) != null) {
                    return "\nnote: " + p.getFileName() + " declares annotation processors, which do not run from the class path."
                            + " A package runs the processors it declares under [build] annotation-processors, and a dependency's"
                            + " only when the root manifest allows them (docs/manifest.md#annotation-processors).";
                }
            } catch (IOException e) {
                // Not a jar: javac reported it already.
            }
        }
        return "";
    }
}
