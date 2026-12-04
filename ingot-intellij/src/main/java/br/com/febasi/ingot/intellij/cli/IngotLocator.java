package br.com.febasi.ingot.intellij.cli;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Finds the {@code ingot} executable the plugin runs. In order: the path set in the settings
 * (used alone when set, so a wrong path is reported instead of silently replaced), every
 * directory of {@code PATH}, then the places the documented installers write to:
 * {@code $INGOT_INSTALL_DIR} and {@code ~/.local/bin} (scripts/install.sh) and the Homebrew
 * prefixes, or on Windows {@code %LOCALAPPDATA%\Programs\ingot} (scripts/install.ps1) and the
 * Scoop shims. A desktop launch on macOS does not see the shell's {@code PATH}, hence the
 * fallbacks. Only regular executable files named {@code ingot} are accepted, and on Windows
 * only {@code .exe} files: a {@code .bat} or {@code .cmd} runs through {@code cmd.exe}, which
 * would parse the arguments (paths among them) as a command line.
 */
public final class IngotLocator {
    private final Function<String, String> env;
    private final Path userHome;
    private final boolean windows;

    /**
     * @param env reads an environment variable ({@code PATH}, {@code INGOT_INSTALL_DIR}, and on
     *     Windows {@code LOCALAPPDATA} and {@code SCOOP})
     * @param userHome the user's home directory
     * @param windows whether executables carry a Windows extension
     */
    public IngotLocator(Function<String, String> env, Path userHome, boolean windows) {
        this.env = env;
        this.userHome = userHome;
        this.windows = windows;
    }

    /** The locator for this machine. */
    public static IngotLocator system() {
        return new IngotLocator(System::getenv, Path.of(System.getProperty("user.home")),
                System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows"));
    }

    /** The configured executable when {@code configured} is set, otherwise the first one found. */
    public Optional<Path> find(String configured) {
        if (configured != null && !configured.isBlank()) {
            Path p;
            try {
                p = Path.of(configured.trim());
            } catch (java.nio.file.InvalidPathException e) {
                return Optional.empty();
            }
            boolean allowed = !windows || String.valueOf(p.getFileName()).toLowerCase(java.util.Locale.ROOT).endsWith(".exe");
            return allowed && executable(p) ? Optional.of(p) : Optional.empty();
        }
        for (Path dir : directories()) {
            for (String name : names()) {
                Path candidate = dir.resolve(name);
                if (executable(candidate)) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    /** The directories searched when no path is configured, in order. */
    public List<Path> directories() {
        Set<Path> dirs = new LinkedHashSet<>();
        String path = env.apply("PATH");
        if (path != null) {
            for (String entry : path.split(File.pathSeparator)) {
                if (!entry.isBlank()) {
                    add(dirs, entry);
                }
            }
        }
        String installDir = env.apply("INGOT_INSTALL_DIR");
        if (installDir != null && !installDir.isBlank()) {
            add(dirs, installDir);
        }
        dirs.add(userHome.resolve(".local").resolve("bin"));
        if (windows) {
            String localAppData = env.apply("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                add(dirs, localAppData + File.separator + "Programs" + File.separator + "ingot");
            }
            String scoop = env.apply("SCOOP");
            if (scoop != null && !scoop.isBlank()) {
                add(dirs, scoop + File.separator + "shims");
            } else {
                dirs.add(userHome.resolve("scoop").resolve("shims"));
            }
        } else {
            dirs.add(Path.of("/opt/homebrew/bin"));
            dirs.add(Path.of("/usr/local/bin"));
            dirs.add(Path.of("/home/linuxbrew/.linuxbrew/bin"));
        }
        return new ArrayList<>(dirs);
    }

    private static void add(Set<Path> dirs, String entry) {
        try {
            Path p = Path.of(entry);
            // A relative PATH entry would depend on the IDE's working directory; skip it.
            if (p.isAbsolute()) {
                dirs.add(p);
            }
        } catch (java.nio.file.InvalidPathException e) {
            // Not a path on this system; nothing to search.
        }
    }

    private List<String> names() {
        return windows ? List.of("ingot.exe") : List.of("ingot");
    }

    private static boolean executable(Path p) {
        return Files.isRegularFile(p) && Files.isExecutable(p);
    }
}
