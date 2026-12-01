package br.com.febasi.ingot.testing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * A deterministic annotation processor built by the tests (ING-43), never downloaded. For every
 * top-level type of a compilation whose name does not end with {@code Gen}, it generates
 * {@code <Type>Gen} in the same package, with {@code describe()} returning
 * {@code "<greeting> from <Type> by gen <version>"}, and the resource
 * {@code META-INF/gen/<qualified name>.txt}. The greeting is the processor option
 * {@code gen.greeting} (default {@code hello}). Its jar has sorted entries and a fixed time, so
 * one version always has the same bytes.
 */
public final class ProcessorFixture {
    public static final String GROUP = "fixture.gen";
    public static final String ARTIFACT = "gen-processor";

    private static final Map<String, byte[]> JARS = new ConcurrentHashMap<>();
    private static final LocalDateTime TIME = LocalDateTime.of(1980, 2, 1, 0, 0);

    private ProcessorFixture() {}

    /** {@code maven:fixture.gen:gen-processor:<version>}, as a manifest declares it. */
    public static String coordinate(String version) {
        return "maven:" + GROUP + ":" + ARTIFACT + ":" + version;
    }

    /** The processor jar of {@code version}. */
    public static byte[] jar(String version) {
        return JARS.computeIfAbsent(version, ProcessorFixture::build).clone();
    }

    private static String source(String version) {
        return """
                package fixture.gen;

                import java.io.IOException;
                import java.io.UncheckedIOException;
                import java.io.Writer;
                import java.util.Comparator;
                import java.util.List;
                import java.util.Set;
                import javax.annotation.processing.AbstractProcessor;
                import javax.annotation.processing.RoundEnvironment;
                import javax.annotation.processing.SupportedAnnotationTypes;
                import javax.annotation.processing.SupportedOptions;
                import javax.lang.model.SourceVersion;
                import javax.lang.model.element.Element;
                import javax.lang.model.element.NestingKind;
                import javax.lang.model.element.PackageElement;
                import javax.lang.model.element.TypeElement;
                import javax.tools.StandardLocation;

                @SupportedAnnotationTypes("*")
                @SupportedOptions("gen.greeting")
                public final class GenProcessor extends AbstractProcessor {
                    static final String VERSION = "%s";

                    @Override
                    public SourceVersion getSupportedSourceVersion() {
                        return SourceVersion.latestSupported();
                    }

                    @Override
                    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
                        String greeting = processingEnv.getOptions().getOrDefault("gen.greeting", "hello");
                        List<TypeElement> types = round.getRootElements().stream()
                                .filter(e -> e instanceof TypeElement)
                                .map(e -> (TypeElement) e)
                                .filter(t -> t.getNestingKind() == NestingKind.TOP_LEVEL)
                                .filter(t -> !t.getSimpleName().toString().endsWith("Gen"))
                                .sorted(Comparator.comparing(t -> t.getQualifiedName().toString()))
                                .toList();
                        for (TypeElement t : types) {
                            String pkg = ((PackageElement) t.getEnclosingElement()).getQualifiedName().toString();
                            String name = t.getSimpleName() + "Gen";
                            String text = greeting + " from " + t.getSimpleName() + " by gen " + VERSION;
                            try {
                                try (Writer w = processingEnv.getFiler().createSourceFile((pkg.isEmpty() ? "" : pkg + ".") + name, t)
                                        .openWriter()) {
                                    w.write((pkg.isEmpty() ? "" : "package " + pkg + ";\\n\\n")
                                            + "public final class " + name + " {\\n"
                                            + "    private " + name + "() {}\\n\\n"
                                            + "    public static String describe() {\\n"
                                            + "        return \\"" + text + "\\";\\n"
                                            + "    }\\n"
                                            + "}\\n");
                                }
                                try (Writer w = processingEnv.getFiler().createResource(StandardLocation.CLASS_OUTPUT, "",
                                        "META-INF/gen/" + t.getQualifiedName() + ".txt", t).openWriter()) {
                                    w.write(text + "\\n");
                                }
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                        return false;
                    }
                }
                """.formatted(version);
    }

    private static byte[] build(String version) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        SortedMap<String, byte[]> entries = new TreeMap<>();
        try (StandardJavaFileManager standard = javac.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            JavaFileManager memory = new ForwardingJavaFileManager<>(standard) {
                @Override
                public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                        FileObject sibling) {
                    String entry = className.replace('.', '/') + kind.extension;
                    return new SimpleJavaFileObject(URI.create("memory:///" + entry), kind) {
                        @Override
                        public OutputStream openOutputStream() {
                            return new ByteArrayOutputStream() {
                                @Override
                                public void close() {
                                    entries.put(entry, toByteArray());
                                }
                            };
                        }
                    };
                }
            };
            JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///fixture/gen/GenProcessor.java"),
                    JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return source(version);
                }
            };
            Boolean ok = javac.getTask(null, memory, diagnostics, List.of("--release", "25", "-proc:none"), null, List.of(file))
                    .call();
            if (!Boolean.TRUE.equals(ok)) {
                throw new IllegalStateException("cannot compile the test processor: " + diagnostics.getDiagnostics());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        entries.put("META-INF/services/javax.annotation.processing.Processor",
                "fixture.gen.GenProcessor\n".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry z = new ZipEntry(e.getKey());
                z.setTimeLocal(TIME);
                zip.putNextEntry(z);
                zip.write(e.getValue());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }
}
