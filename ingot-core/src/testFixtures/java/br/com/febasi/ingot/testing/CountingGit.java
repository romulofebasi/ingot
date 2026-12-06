package br.com.febasi.ingot.testing;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * A {@code git} that records the subcommand of every invocation and then runs the real git
 * from the PATH. Tests use it to prove which commands reach a remote.
 */
public final class CountingGit {
    /** Subcommands that talk to a remote repository. */
    public static final Set<String> NETWORK = Set.of("ls-remote", "fetch", "clone", "pull", "push");

    private final Path script;
    private final Path log;
    private final Path args;

    private CountingGit(Path script, Path log, Path args) {
        this.script = script;
        this.log = log;
        this.args = args;
    }

    /** Writes the wrapper script and its log into {@code dir}. */
    public static CountingGit create(Path dir) {
        return create(dir, List.of());
    }

    /**
     * Writes a wrapper that runs git with {@code -c <setting>} for each of {@code settings}, as a
     * user's git configuration would, for example {@code url.<fixture>.insteadOf=https://host/}.
     */
    public static CountingGit create(Path dir, List<String> settings) {
        StringBuilder options = new StringBuilder();
        for (String s : settings) {
            if (s.contains("'")) {
                throw new IllegalArgumentException("a quote in a git setting: " + s);
            }
            options.append(" -c '").append(s).append('\'');
        }
        try {
            Files.createDirectories(dir);
            Path log = dir.resolve("git-calls.log");
            Path args = dir.resolve("git-args.log");
            Path script = dir.resolve("counting-git");
            Files.writeString(log, "");
            Files.writeString(args, "");
            Files.writeString(script, "#!/bin/sh\nprintf '%s\\n' \"$1\" >> '" + Shell.path(log) + "'\nprintf '%s\\n' \"$*\" >> '" + args
                    + "'\nexec git" + options + " \"$@\"\n", StandardCharsets.UTF_8);
            if (!script.toFile().setExecutable(true)) {
                throw new IOException("cannot make " + script + " executable");
            }
            return new CountingGit(script, log, args);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public GitRunner runner() {
        return Shell.runner(script);
    }

    /** Every subcommand run since the last {@link #reset()}, in order. */
    public List<String> calls() {
        try {
            return Files.readAllLines(log, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The subcommands since the last reset that contacted a remote. */
    public List<String> networkCalls() {
        return calls().stream().filter(NETWORK::contains).toList();
    }

    /**
     * The subcommands since the last reset that contacted the repository at {@code url}: every
     * {@code ls-remote}, {@code fetch} or {@code clone} whose arguments name it.
     */
    public List<String> networkCalls(String url) {
        try {
            return Files.readAllLines(args, StandardCharsets.UTF_8).stream()
                    .filter(line -> NETWORK.contains(line.split(" ", 2)[0]))
                    .filter(line -> List.of(line.split(" ")).contains(url))
                    .map(line -> line.split(" ", 2)[0])
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void reset() {
        try {
            Files.writeString(args, "");
            Files.writeString(log, "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
