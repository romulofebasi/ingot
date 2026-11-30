package br.com.febasi.ingot.bench.compare;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * The private libraries of the comparison suite, published both ways.
 *
 * <ul>
 *   <li>{@code lib-a} 1.0.0 depends on {@code lib-b} 1.0.0: the library a consumer adds, with
 *       one transitive dependency.
 *   <li>{@code lib-c}: the dependency the {@code add-one} scenario adds. It has many versions
 *       in the Maven repository so every Gradle run can add one that is not cached yet (the
 *       Gradle dependency cache cannot be reset per run without stopping the daemon).
 * </ul>
 *
 * <p>Maven side: jars compiled with {@code javac --release 25}, POMs and SHA-1 and MD5
 * checksums in a {@code maven2} layout, as {@code mvn deploy} writes them. Git side: one bare
 * repository per library with a {@code v1.0.0} tag, holding the sources, an {@code ingot.toml}
 * and Gradle build files (so {@code includeBuild} can build a checkout).
 */
public final class Fixture {
    public static final String GROUP = "com.example.bench";
    public static final String VERSION = "1.0.0";
    /** The host in package paths; a per-run git config rewrites it to the local server. */
    public static final String GIT_HOST = "git.bench.invalid";
    public static final String GIT_OWNER = "acme";
    public static final int JAVA_RELEASE = 25;

    /** A library: its name, the class it holds and the library it depends on, if any. */
    public record Library(String name, String pkg, String className, String body, String dependsOn) {
        public String path() {
            return GIT_HOST + "/" + GIT_OWNER + "/" + name;
        }

        /** The module coordinate Ingot gives the package (gradle-plugin.md, module coordinates). */
        public String ingotCoordinate() {
            return GIT_HOST + "." + GIT_OWNER + ":" + name;
        }
    }

    public static final Library LIB_B = new Library("lib-b", "com.example.bench.libb", "Names",
            "    public static String name() {\n        return \"lib-b\";\n    }\n", null);
    public static final Library LIB_A = new Library("lib-a", "com.example.bench.liba", "Greeter",
            "    public static String greet() {\n        return \"hello from lib-a and \" + com.example.bench.libb.Names.name();\n    }\n",
            "lib-b");
    public static final Library LIB_C = new Library("lib-c", "com.example.bench.libc", "Extra",
            "    public static int answer() {\n        return 42;\n    }\n", null);

    private Fixture() {}

    /** The version of {@code lib-c} for the {@code n}-th Gradle {@code add-one} run. */
    public static String libCVersion(int n) {
        return "1.0." + n;
    }

    /** Writes the Maven repository under {@code maven} and the bare git repositories under {@code git}. */
    public static void write(Path maven, Path git, int libCVersions, GitRunner runner) throws IOException {
        Path scratch = Files.createTempDirectory("ingot-compare-fixture");
        try {
            Path libB = jar(LIB_B, List.of(), scratch);
            jar(LIB_A, List.of(libB), scratch);
            jar(LIB_C, List.of(), scratch);
            publish(maven, LIB_B, VERSION, scratch.resolve("lib-b.jar"));
            publish(maven, LIB_A, VERSION, scratch.resolve("lib-a.jar"));
            for (int i = 0; i < libCVersions; i++) {
                publish(maven, LIB_C, libCVersion(i), scratch.resolve("lib-c.jar"));
            }
            for (Library lib : List.of(LIB_A, LIB_B, LIB_C)) {
                gitRepository(git.resolve(GIT_OWNER).resolve(lib.name() + ".git"), lib, scratch.resolve("work-" + lib.name()), runner);
            }
        } finally {
            delete(scratch);
        }
    }

    static String source(Library lib) {
        return "package " + lib.pkg() + ";\n\npublic final class " + lib.className() + " {\n    private " + lib.className()
                + "() {}\n\n" + lib.body() + "}\n";
    }

    private static String sourcePath(Library lib) {
        return "src/main/java/" + lib.pkg().replace('.', '/') + "/" + lib.className() + ".java";
    }

    /** Compiles {@code lib} with {@code --release 25} and writes {@code <name>.jar} in {@code dir}. */
    private static Path jar(Library lib, List<Path> classpath, Path dir) throws IOException {
        Path src = dir.resolve("src-" + lib.name()).resolve(sourcePath(lib));
        Files.createDirectories(src.getParent());
        Files.writeString(src, source(lib), StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(dir.resolve("classes-" + lib.name()));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("--release", Integer.toString(JAVA_RELEASE), "-d", classes.toString()));
        if (!classpath.isEmpty()) {
            args.add("-cp");
            args.add(String.join(java.io.File.pathSeparator, classpath.stream().map(Path::toString).toList()));
        }
        args.add(src.toString());
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        if (javac.run(null, null, err, args.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("javac failed for " + lib.name() + ": " + err);
        }
        Path jar = dir.resolve(lib.name() + ".jar");
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), mf); Stream<Path> walk = Files.walk(classes)) {
            for (Path f : walk.filter(Files::isRegularFile).sorted().toList()) {
                JarEntry e = new JarEntry(classes.relativize(f).toString().replace('\\', '/'));
                e.setTime(0);
                out.putNextEntry(e);
                out.write(Files.readAllBytes(f));
                out.closeEntry();
            }
        }
        return jar;
    }

    static String pom(Library lib, String version) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                """);
        sb.append("  <groupId>").append(GROUP).append("</groupId>\n  <artifactId>").append(lib.name())
                .append("</artifactId>\n  <version>").append(version).append("</version>\n");
        if (lib.dependsOn() != null) {
            sb.append("  <dependencies>\n    <dependency>\n      <groupId>").append(GROUP).append("</groupId>\n      <artifactId>")
                    .append(lib.dependsOn()).append("</artifactId>\n      <version>").append(VERSION)
                    .append("</version>\n    </dependency>\n  </dependencies>\n");
        }
        return sb.append("</project>\n").toString();
    }

    private static void publish(Path maven, Library lib, String version, Path jar) throws IOException {
        Path dir = maven.resolve(GROUP.replace('.', '/')).resolve(lib.name()).resolve(version);
        Files.createDirectories(dir);
        String base = lib.name() + "-" + version;
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(base + ".jar", Files.readAllBytes(jar));
        files.put(base + ".pom", pom(lib, version).getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            Files.write(dir.resolve(f.getKey()), f.getValue());
            Files.writeString(dir.resolve(f.getKey() + ".sha1"), digest("SHA-1", f.getValue()), StandardCharsets.US_ASCII);
            Files.writeString(dir.resolve(f.getKey() + ".md5"), digest("MD5", f.getValue()), StandardCharsets.US_ASCII);
        }
    }

    static String digest(String algorithm, byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The files of {@code lib}'s repository: sources, {@code ingot.toml} and Gradle build files. */
    static Map<String, String> repositoryFiles(Library lib) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(sourcePath(lib), source(lib));
        StringBuilder toml = new StringBuilder("[package]\nname = \"").append(lib.name()).append("\"\njava = \"")
                .append(JAVA_RELEASE).append("\"\n\n[dependencies]\n");
        StringBuilder gradle = new StringBuilder("plugins {\n    `java-library`\n}\n\ngroup = \"").append(GROUP)
                .append("\"\nversion = \"").append(VERSION).append("\"\n\ntasks.withType<JavaCompile>().configureEach {\n")
                .append("    options.release = ").append(JAVA_RELEASE).append("\n}\n");
        if (lib.dependsOn() != null) {
            toml.append("\"").append(GIT_HOST).append('/').append(GIT_OWNER).append('/').append(lib.dependsOn()).append("\" = \"")
                    .append(VERSION).append("\"\n");
            gradle.append("\ndependencies {\n    implementation(\"").append(GROUP).append(':').append(lib.dependsOn()).append(':')
                    .append(VERSION).append("\")\n}\n");
        }
        files.put("ingot.toml", toml.toString());
        files.put("settings.gradle.kts", "rootProject.name = \"" + lib.name() + "\"\n");
        files.put("build.gradle.kts", gradle.toString());
        return files;
    }

    private static void gitRepository(Path bare, Library lib, Path work, GitRunner git) throws IOException {
        Files.createDirectories(work);
        for (Map.Entry<String, String> f : repositoryFiles(lib).entrySet()) {
            Path p = work.resolve(f.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.getValue(), StandardCharsets.UTF_8);
        }
        git.check(work, List.of("init", "--quiet", "-b", "main"));
        git.check(work, List.of("add", "-A"));
        git.check(work, List.of("-c", "user.name=Bench", "-c", "user.email=bench@example.invalid", "-c", "commit.gpgsign=false",
                "commit", "--quiet", "-m", lib.name() + " " + VERSION));
        git.check(work, List.of("tag", "v" + VERSION));
        Files.createDirectories(bare.getParent());
        git.check(work, List.of("clone", "--quiet", "--bare", work.toString(), bare.toString()));
    }

    /**
     * Deletes {@code root} recursively. A process that is still exiting (a stopping Gradle
     * daemon) can create a file while the tree is deleted, so a non-empty directory is
     * retried a few times.
     */
    static void delete(Path root) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                deleteOnce(root);
                return;
            } catch (java.nio.file.DirectoryNotEmptyException | java.nio.file.NoSuchFileException e) {
                if (attempt == 5) {
                    throw e;
                }
                try {
                    Thread.sleep(200L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static void deleteOnce(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.sorted(java.util.Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(p);
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }
}
