package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.manifest.DependencyKind;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/**
 * Writes the POMs the extension owns under {@code .ingot/maven}: one module per package, an
 * aggregator that lists them, and relocation POMs that point a provided artifact at the
 * package that replaces it. A package's own build files are never read: the module's base
 * directory is under {@code .ingot/maven}, and only its source roots point into the
 * read-only cache.
 */
final class SyntheticPoms {
    /** Coordinates of the aggregator POM that lists every package module. */
    static final String AGGREGATOR_GROUP = "ingot";
    static final String AGGREGATOR_ARTIFACT = "ingot-packages";
    static final String AGGREGATOR_VERSION = "0";

    private static final String HEADER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- Written by the Ingot Maven extension from ingot.lock. Do not edit: every build rewrites it. -->
            <project xmlns="http://maven.apache.org/POM/4.0.0"
                     xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                     xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
              <modelVersion>4.0.0</modelVersion>
            """;

    /**
     * The compiler plugin of every package module (ADR-0020), pinned so its
     * {@code annotationProcessorPaths} and {@code proc} mean the same on every Maven version.
     */
    static final String COMPILER_PLUGIN_VERSION = "3.13.0";

    /**
     * ING-89: the clean plugin of a package's module, the first version with {@code force}. On
     * Windows the resources plugin copies a tree's resources with their DOS read-only mark into
     * {@code target/classes}, and an older clean plugin (3.2.0 is Maven 3.9's default) fails to
     * delete them.
     */
    static final String CLEAN_PLUGIN_VERSION = "3.5.0";

    /** The clean plugin with {@code force}: it deletes read-only files, such as resources copied from a read-only tree. */
    private static final String CLEAN_PLUGIN = "      <plugin>\n"
            + "        <groupId>org.apache.maven.plugins</groupId>\n"
            + "        <artifactId>maven-clean-plugin</artifactId>\n"
            + "        <version>" + CLEAN_PLUGIN_VERSION + "</version>\n"
            + "        <configuration>\n"
            + "          <force>true</force>\n"
            + "        </configuration>\n"
            + "      </plugin>\n";

    private SyntheticPoms() {}

    /** Writes every module POM and the aggregator; returns the module POM of each package path. */
    static Map<String, Path> write(IngotReactor reactor) {
        Path dir = reactor.modulesDirectory();
        Map<String, String> names = reactor.moduleNames();
        Map<String, Path> poms = new java.util.LinkedHashMap<>();
        StringBuilder modules = new StringBuilder();
        for (IngotReactor.Package p : reactor.packages()) {
            Path pom = dir.resolve(names.get(p.path())).resolve("pom.xml");
            write(pom, module(reactor, p));
            poms.put(p.path(), pom);
            modules.append("    <module>").append(xml(names.get(p.path()))).append("</module>\n");
        }
        write(dir.resolve("pom.xml"), HEADER
                + coordinates(AGGREGATOR_GROUP, AGGREGATOR_ARTIFACT, AGGREGATOR_VERSION)
                + "  <packaging>pom</packaging>\n"
                + "  <name>Ingot packages</name>\n"
                + skipPublishing()
                + "  <modules>\n" + modules + "  </modules>\n"
                + "</project>\n");
        return poms;
    }

    private static String module(IngotReactor reactor, IngotReactor.Package p) {
        StringBuilder deps = new StringBuilder();
        for (String path : p.dependencies()) {
            IngotReactor.Package d = reactor.byPath(path).orElseThrow();
            deps.append(dependency(d.groupId(), d.artifactId(), d.version(), p.kindOf(path)));
        }
        for (String maven : p.maven()) {
            String[] f = maven.split(":", 3);
            String coordinate = f[0] + ":" + f[1];
            // An artifact a package of the build list provides is replaced by that package.
            var provider = reactor.providerOf(coordinate);
            if (provider.isPresent()) {
                IngotReactor.Package d = provider.get();
                deps.append(dependency(d.groupId(), d.artifactId(), d.version(), p.kindOf(maven)));
            } else {
                deps.append(dependency(f[0], f[1], f[2], p.kindOf(maven)));
            }
        }
        Path src = p.directory();
        return HEADER
                + coordinates(p.groupId(), p.artifactId(), p.version())
                + "  <packaging>jar</packaging>\n"
                + "  <name>" + xml(p.path()) + "</name>\n"
                + "  <description>" + xml(p.path() + " " + p.version() + " (" + abbreviate(p.commit())
                        + "), from git by Ingot") + "</description>\n"
                + "  <properties>\n"
                + "    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>\n"
                + "    <maven.compiler.release>" + xml(p.java()) + "</maven.compiler.release>\n"
                + "    <maven.install.skip>true</maven.install.skip>\n"
                + "    <maven.deploy.skip>true</maven.deploy.skip>\n"
                + "  </properties>\n"
                + (deps.isEmpty() ? "" : "  <dependencies>\n" + deps + "  </dependencies>\n")
                + "  <build>\n"
                + "    <sourceDirectory>" + xml(src.resolve("src/main/java").toString()) + "</sourceDirectory>\n"
                + "    <resources>\n"
                + "      <resource>\n"
                + "        <directory>" + xml(src.resolve("src/main/resources").toString()) + "</directory>\n"
                + "      </resource>\n"
                + "    </resources>\n"
                + processors(p)
                + "  </build>\n"
                + "</project>\n";
    }

    /**
     * ADR-0020: the declared processors as the compiler plugin's {@code annotationProcessorPaths},
     * which sets {@code -processorpath} so only they run, and each option as {@code -A}. Without
     * processors, {@code <proc>none</proc>}: no processor on the module's class path runs, whatever
     * the compiler plugin's or javac's default, or a {@code maven.compiler.proc} property, says.
     */
    private static String processors(IngotReactor.Package p) {
        if (p.processors().isEmpty()) {
            return "    <plugins>\n"
                    + "      <plugin>\n"
                    + "        <groupId>org.apache.maven.plugins</groupId>\n"
                    + "        <artifactId>maven-compiler-plugin</artifactId>\n"
                    + "        <version>" + COMPILER_PLUGIN_VERSION + "</version>\n"
                    + "        <configuration>\n"
                    + "          <proc>none</proc>\n"
                    + "        </configuration>\n"
                    + "      </plugin>\n"
                    + CLEAN_PLUGIN
                    + "    </plugins>\n";
        }
        StringBuilder paths = new StringBuilder();
        for (String gav : p.processors()) {
            String[] f = gav.split(":", 3);
            paths.append("            <path>\n")
                    .append("              <groupId>").append(xml(f[0])).append("</groupId>\n")
                    .append("              <artifactId>").append(xml(f[1])).append("</artifactId>\n")
                    .append("              <version>").append(xml(f[2])).append("</version>\n")
                    .append("            </path>\n");
        }
        StringBuilder args = new StringBuilder();
        for (String o : p.processorOptions()) {
            args.append("            <arg>").append(xml("-A" + o)).append("</arg>\n");
        }
        return "    <plugins>\n"
                + "      <plugin>\n"
                + "        <groupId>org.apache.maven.plugins</groupId>\n"
                + "        <artifactId>maven-compiler-plugin</artifactId>\n"
                + "        <version>" + COMPILER_PLUGIN_VERSION + "</version>\n"
                + "        <configuration>\n"
                + "          <annotationProcessorPaths>\n" + paths + "          </annotationProcessorPaths>\n"
                + (args.isEmpty() ? "" : "          <compilerArgs>\n" + args + "          </compilerArgs>\n")
                + "        </configuration>\n"
                + "      </plugin>\n"
                + CLEAN_PLUGIN
                + "    </plugins>\n";
    }

    /** A POM for {@code group:artifact:version} that relocates it to the module of {@code target}. */
    static Path relocation(IngotReactor reactor, String group, String artifact, String version, IngotReactor.Package target,
            String reason) {
        Path pom = reactor.modulesDirectory().resolve(".relocations").resolve(group).resolve(artifact).resolve(version)
                .resolve(artifact + "-" + version + ".pom");
        write(pom, HEADER
                + coordinates(group, artifact, version)
                + "  <distributionManagement>\n"
                + "    <relocation>\n"
                + "      <groupId>" + xml(target.groupId()) + "</groupId>\n"
                + "      <artifactId>" + xml(target.artifactId()) + "</artifactId>\n"
                + "      <version>" + xml(target.version()) + "</version>\n"
                + "      <message>" + xml(reason) + "</message>\n"
                + "    </relocation>\n"
                + "  </distributionManagement>\n"
                + "</project>\n");
        return pom;
    }

    private static String coordinates(String group, String artifact, String version) {
        return "  <groupId>" + xml(group) + "</groupId>\n"
                + "  <artifactId>" + xml(artifact) + "</artifactId>\n"
                + "  <version>" + xml(version) + "</version>\n";
    }

    /**
     * A dependency with the Maven scope of its kind (ADR-0017): {@code provided} and
     * {@code <optional>} are not inherited by consumers, {@code runtime} is inherited for
     * running only. A compile dependency keeps Maven's default scope, as before kinds existed.
     */
    private static String dependency(String group, String artifact, String version, DependencyKind kind) {
        String scope = switch (kind) {
            case COMPILE, OPTIONAL -> "";
            case COMPILE_ONLY -> "      <scope>provided</scope>\n";
            case RUNTIME_ONLY -> "      <scope>runtime</scope>\n";
        };
        return "    <dependency>\n"
                + "      <groupId>" + xml(group) + "</groupId>\n"
                + "      <artifactId>" + xml(artifact) + "</artifactId>\n"
                + "      <version>" + xml(version) + "</version>\n"
                + scope
                + (kind.optional() ? "      <optional>true</optional>\n" : "")
                + "    </dependency>\n";
    }

    private static String skipPublishing() {
        return "  <properties>\n"
                + "    <maven.install.skip>true</maven.install.skip>\n"
                + "    <maven.deploy.skip>true</maven.deploy.skip>\n"
                + "  </properties>\n";
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }

    static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Writes only when the content changed, through a temporary file, so readers never see half a POM. */
    private static void write(Path file, String content) {
        try {
            if (Files.isRegularFile(file) && Files.readString(file, StandardCharsets.UTF_8).equals(content)) {
                return;
            }
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), ".pom", ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("ingot: cannot write " + file + ": " + e.getMessage(), e);
        }
    }
}
