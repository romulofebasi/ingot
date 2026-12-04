package br.com.febasi.ingot.intellij;

import br.com.febasi.ingot.intellij.cli.IngotLocator;
import br.com.febasi.ingot.intellij.cli.LspSession;
import br.com.febasi.ingot.intellij.settings.IngotSettings;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the {@code ingot} CLI for one project. The plugin never resolves on its own (ADR-0006):
 * every answer comes from this process, read as data.
 *
 * <ul>
 *   <li>Only the configured or discovered executable runs ({@link IngotLocator}), with a fixed
 *       argument list and no shell, in the project directory.</li>
 *   <li>Nothing runs in a project the user has not trusted.</li>
 *   <li>Every run has a timeout and follows the progress indicator: cancelling destroys the process.</li>
 *   <li>No credentials are passed; the process inherits the user's environment, so git uses the
 *       credentials it already has. The daily update hint is turned off, since there is no terminal.</li>
 * </ul>
 *
 * Callers run off the event dispatch thread.
 */
@Service(Service.Level.PROJECT)
public final class IngotCli {
    /** Output kept from a command; a larger output is cut and then fails to parse. */
    static final int MAX_OUTPUT = br.com.febasi.ingot.intellij.cli.Json.MAX_LENGTH;

    private final Project project;

    public IngotCli(Project project) {
        this.project = project;
    }

    /** What a command printed and how it ended. */
    public record Result(int exitCode, String stdout, String stderr) {
        public boolean ok() {
            return exitCode == 0;
        }

        /** The last non-blank line of stderr, which is where the CLI says what went wrong. */
        public String error() {
            String[] lines = stderr.strip().split("\r?\n");
            String last = lines.length == 0 ? "" : lines[lines.length - 1].strip();
            return last.isEmpty() ? "ingot exited with status " + exitCode : last;
        }
    }

    /** The {@code ingot} executable: the configured path when set, otherwise the first one found. */
    public static Optional<Path> locate(String configured) {
        IngotLocator locator = new IngotLocator(EnvironmentUtil::getValue, Path.of(System.getProperty("user.home")),
                System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows"));
        return locator.find(configured);
    }

    /** The executable to run, or a failure that says how to fix it. */
    public Path executable() throws IngotException {
        String configured = IngotSettings.getInstance().executable();
        return locate(configured).orElseThrow(() -> new IngotException(configured.isEmpty()
                ? "The ingot executable was not found on PATH, in $INGOT_INSTALL_DIR, ~/.local/bin or Homebrew. Install it or set its path in Settings, Tools, Ingot."
                : "The ingot executable set in Settings, Tools, Ingot is not an executable file"
                        + " (on Windows, an ingot.exe): " + configured));
    }

    /** Fails unless the user trusts the project: a manifest from an untrusted project must not start processes. */
    public void requireTrusted() throws IngotException {
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw new IngotException("Ingot runs no command in an untrusted project. Trust the project to use it.");
        }
    }

    /** The command line for {@code args}, run in {@code directory}. */
    public GeneralCommandLine commandLine(Path executable, Path directory, List<String> args) {
        return new GeneralCommandLine(executable.toString())
                .withParameters(args)
                .withWorkingDirectory(directory)
                .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
                .withEnvironment("INGOT_NO_UPDATE_HINTS", "1")
                .withCharset(StandardCharsets.UTF_8);
    }

    /**
     * Runs {@code ingot <args>} in {@code directory} and waits for it, at most the configured timeout.
     *
     * @param indicator cancels the run when cancelled; may be {@code null}
     * @throws ProcessCanceledException when the indicator was cancelled
     */
    public Result run(Path directory, List<String> args, ProgressIndicator indicator) throws IngotException {
        return run(directory, args, indicator, Duration.ofSeconds(IngotSettings.getInstance().timeoutSeconds()));
    }

    Result run(Path directory, List<String> args, ProgressIndicator indicator, Duration timeout) throws IngotException {
        requireTrusted();
        GeneralCommandLine cmd = commandLine(executable(), directory, args);
        ProcessOutput out;
        try {
            CapturingProcessHandler handler = new CapturingProcessHandler(cmd);
            int millis = (int) Math.min(Integer.MAX_VALUE, timeout.toMillis());
            out = indicator == null ? handler.runProcess(millis, true) : handler.runProcessWithProgressIndicator(indicator, millis, true);
        } catch (ExecutionException e) {
            throw new IngotException("Cannot start " + cmd.getExePath() + ": " + e.getMessage(), e);
        }
        if (out.isCancelled()) {
            throw new ProcessCanceledException();
        }
        if (out.isTimeout()) {
            throw new IngotException("ingot " + String.join(" ", args) + " did not finish within " + timeout.toSeconds() + " seconds and was stopped.");
        }
        String stdout = out.getStdout();
        if (stdout.length() > MAX_OUTPUT) {
            stdout = stdout.substring(0, MAX_OUTPUT);
        }
        return new Result(out.getExitCode(), stdout, out.getStderr());
    }

    /** A conversation with {@code ingot lsp}. */
    @FunctionalInterface
    public interface Conversation<T> {
        T run(LspSession session) throws IOException;
    }

    /**
     * Starts {@code ingot lsp} in {@code directory}, initializes it, runs {@code conversation} and
     * shuts the server down. The process is destroyed on timeout or cancellation.
     */
    public <T> T lsp(Path directory, ProgressIndicator indicator, Conversation<T> conversation) throws IngotException {
        return lsp(directory, indicator, Duration.ofSeconds(IngotSettings.getInstance().timeoutSeconds()), conversation);
    }

    <T> T lsp(Path directory, ProgressIndicator indicator, Duration timeout, Conversation<T> conversation) throws IngotException {
        requireTrusted();
        GeneralCommandLine cmd = commandLine(executable(), directory, List.of("lsp"));
        Process process;
        try {
            process = cmd.createProcess();
        } catch (ExecutionException e) {
            throw new IngotException("Cannot start " + cmd.getExePath() + ": " + e.getMessage(), e);
        }
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        AppExecutorUtil.getAppExecutorService().execute(() -> drain(process.getErrorStream(), stderr));
        AtomicBoolean timedOut = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        long deadline = System.nanoTime() + timeout.toNanos();
        ScheduledFuture<?> watchdog = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(() -> {
            if (indicator != null && indicator.isCanceled()) {
                cancelled.set(true);
                process.destroyForcibly();
            } else if (System.nanoTime() > deadline) {
                timedOut.set(true);
                process.destroyForcibly();
            }
        }, 50, 50, TimeUnit.MILLISECONDS);
        try {
            LspSession session = new LspSession(process.getInputStream(), process.getOutputStream());
            session.initialize();
            T result = conversation.run(session);
            session.shutdown();
            process.getOutputStream().close();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
            return result;
        } catch (IOException e) {
            if (cancelled.get()) {
                throw new ProcessCanceledException();
            }
            if (timedOut.get()) {
                throw new IngotException("ingot lsp did not answer within " + timeout.toSeconds() + " seconds and was stopped.");
            }
            String detail;
            synchronized (stderr) {
                detail = stderr.toString(StandardCharsets.UTF_8).strip();
            }
            throw new IngotException("ingot lsp failed: " + e.getMessage() + (detail.isEmpty() ? "" : "\n" + detail), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProcessCanceledException();
        } finally {
            watchdog.cancel(false);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static void drain(InputStream in, ByteArrayOutputStream sink) {
        byte[] buffer = new byte[8192];
        try (in) {
            int n;
            while ((n = in.read(buffer)) >= 0) {
                synchronized (sink) {
                    if (sink.size() < 64 * 1024) {
                        sink.write(buffer, 0, n);
                    }
                }
            }
        } catch (IOException e) {
            // The process ended; what was read is all there is.
        }
    }
}
