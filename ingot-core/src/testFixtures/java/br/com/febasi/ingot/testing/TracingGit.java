package br.com.febasi.ingot.testing;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A {@code git} that sleeps a random time before the network subcommands ({@code ls-remote}
 * and {@code fetch}), as a slow and jittery host would, and logs when every git process
 * starts and ends. Tests use it to shuffle the scheduling of parallel work and to count how
 * many git processes ran at once.
 *
 * <p>The start line is written after the process started and the end line before it exits,
 * so the logged intervals lie inside the real ones and the measured overlap never exceeds
 * the real overlap.
 */
public final class TracingGit {
    private final Path script;
    private final Path log;

    private TracingGit(Path script, Path log) {
        this.script = script;
        this.log = log;
    }

    /**
     * Writes the wrapper and its log into {@code dir}. Each network subcommand first sleeps a
     * random time below {@code maxDelayMillis}, seeded by its process id.
     */
    public static TracingGit create(Path dir, int maxDelayMillis) {
        try {
            Files.createDirectories(dir);
            Path log = dir.resolve("git-trace.log");
            Path script = dir.resolve("tracing-git");
            Files.writeString(log, "");
            String text = "#!/bin/sh\n"
                    + "printf '+ %s\\n' \"$1\" >> '" + Shell.path(log) + "'\n"
                    + "case \"$1\" in ls-remote|fetch)\n"
                    + "  sleep $(awk -v s=$$ 'BEGIN { srand(s); printf \"%.3f\", rand() * " + maxDelayMillis + " / 1000 }');;\n"
                    + "esac\n"
                    + "git \"$@\"\n"
                    + "code=$?\n"
                    + "printf -- '- %s\\n' \"$1\" >> '" + Shell.path(log) + "'\n"
                    + "exit $code\n";
            Files.writeString(script, text, StandardCharsets.UTF_8);
            if (!script.toFile().setExecutable(true)) {
                throw new IOException("cannot make " + script + " executable");
            }
            return new TracingGit(script, log);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public GitRunner runner() {
        return Shell.runner(script);
    }

    /** The largest number of git processes that ran at the same time since the last reset. */
    public int maxConcurrent() {
        return maxConcurrent(subcommand -> true);
    }

    /**
     * The largest number of git processes whose subcommand {@code counted} accepts that ran at
     * the same time since the last reset.
     */
    public int maxConcurrent(java.util.function.Predicate<String> counted) {
        int running = 0;
        int max = 0;
        for (String line : lines()) {
            if (line.length() < 2 || !counted.test(line.substring(2))) {
                continue;
            }
            running += line.startsWith("+ ") ? 1 : line.startsWith("- ") ? -1 : 0;
            max = Math.max(max, running);
        }
        return max;
    }

    /** How many git processes started since the last reset. */
    public long started() {
        return lines().stream().filter(l -> l.startsWith("+ ")).count();
    }

    public void reset() {
        try {
            Files.writeString(log, "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<String> lines() {
        try {
            return Files.readAllLines(log, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
