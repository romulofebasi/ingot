package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.IngotException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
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
 * {@code PATH} ({@code java.exe} on Windows); it must be a JDK, since it compiles.
 *
 * <p>The command line of the JVM holds no argument of the command:
 * {@code java -Dingot.delegated.args=<file> -cp <lib>/* Main}. The arguments, which may hold
 * spaces, quotes or characters outside the Windows code page, travel in that file, so no
 * platform's command-line quoting can change them and nothing passes through a shell. A system
 * property, not an environment variable, names the file: nothing the delegated JVM starts (the
 * program of {@code ingot run}, a test JVM, git and its hooks) inherits it, so a child that runs
 * {@code ingot} never picks up the parent's command. The JVM deletes the file once it has read it.
 */
final class JvmDelegate {
    private static final String BUILD_JAR = "ingot-build-";

    /** The system property that names the arguments file of a delegated JVM; set only in that JVM. */
    static final String ARGS = "ingot.delegated.args";

    /** The prefix of an arguments file; {@link #delegatedArgs} reads no other file. */
    static final String ARGS_PREFIX = "ingot-args-";

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private final Map<String, String> env;
    private final boolean windows;
    private final boolean delegated;

    JvmDelegate(Map<String, String> env) {
        this(env, WINDOWS, System.getProperty(ARGS) != null);
    }

    /** @param delegated whether this process is itself a delegated JVM, which must never delegate again */
    JvmDelegate(Map<String, String> env, boolean windows, boolean delegated) {
        this.env = env;
        this.windows = windows;
        this.delegated = delegated;
    }

    /** Runs {@code ingot -C dir <args>} on the JVM and returns its exit code. */
    int run(Path dir, List<String> args) {
        if (delegated) {
            throw new IngotException("ingot " + args.getFirst() + " needs ingot-build, and this JVM does not have it on its class path");
        }
        Path binary = binary().orElse(null);
        Path lib = binary == null ? null : lib(binary.getParent()).orElse(null);
        if (lib == null) {
            throw new IngotException("ingot " + args.getFirst() + " compiles Java, so it runs on a JDK with the JVM jars of Ingot, and"
                    + " none were found next to " + (binary == null ? "this binary" : binary) + " (lib/ or ../lib/ingot). Install"
                    + " Ingot from a release archive, which ships them, or use the JVM distribution (docs/standalone.md#requirements)");
        }
        Path java = java(env, windows);
        List<String> delegated = new ArrayList<>(List.of("-C", dir.toString()));
        delegated.addAll(args);
        Path argsFile;
        try {
            argsFile = Files.createTempFile(ARGS_PREFIX, ".bin");
            Files.write(argsFile, encode(delegated));
        } catch (IOException e) {
            throw new IngotException("cannot write the arguments of the JVM: " + e.getMessage(), e);
        }
        ProcessBuilder pb = command(java, lib, argsFile).inheritIO();
        try {
            Process p = pb.start();
            // A parent that is stopped (Ctrl-C, a SIGTERM; the native image installs the signal
            // handlers, --install-exit-handlers) takes the JVM and what it started with it.
            Thread stop = new Thread(() -> {
                stop(p.toHandle(), STOP_GRACE_MILLIS);
                deleteQuietly(argsFile);
            });
            Runtime.getRuntime().addShutdownHook(stop);
            try {
                return p.waitFor();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(stop);
                } catch (IllegalStateException e) {
                    // Already shutting down: the hook runs anyway.
                }
            }
        } catch (IOException e) {
            throw new IngotException("cannot start " + java + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted", e);
        } finally {
            deleteQuietly(argsFile);
        }
    }

    /**
     * The delegated JVM: {@code java -Dingot.delegated.args=<file> -cp <lib>/* Main}, with the
     * environment of this process. Nothing Ingot-specific goes into the environment, so nothing
     * leaks into the processes that JVM starts.
     */
    static ProcessBuilder command(Path java, Path lib, Path argsFile) {
        return new ProcessBuilder(java.toString(), "-D" + ARGS + "=" + argsFile, "-cp",
                wildcardClassPath(lib.toString(), File.separatorChar), Main.class.getName());
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // A temporary file; the system cleans it up.
        }
    }

    /**
     * The class path {@code <lib>/*}, which the {@code java} launcher expands to every jar in
     * {@code lib}. Built as a string: {@code *} is not a file name on Windows, so it never goes
     * through {@link Path}, which refuses it there.
     */
    static String wildcardClassPath(String lib, char separator) {
        return lib.endsWith(String.valueOf(separator)) ? lib + "*" : lib + separator + "*";
    }

    /** How long a stopped JVM gets to run its own shutdown hooks before it is killed. */
    private static final long STOP_GRACE_MILLIS = 2_000;

    /**
     * Ends {@code process} and every process it started, so that nothing it started (a test
     * JVM, the program of {@code ingot run}) outlives it on any system. The process first gets
     * {@code graceMillis} to end by itself after a normal termination request; then it and the
     * processes it had started are killed. The descendants are listed before anything ends,
     * because a process whose parent has ended is no longer found under it. Windows has no
     * process group that a signal would reach, hence the explicit walk.
     */
    static void stop(ProcessHandle process, long graceMillis) {
        List<ProcessHandle> started = new ArrayList<>(process.descendants().toList());
        process.destroy();
        try {
            process.onExit().get(graceMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
            // Still running: killed below.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        process.destroyForcibly();
        started.forEach(ProcessHandle::destroyForcibly);
    }

    /**
     * The arguments of a delegated JVM, read from the file that {@code argsFile} (the value of
     * the {@link #ARGS} property) names, or {@code null} when it names none. Only an
     * {@code ingot-args-*} file directly in {@code tmpDir} and owned by {@code user} is read, and
     * it is deleted right after, so it cannot be read twice.
     */
    static String[] delegatedArgs(String argsFile, Path tmpDir, String user) {
        if (argsFile == null || argsFile.isEmpty()) {
            return null;
        }
        Path file;
        try {
            file = Path.of(argsFile);
        } catch (InvalidPathException e) {
            throw new IngotException("not an arguments file of Ingot: " + argsFile, e);
        }
        try {
            Path real = file.toRealPath();
            if (!real.getFileName().toString().startsWith(ARGS_PREFIX) || !real.getParent().equals(tmpDir.toRealPath())
                    || !Files.isRegularFile(real)) {
                throw new IngotException("not an arguments file of Ingot: " + argsFile);
            }
            // A shared temporary directory (/tmp) holds other users' files. Windows has no shared
            // one (%TEMP% is in the user's profile), and a file an elevated administrator creates
            // belongs to BUILTIN\Administrators there, so the owner is checked on POSIX only.
            boolean posix = real.getFileSystem().supportedFileAttributeViews().contains("posix");
            if (posix && !ownedBy(Files.getOwner(real).getName(), user)) {
                throw new IngotException("the arguments file " + argsFile + " belongs to another user");
            }
            byte[] bytes = Files.readAllBytes(real);
            Files.delete(real);
            return decode(bytes).toArray(String[]::new);
        } catch (IOException e) {
            throw new IngotException("cannot read the arguments of this JVM from " + argsFile + ": " + e.getMessage(), e);
        }
    }

    /** Whether a POSIX file owner is {@code user}; names are case-sensitive there. */
    static boolean ownedBy(String owner, String user) {
        return owner.equals(user);
    }

    /** UTF-8, each argument followed by a NUL, which no argument of any operating system can hold. */
    static byte[] encode(List<String> args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String a : args) {
            if (a.indexOf('\0') >= 0) {
                throw new IngotException("an argument holds a NUL character");
            }
            out.writeBytes(a.getBytes(StandardCharsets.UTF_8));
            out.write(0);
        }
        return out.toByteArray();
    }

    static List<String> decode(byte[] bytes) {
        List<String> args = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                args.add(new String(bytes, start, i - start, StandardCharsets.UTF_8));
                start = i + 1;
            }
        }
        if (start != bytes.length) {
            throw new IngotException("the arguments file is truncated");
        }
        return args;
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

    /**
     * {@code JAVA_HOME/bin/java}, or the first {@code java} on {@code PATH}; {@code java.exe} on
     * Windows, where variable names are case-insensitive ({@code Path} is the usual spelling)
     * and a {@code PATH} entry may be quoted.
     */
    static Path java(Map<String, String> env, boolean windows) {
        String name = windows ? "java.exe" : "java";
        String home = variable(env, "JAVA_HOME", windows);
        if (home != null && !home.isBlank()) {
            Path java = executable(unquote(home, windows), "bin", name);
            if (java != null) {
                return java;
            }
        }
        String path = variable(env, "PATH", windows);
        for (String d : (path == null ? "" : path).split(windows ? ";" : ":")) {
            if (!d.isBlank()) {
                Path java = executable(unquote(d, windows), "", name);
                if (java != null) {
                    return java;
                }
            }
        }
        throw new IngotException("ingot build compiles with javac: set JAVA_HOME to a JDK " + br.com.febasi.ingot.manifest.PackageInfo.DEFAULT_JAVA
                + " or newer, or put its bin directory on PATH");
    }

    /** {@code dir/sub/name} when {@code dir} is absolute and that is an executable file, otherwise {@code null}. */
    private static Path executable(String dir, String sub, String name) {
        try {
            Path d = Path.of(dir);
            Path java = d.resolve(sub).resolve(name);
            return d.isAbsolute() && Files.isRegularFile(java) && Files.isExecutable(java) ? java : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** {@code name} from {@code env}, ignoring case on Windows. */
    static String variable(Map<String, String> env, String name, boolean windows) {
        String value = env.get(name);
        if (value != null || !windows) {
            return value;
        }
        for (Map.Entry<String, String> e : env.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String unquote(String entry, boolean windows) {
        String s = entry.strip();
        return windows && s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }
}
