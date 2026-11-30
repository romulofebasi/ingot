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
 * processing off ({@code -proc:none}) unless a processor path is given.
 *
 * <p>The processor path is the extension point of ING-43: standalone mode passes an empty one
 * until manifests can declare processors with the consumer's consent, so no code from a
 * dependency runs at build time.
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
        List<String> options = new ArrayList<>(List.of("--release", release));
        options.addAll(OPTIONS);
        if (processorPath.isEmpty()) {
            options.add("-proc:none");
        } else {
            options.add("-proc:full");
            options.add("-processorpath");
            options.add(String.join(java.io.File.pathSeparator, processorPath.stream().map(Path::toString).toList()));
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
        boolean module = sources.stream().anyMatch(p -> p.getFileName().toString().equals("module-info.java"));
        StringWriter notes = new StringWriter();
        boolean ok;
        try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            Files.createDirectories(classes);
            files.setLocationFromPaths(module ? StandardLocation.MODULE_PATH : StandardLocation.CLASS_PATH, classpath);
            files.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(classes));
            ok = Boolean.TRUE.equals(javac.getTask(notes, files, diagnostics, options, null, files.getJavaFileObjectsFromPaths(sources))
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
            String hint = processorHint(classpath, options);
            throw new IngotException("cannot compile " + what + " (javac " + String.join(" ", options.subList(0, 2)) + " of "
                    + compilerId() + "):\n" + String.join("\n", errors) + hint);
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
                    return "\nnote: " + p.getFileName() + " declares annotation processors, and standalone mode runs none yet: consented"
                            + " processors are ING-43. Build a project that needs them with the Gradle or Maven bridge"
                            + " (docs/standalone.md#annotation-processors).";
                }
            } catch (IOException e) {
                // Not a jar: javac reported it already.
            }
        }
        return "";
    }
}
