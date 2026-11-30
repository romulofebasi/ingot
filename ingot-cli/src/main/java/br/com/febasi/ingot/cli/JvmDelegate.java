package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Runs a standalone build command (ING-16) on a JVM for a binary that cannot: the native image
 * has no {@code javac} and does not contain ingot-build (docs/native-image.md). The release
 * archive ships the JVM jars in {@code lib/} next to the binary; an installation keeps them in
 * {@code ../lib/ingot} relative to it. The JDK is {@code JAVA_HOME}, or {@code java} on
 * {@code PATH}; it must be a JDK, since it compiles.
 */
final class JvmDelegate {
    private static final String BUILD_JAR = "ingot-build-";

    private final Map<String, String> env;

    JvmDelegate(Map<String, String> env) {
        this.env = env;
    }

    /** Runs {@code ingot -C dir <args>} on the JVM and returns its exit code. */
    int run(Path dir, List<String> args) {
        if ("1".equals(env.get(Main.DELEGATED))) {
            throw new IngotException("ingot " + args.getFirst() + " needs ingot-build, and this JVM does not have it on its class path");
        }
        Path binary = binary().orElse(null);
        Path lib = binary == null ? null : lib(binary.getParent()).orElse(null);
        if (lib == null) {
            throw new IngotException("ingot " + args.getFirst() + " compiles Java, so it runs on a JDK with the JVM jars of Ingot, and"
                    + " none were found next to " + (binary == null ? "this binary" : binary) + " (lib/ or ../lib/ingot). Install"
                    + " Ingot from a release archive, which ships them, or use the JVM distribution (docs/standalone.md#requirements)");
        }
        Path java = java();
        List<String> command = new ArrayList<>(List.of(java.toString(), "-cp", lib.resolve("*").toString(),
                Main.class.getName(), "-C", dir.toString()));
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command).inheritIO();
        pb.environment().put(Main.DELEGATED, "1");
        try {
            Process p = pb.start();
            return p.waitFor();
        } catch (IOException e) {
            throw new IngotException("cannot start " + java + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted", e);
        }
    }

    /** The real path of the running executable. */
    private static Optional<Path> binary() {
        try {
            Optional<String> command = ProcessHandle.current().info().command();
            return command.isEmpty() ? Optional.empty() : Optional.of(Path.of(command.get()).toRealPath());
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /** {@code dir/lib} or {@code dir/../lib/ingot}, whichever holds the ingot-build jar. */
    static Optional<Path> lib(Path dir) {
        for (Path candidate : List.of(dir.resolve("lib"), dir.resolve("../lib/ingot").normalize())) {
            if (!Files.isDirectory(candidate)) {
                continue;
            }
            try (DirectoryStream<Path> jars = Files.newDirectoryStream(candidate, BUILD_JAR + "*.jar")) {
                if (jars.iterator().hasNext()) {
                    return Optional.of(candidate);
                }
            } catch (IOException e) {
                // Not readable: try the next one.
            }
        }
        return Optional.empty();
    }

    /** {@code JAVA_HOME/bin/java}, or the first {@code java} on {@code PATH}. */
    private Path java() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        String name = windows ? "java.exe" : "java";
        String home = env.get("JAVA_HOME");
        if (home != null && !home.isBlank() && Files.isExecutable(Path.of(home, "bin", name))) {
            return Path.of(home, "bin", name);
        }
        String path = env.getOrDefault("PATH", "");
        for (String d : path.split(java.io.File.pathSeparator)) {
            if (!d.isEmpty() && Files.isExecutable(Path.of(d, name))) {
                return Path.of(d, name);
            }
        }
        throw new IngotException("ingot build compiles with javac: set JAVA_HOME to a JDK " + br.com.febasi.ingot.manifest.PackageInfo.DEFAULT_JAVA
                + " or newer, or put its bin directory on PATH");
    }
}
