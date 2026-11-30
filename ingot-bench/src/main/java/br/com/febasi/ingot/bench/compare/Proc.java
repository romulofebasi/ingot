package br.com.febasi.ingot.bench.compare;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Runs a command with a clean, explicit environment and measures its wall clock. */
final class Proc {
    /** Variables that change how a JVM or a build tool starts; never inherited from the caller. */
    static final List<String> SCRUBBED = List.of("JAVA_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "MAVEN_OPTS", "MAVEN_ARGS",
            "GRADLE_OPTS", "GRADLE_USER_HOME", "INGOT_OPTS", "INGOT_HOME", "INGOT_JOBS", "M2_HOME", "MAVEN_HOME", "CLASSPATH");

    record Result(int exitCode, long wallNanos, String output) {}

    private Proc() {}

    /** Runs {@code cmd} in {@code dir}; {@code env} is added to the scrubbed environment. Fails on a non-zero exit. */
    static Result check(Path dir, Map<String, String> env, List<String> cmd) {
        Result r = run(dir, env, cmd);
        if (r.exitCode() != 0) {
            throw new IllegalStateException(String.join(" ", cmd) + " failed with exit code " + r.exitCode() + " in " + dir + "\n"
                    + r.output());
        }
        return r;
    }

    static Result run(Path dir, Map<String, String> env, List<String> cmd) {
        Path log;
        try {
            log = Files.createTempFile("ingot-compare", ".log");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        Map<String, String> e = pb.environment();
        SCRUBBED.forEach(e::remove);
        e.putAll(env);
        try {
            long start = System.nanoTime();
            Process p = pb.start();
            int code = p.waitFor();
            long wall = System.nanoTime() - start;
            String out = Files.readString(log, StandardCharsets.UTF_8);
            return new Result(code, wall, out);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        } finally {
            try {
                Files.deleteIfExists(log);
            } catch (IOException ignored) {
                // A temporary file; the OS cleans it up.
            }
        }
    }

    /**
     * Replaces {@code to} with a copy of {@code from}. On macOS {@code cp -c} clones the files
     * (APFS copy on write), so restoring a primed cache costs neither time nor disk.
     */
    static void copyTree(Path from, Path to) throws IOException {
        Fixture.delete(to);
        Files.createDirectories(to.getParent());
        boolean mac = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");
        List<String> cmd = new ArrayList<>(List.of("cp"));
        if (mac) {
            cmd.add("-c");
        }
        cmd.addAll(List.of("-R", from.toString(), to.toString()));
        Result r = run(to.getParent(), Map.of(), cmd);
        if (r.exitCode() != 0 && mac) {
            check(to.getParent(), Map.of(), List.of("cp", "-R", from.toString(), to.toString()));
        } else if (r.exitCode() != 0) {
            throw new IOException("cp failed: " + r.output());
        }
    }

    static void writeFiles(Path dir, Map<String, String> files) throws IOException {
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path p = dir.resolve(f.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.getValue(), StandardCharsets.UTF_8);
        }
    }
}
