package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.parallel.Threads;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.source.GitUrl;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Runs the system {@code git} (ADR-0005). The developer's configuration, SSH agent and
 * credential helpers apply unchanged; Ingot never passes credentials itself. Prompts are
 * disabled so a missing credential fails instead of hanging a build. A runner is stateless
 * and safe to share between threads. Which executable runs is chosen once per process
 * (ING-57, {@link GitExecutable}).
 */
public final class GitRunner {
    /** Output of a finished git command. */
    public record Result(int exitCode, byte[] stdout, String stderr) {
        public String out() {
            return new String(stdout, StandardCharsets.UTF_8);
        }
    }

    /**
     * The git a runner starts and why it was chosen, for {@code ingot doctor} (ING-68).
     *
     * @param executable an absolute path, or {@code git} for the git on {@code PATH}
     * @param reason why it was chosen, for example {@code the git the shim runs} or {@code INGOT_GIT}
     */
    public record Executable(String executable, String reason) {}

    /** The command that starts git, or {@code null} for the executable {@link #choice} chooses. */
    private final List<String> executable;
    private final GitExecutable.Cache choice;
    /** Settings passed as {@code git -c} would ({@link #withConfig}); empty by default. */
    private final List<String> config;

    /** Runs the git of {@code PATH}, or on macOS the git its shim would run (docs/security.md#the-git-binary). */
    public GitRunner() {
        this(GitExecutable.SYSTEM);
    }

    /** Runs {@code executable}, a command name looked up on {@code PATH} or a path. */
    public GitRunner(String executable) {
        this(List.of(Objects.requireNonNull(executable, "executable")));
    }

    /**
     * Runs {@code command} followed by git's arguments: git started through a launcher, as tests
     * run a wrapper script with {@code sh} where a script cannot be started directly (Windows).
     */
    public GitRunner(List<String> command) {
        if (command.isEmpty()) {
            throw new IllegalArgumentException("no command");
        }
        this.executable = List.copyOf(command);
        this.choice = null;
        this.config = List.of();
    }

    /** Runs the git {@code choice} chooses; tests pass their own. */
    GitRunner(GitExecutable.Cache choice) {
        this.executable = null;
        this.choice = Objects.requireNonNull(choice, "choice");
        this.config = List.of();
    }

    /**
     * This runner with {@code settings} ({@code key=value}) passed to every git it starts and to
     * the processes git starts, as {@code git -c} would, after the inherited
     * {@code GIT_CONFIG_PARAMETERS}, so they win over the user's configuration files. The
     * pre-merge export uses it for {@code http.followRedirects=false} (ADR-0034). A setting must
     * not contain a quote and must not be secret.
     */
    public GitRunner withConfig(List<String> settings) {
        for (String s : settings) {
            if (s.indexOf('\'') >= 0 || s.indexOf('=') <= 0) {
                throw new IllegalArgumentException("a git setting is key=value without a quote: " + s);
            }
        }
        List<String> all = new ArrayList<>(config);
        all.addAll(settings);
        return new GitRunner(executable, choice, all);
    }

    private GitRunner(List<String> executable, GitExecutable.Cache choice, List<String> config) {
        this.executable = executable;
        this.choice = choice;
        this.config = List.copyOf(config);
    }

    /**
     * The git this runner starts, chosen as a command would choose it.
     *
     * @throws IngotException when {@code INGOT_GIT} names a git Ingot does not trust
     */
    public Executable executable() {
        if (executable != null) {
            return new Executable(String.join(" ", executable), "given to this runner");
        }
        GitExecutable.Choice c = choice.choice();
        return new Executable(c.executable(), c.reason());
    }

    /** Runs git in {@code dir} (or the current directory when {@code null}). */
    public Result run(Path dir, List<String> args) {
        return run(dir, args, null);
    }

    /** Runs git with {@code stdin} written from a separate thread, so large inputs cannot deadlock. */
    public Result run(Path dir, List<String> args, byte[] stdin) {
        return run(dir, args, stdin, null, false, null);
    }

    /**
     * Runs git with an environment of its own for a check that must not depend on any git
     * configuration or repository but the one in {@code environment} (ADR-0022, tag signatures):
     * every variable git reads ({@code GIT_*}) and {@code GNUPGHOME} are removed from the
     * inherited environment before {@code environment} is added, so neither the user's
     * configuration nor a variable such as {@code GIT_CONFIG_PARAMETERS} reaches it. Empty when
     * git has not finished within {@code timeout}: it was killed, with every process it started.
     * Git runs in {@code dir}, so {@code environment} may name files relative to it.
     */
    Optional<Result> runIsolated(Path dir, List<String> args, Map<String, String> environment, Duration timeout) {
        return Optional.ofNullable(run(dir, args, null, Objects.requireNonNull(environment, "environment"), true,
                Objects.requireNonNull(timeout, "timeout")));
    }

    /**
     * Runs git in {@code dir} with {@code environment} added to the inherited one, for a command
     * that must not hang, such as {@code ingot doctor --online}. Empty when git has not finished
     * within {@code timeout}: it was killed, with every process it started (ssh, remote helpers).
     */
    public Optional<Result> run(Path dir, List<String> args, Map<String, String> environment, Duration timeout) {
        return Optional.ofNullable(run(dir, args, null, Objects.requireNonNull(environment, "environment"), false,
                Objects.requireNonNull(timeout, "timeout")));
    }

    /** Runs git; with {@code timeout}, {@code null} when it did not finish in time and was killed. */
    private Result run(Path dir, List<String> args, byte[] stdin, Map<String, String> environment, boolean isolated,
            Duration timeout) {
        Process p = launch(dir, args, environment, isolated);
        Thread writer = Threads.start(() -> {
            try (OutputStream in = p.getOutputStream()) {
                if (stdin != null) {
                    in.write(stdin);
                }
            } catch (IOException ignored) {
                // git exited early; its exit code and stderr report why.
            }
        });
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread errReader = Threads.start(() -> drain(p.getErrorStream(), err));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread outReader = Threads.start(() -> drain(p.getInputStream(), out));
        try {
            // Waiting here rather than reading here keeps the caller interruptible.
            if (timeout != null && !p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                kill(p);
                outReader.join();
                writer.join();
                errReader.join();
                return null;
            }
            int code = p.waitFor();
            outReader.join();
            writer.join();
            errReader.join();
            return new Result(code, out.toByteArray(), err.toString(StandardCharsets.UTF_8).strip());
        } catch (InterruptedException e) {
            // Cancelled (a parallel batch was closed): kill git and the helpers it started
            // (remote helpers, ssh), so no process outlives the command.
            kill(p);
            Thread.currentThread().interrupt();
            throw new IngotException(GitUrl.redact("interrupted while running git " + String.join(" ", args)), e);
        }
    }

    /** Kills {@code p} and every process it started, and waits until they are gone. */
    private static void kill(Process p) {
        List<ProcessHandle> started = new ArrayList<>(p.descendants().toList());
        started.add(p.toHandle());
        started.forEach(ProcessHandle::destroyForcibly);
        started.forEach(h -> h.onExit().join());
    }

    /**
     * Starts git in {@code dir} and leaves its pipes to the caller, for a process that answers
     * many requests ({@link CatFile}). The caller closes it on every path.
     */
    Process start(Path dir, List<String> args) {
        return launch(dir, args, null, false);
    }

    private Process launch(Path dir, List<String> args, Map<String, String> environment, boolean isolated) {
        if (executable != null) {
            try {
                return start(executable, dir, args, environment, isolated, config);
            } catch (IOException e) {
                throw new IngotException("cannot run git (" + e.getMessage() + "). Ingot needs git 2.30 or newer on the PATH.", e);
            }
        }
        String git = choice.get();
        try {
            try {
                return start(List.of(git), dir, args, environment, isolated, config);
            } catch (IOException e) {
                // A chosen git may be gone since it was chosen (Xcode updated under a Gradle daemon).
                String instead = choice.failed(git);
                if (instead == null) {
                    throw e;
                }
                return start(List.of(instead), dir, args, environment, isolated, config);
            }
        } catch (IOException e) {
            throw new IngotException("cannot run git (" + e.getMessage() + "). Ingot needs git 2.30 or newer on the PATH.", e);
        }
    }

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    /**
     * The value of {@code GIT_CONFIG_PARAMETERS} git runs with, given the inherited one, or
     * {@code null} to leave it as it is. On Windows git runs with {@code core.longpaths=true}
     * (ING-65, ADR-0028 decision 5): trees under {@code %USERPROFILE%\.ingot} can pass 260
     * characters, and without it Git for Windows refuses such paths. It is passed the way
     * {@code git -c} passes configuration to the processes git starts, in the form git 2.30 reads,
     * after what the environment already holds, so the arguments stay the same on every system.
     * Besides it, only the settings of {@link #withConfig} are passed, and none carries a secret.
     */
    static String configParameters(String inherited, boolean windows) {
        return configParameters(inherited, windows, List.of());
    }

    static String configParameters(String inherited, boolean windows, List<String> config) {
        List<String> mine = new ArrayList<>();
        if (windows) {
            mine.add("'core.longpaths=true'");
        }
        config.forEach(s -> mine.add("'" + s + "'"));
        if (mine.isEmpty()) {
            return null;
        }
        String added = String.join(" ", mine);
        return inherited == null || inherited.isBlank() ? added : inherited + " " + added;
    }

    private static Process start(List<String> git, Path dir, List<String> args, Map<String, String> environment, boolean isolated,
            List<String> config)
            throws IOException {
        List<String> command = new ArrayList<>(git);
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command);
        if (dir != null) {
            pb.directory(dir.toFile());
        }
        if (isolated) {
            pb.environment().keySet().removeIf(k -> k.startsWith("GIT_") || k.equals("GNUPGHOME"));
        }
        if (environment != null) {
            pb.environment().putAll(environment);
        }
        String parameters = configParameters(pb.environment().get("GIT_CONFIG_PARAMETERS"), WINDOWS, config);
        if (parameters != null) {
            pb.environment().put("GIT_CONFIG_PARAMETERS", parameters);
        }
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().put("LC_ALL", "C");
        pb.environment().put("GIT_ALLOW_PROTOCOL", allowedProtocols(pb.environment().get("GIT_ALLOW_PROTOCOL")));
        return pb.start();
    }

    /**
     * The transports git may use (ING-71, docs/security.md#git-urls): those of the URLs Ingot
     * accepts, plus {@code http} for a URL the user's own configuration rewrites
     * ({@code url.insteadOf}). git refuses every other one, {@code ext} and {@code fd} and any
     * remote helper among them, at the top level, in submodules and after a redirect. A list the
     * user already set only narrows it.
     */
    static String allowedProtocols(String inherited) {
        if (inherited == null || inherited.isBlank()) {
            return ALLOWED_PROTOCOLS;
        }
        List<String> mine = List.of(ALLOWED_PROTOCOLS.split(":"));
        List<String> both = java.util.Arrays.stream(inherited.split(":")).filter(mine::contains).distinct().toList();
        // Empty means nothing is allowed; a name no transport has keeps git from treating it as unset.
        return both.isEmpty() ? "none" : String.join(":", both);
    }

    private static final String ALLOWED_PROTOCOLS = "https:http:ssh:git:file";

    /** Runs git and fails with its stderr when the exit code is not zero. */
    public Result check(Path dir, List<String> args) {
        Result r = run(dir, args);
        if (r.exitCode() != 0) {
            throw new IngotException(GitUrl.redact("git " + String.join(" ", args) + " failed: " + r.stderr()));
        }
        return r;
    }

    private static void drain(InputStream in, ByteArrayOutputStream sink) {
        try (in) {
            in.transferTo(sink);
        } catch (IOException ignored) {
            // The process ended; whatever was read is all there is.
        }
    }
}
