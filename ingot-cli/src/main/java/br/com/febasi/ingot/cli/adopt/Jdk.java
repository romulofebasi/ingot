package br.com.febasi.ingot.cli.adopt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A JDK found the way a build finds it, {@code JAVA_HOME} first and then {@code PATH}, and its
 * feature release read from its {@code release} file without starting it.
 *
 * @param home the JDK directory
 * @param major the feature release ({@code 25}), or -1 when the {@code release} file does not say
 * @param origin {@code JAVA_HOME} or {@code PATH}
 */
record Jdk(Path home, int major, String origin) {
    private static final Pattern VERSION = Pattern.compile("(?m)^JAVA_VERSION=\"?([0-9][^\"\\s]*)\"?\\s*$");

    /**
     * The JDK whose {@code bin/tool} a build would run: {@code JAVA_HOME} when it is set, the
     * first {@code tool} on {@code PATH} otherwise.
     */
    static Optional<Jdk> find(Machine machine, String tool) {
        String javaHome = machine.env().get("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            Path home = Path.of(javaHome);
            Path bin = home.resolve("bin").resolve(machine.windows() ? tool + ".exe" : tool);
            if (Files.isExecutable(bin)) {
                return Optional.of(new Jdk(home, major(home), "JAVA_HOME"));
            }
        }
        return machine.which(tool).map(p -> {
            Path real;
            try {
                real = p.toRealPath();
            } catch (IOException e) {
                real = p;
            }
            Path home = real.getParent() == null || real.getParent().getParent() == null ? real : real.getParent().getParent();
            if (machine.mac() && real.equals(Path.of("/usr/bin", tool))) {
                // The macOS shim runs the newest JDK installed where java_home looks, unless JAVA_HOME says otherwise.
                Optional<Jdk> newest = newest(List.of(Path.of("/Library/Java/JavaVirtualMachines"),
                        Path.of(System.getProperty("user.home", "/"), "Library/Java/JavaVirtualMachines")));
                if (newest.isPresent()) {
                    return newest.get();
                }
            }
            return new Jdk(home, major(home), "PATH");
        });
    }

    /** The JDK with the highest feature release among the bundles in {@code roots}, as {@code /usr/libexec/java_home} picks it. */
    private static Optional<Jdk> newest(List<Path> roots) {
        Jdk best = null;
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (DirectoryStream<Path> bundles = Files.newDirectoryStream(root)) {
                for (Path bundle : bundles) {
                    Path home = bundle.resolve("Contents/Home");
                    int major = major(home);
                    if (major > 0 && (best == null || major > best.major())) {
                        best = new Jdk(home, major, "PATH, through the macOS java shim");
                    }
                }
            } catch (IOException e) {
                // Unreadable: look in the next one.
            }
        }
        return Optional.ofNullable(best);
    }

    /** The feature release in {@code home/release}, or -1. */
    static int major(Path home) {
        try {
            Matcher m = VERSION.matcher(Files.readString(home.resolve("release"), StandardCharsets.UTF_8));
            if (!m.find()) {
                return -1;
            }
            String[] parts = m.group(1).split("[.+-]");
            int first = Integer.parseInt(parts[0]);
            return first == 1 && parts.length > 1 ? Integer.parseInt(parts[1]) : first;
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }
}
