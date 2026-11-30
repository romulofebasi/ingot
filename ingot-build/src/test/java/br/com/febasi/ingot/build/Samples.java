package br.com.febasi.ingot.build;

import br.com.febasi.ingot.maven.MavenRepositoryFixture;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;

/** Builders for sample projects: real jars for the in-process Maven repository, and JUnit published into it. */
final class Samples {
    /** The coordinate a sample's {@code [dev-dependencies]} uses to get JUnit Jupiter and the console launcher. */
    static final String JUNIT = "\"maven:test.junit:junit\" = \"1\"";

    private Samples() {}

    /** Compiles {@code sources} (class name to source) against {@code classpath} and returns a jar with {@code extra} files. */
    static byte[] jar(Path work, Map<String, String> sources, List<Path> classpath, Map<String, String> extra) {
        try {
            Path src = Files.createTempDirectory(Files.createDirectories(work), "src");
            Path classes = Files.createTempDirectory(work, "classes");
            List<String> args = new ArrayList<>(List.of("--release", "25", "-d", classes.toString()));
            if (!classpath.isEmpty()) {
                args.add("-cp");
                args.add(String.join(File.pathSeparator, classpath.stream().map(Path::toString).toList()));
            }
            for (Map.Entry<String, String> s : sources.entrySet()) {
                Path f = src.resolve(s.getKey().replace('.', '/') + ".java");
                Files.createDirectories(f.getParent());
                Files.writeString(f, s.getValue());
                args.add(f.toString());
            }
            if (!sources.isEmpty() && ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)) != 0) {
                throw new IllegalStateException("the sample jar does not compile: " + sources.keySet());
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (JarOutputStream jar = new JarOutputStream(bytes); Stream<Path> walk = Files.walk(classes)) {
                for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                    jar.putNextEntry(new JarEntry(classes.relativize(p).toString().replace('\\', '/')));
                    jar.write(Files.readAllBytes(p));
                    jar.closeEntry();
                }
                for (Map.Entry<String, String> e : extra.entrySet()) {
                    jar.putNextEntry(new JarEntry(e.getKey()));
                    jar.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                    jar.closeEntry();
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One public class {@code name} in its package, with {@code body}. */
    static String type(String name, String body) {
        int dot = name.lastIndexOf('.');
        return "package " + name.substring(0, dot) + ";\npublic class " + name.substring(dot + 1) + " {\n" + body + "\n}\n";
    }

    /**
     * Publishes the real JUnit jars of this build (system property {@code ingot.test.junit}) as
     * {@code test.junit:<file name>:1}, and {@code test.junit:junit:1}, which depends on all of them.
     */
    static void publishJunit(MavenRepositoryFixture repo, Path work) {
        String files = System.getProperty("ingot.test.junit");
        if (files == null || files.isBlank()) {
            throw new IllegalStateException("ingot.test.junit is not set; run the tests through Gradle");
        }
        MavenRepositoryFixture.Pom all = repo.artifact("test.junit", "junit", "1").jar(jar(work, Map.of(), List.of(), Map.of()));
        for (String f : files.split(File.pathSeparator)) {
            Path file = Path.of(f);
            String name = file.getFileName().toString().replaceAll("\\.jar$", "");
            try {
                repo.artifact("test.junit", name, "1").jar(Files.readAllBytes(file)).publish();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            all.dependsOn("test.junit", name, "1");
        }
        all.publish();
    }
}
