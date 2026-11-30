package br.com.febasi.ingot.bench.scenario;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs the installed {@code ingot} command as a user would, in a fresh JVM, and measures it.
 * Peak RSS comes from {@code /usr/bin/time} ({@code -l} on macOS, {@code -v} with GNU time
 * on Linux) when it is available; otherwise it is not reported.
 */
final class IngotProcess {
    /** One measured invocation. {@code peakRssBytes} is -1 when unknown. */
    record Run(long wallNanos, long peakRssBytes, String stdout, String stderr) {}

    private enum RssTool {
        BSD_TIME(List.of("/usr/bin/time", "-l"), Pattern.compile("(\\d+)\\s+maximum resident set size"), 1),
        GNU_TIME(List.of("/usr/bin/time", "-v"), Pattern.compile("Maximum resident set size \\(kbytes\\): (\\d+)"), 1024),
        NONE(List.of(), null, 0);

        final List<String> prefix;
        final Pattern pattern;
        final long unit;

        RssTool(List<String> prefix, Pattern pattern, long unit) {
            this.prefix = prefix;
            this.pattern = pattern;
            this.unit = unit;
        }

        long parse(String stderr) {
            if (pattern == null) {
                return -1;
            }
            Matcher m = pattern.matcher(stderr);
            return m.find() ? Long.parseLong(m.group(1)) * unit : -1;
        }
    }

    private final Path executable;
    private final Path javaHome;
    private final RssTool rss;

    IngotProcess(Path executable, Path javaHome) {
        this.executable = executable;
        this.javaHome = javaHome;
        this.rss = detect();
    }

    /** How peak RSS is measured, for the environment metadata. */
    String rssMethod() {
        return switch (rss) {
            case BSD_TIME -> "/usr/bin/time -l (ru_maxrss of the ingot process tree)";
            case GNU_TIME -> "/usr/bin/time -v (ru_maxrss of the ingot process tree)";
            case NONE -> "unavailable";
        };
    }

    private static RssTool detect() {
        if (!Files.isExecutable(Path.of("/usr/bin/time"))) {
            return RssTool.NONE;
        }
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        RssTool candidate = os.contains("mac") || os.contains("bsd") ? RssTool.BSD_TIME : RssTool.GNU_TIME;
        try {
            List<String> cmd = new ArrayList<>(candidate.prefix);
            cmd.add("true");
            Process p = new ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return p.waitFor() == 0 && candidate.parse(err) > 0 ? candidate : RssTool.NONE;
        } catch (IOException e) {
            return RssTool.NONE;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RssTool.NONE;
        }
    }

    /** Runs {@code ingot args} in {@code project}; fails when ingot exits with an error. */
    Run run(Path project, Path home, Path gitConfig, String... args) {
        List<String> cmd = new ArrayList<>(rss.prefix);
        cmd.add(executable.toString());
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(project.toFile());
        Map<String, String> env = pb.environment();
        env.put("INGOT_HOME", home.toString());
        env.put("JAVA_HOME", javaHome.toString());
        env.put("GIT_CONFIG_GLOBAL", gitConfig.toString());
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.remove("JAVA_OPTS");
        env.remove("INGOT_OPTS");
        env.remove("JAVA_TOOL_OPTIONS");
        try {
            long start = System.nanoTime();
            Process p = pb.start();
            p.getOutputStream().close();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Thread errReader = Thread.ofVirtual().start(() -> drain(p.getErrorStream(), err));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            drain(p.getInputStream(), out);
            int code = p.waitFor();
            long wall = System.nanoTime() - start;
            errReader.join();
            String stderr = err.toString(StandardCharsets.UTF_8);
            String stdout = out.toString(StandardCharsets.UTF_8);
            if (code != 0) {
                throw new IllegalStateException("ingot " + String.join(" ", args) + " failed with exit code " + code + " in "
                        + project + "\n" + stdout + stderr);
            }
            return new Run(wall, rss.parse(stderr), stdout, stderr);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void drain(InputStream in, ByteArrayOutputStream sink) {
        try (in) {
            in.transferTo(sink);
        } catch (IOException ignored) {
            // The process ended; what was read is all there is.
        }
    }
}
