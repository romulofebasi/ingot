package br.com.febasi.ingot.cli.adopt;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * What {@code ingot doctor} reads about the machine, without starting a process: the operating
 * system, the environment, and the type and free space of a file system. Tests replace it.
 *
 * @param os the operating system name, as {@code os.name}
 * @param env the environment ({@code PATH}, {@code JAVA_HOME}, {@code INGOT_STORE_LINK})
 * @param fileSystem the type of the file system that holds an existing path, or an empty string
 * @param usableSpace the bytes available on the file system of an existing path, or -1
 */
public record Machine(String os, Map<String, String> env, Function<Path, String> fileSystem, ToLongFunction<Path> usableSpace) {
    /** This machine, with the environment the command runs with. */
    public static Machine system(Map<String, String> env) {
        return new Machine(System.getProperty("os.name", ""), env, Machine::type, Machine::usable);
    }

    boolean windows() {
        return os.toLowerCase(Locale.ROOT).startsWith("windows");
    }

    boolean mac() {
        return os.toLowerCase(Locale.ROOT).startsWith("mac");
    }

    /** The first executable file named {@code name} on {@code PATH} ({@code name.exe} on Windows). */
    Optional<Path> which(String name) {
        String file = windows() ? name + ".exe" : name;
        String path = env.getOrDefault("PATH", env.getOrDefault("Path", ""));
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isEmpty()) {
                continue;
            }
            try {
                Path candidate = Path.of(dir, file);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return Optional.of(candidate);
                }
            } catch (InvalidPathException e) {
                // Not a directory name on this system: skip it, as a shell would.
            }
        }
        return Optional.empty();
    }

    private static String type(Path p) {
        try {
            return Files.getFileStore(p).type();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static long usable(Path p) {
        try {
            return Files.getFileStore(p).getUsableSpace();
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }
}
