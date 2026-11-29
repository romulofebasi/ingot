package br.com.febasi.ingot.bench.scenario;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Where a result was measured: machine, JDK, git and the Ingot commit. */
final class Environment {
    private Environment() {}

    static Map<String, Object> describe(Path repo, Path javaHome, String ingotVersion, String rssMethod) {
        GitRunner git = new GitRunner();
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("timestamp", Instant.now().toString());
        env.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        env.put("arch", System.getProperty("os.arch"));
        env.put("cpu", cpu());
        env.put("cores", Runtime.getRuntime().availableProcessors());
        env.put("memoryBytes", memory());
        env.put("jdk", System.getProperty("java.vendor") + " " + System.getProperty("java.runtime.version"));
        env.put("javaHome", javaHome.toString());
        env.put("git", firstLine(git.run(null, List.of("--version"))));
        env.put("ingotVersion", ingotVersion);
        GitRunner.Result head = git.run(repo, List.of("rev-parse", "HEAD"));
        env.put("commit", head.exitCode() == 0 ? head.out().strip() : null);
        GitRunner.Result status = git.run(repo, List.of("status", "--porcelain", "--untracked-files=no"));
        env.put("dirty", status.exitCode() == 0 ? !status.out().isBlank() : null);
        env.put("peakRss", rssMethod);
        return env;
    }

    private static String cpu() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            String brand = command("sysctl", "-n", "machdep.cpu.brand_string");
            if (brand != null) {
                return brand;
            }
        }
        Path cpuinfo = Path.of("/proc/cpuinfo");
        if (Files.isReadable(cpuinfo)) {
            try {
                for (String line : Files.readAllLines(cpuinfo)) {
                    if (line.startsWith("model name")) {
                        return line.substring(line.indexOf(':') + 1).strip();
                    }
                }
            } catch (IOException ignored) {
                // Fall through to unknown.
            }
        }
        return "unknown";
    }

    private static Long memory() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getTotalMemorySize();
        }
        return null;
    }

    private static String firstLine(GitRunner.Result r) {
        return r.exitCode() == 0 ? r.out().strip().lines().findFirst().orElse("") : null;
    }

    private static String command(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return p.waitFor() == 0 && !out.isEmpty() ? out : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
