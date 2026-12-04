package br.com.febasi.ingot.intellij;

import br.com.febasi.ingot.intellij.cli.IngotModel;
import br.com.febasi.ingot.intellij.cli.Json;
import br.com.febasi.ingot.intellij.cli.LspQueries;
import br.com.febasi.ingot.intellij.cli.LspQueries.LockProblem;
import br.com.febasi.ingot.intellij.cli.LspQueries.Tag;
import br.com.febasi.ingot.intellij.cli.OutdatedReport;
import br.com.febasi.ingot.intellij.cli.WhyReport;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.util.Alarm;
import com.intellij.util.messages.Topic;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * What the plugin knows about the project's Ingot graph, and the commands that refresh it.
 * Every answer comes from the CLI ({@link IngotCli}); this class only decides when to ask.
 *
 * <ul>
 *   <li><b>Refresh</b> (on open, on a change of {@code ingot.toml} or {@code ingot.lock}, and on
 *       request) asks {@code ingot lsp} for the lock problems of the manifest, offline. Only
 *       when the lock is current does it read the graph with {@code ingot model --no-fetch},
 *       which then answers from the lock and the cache: a stale lock would make the CLI resolve.
 *       The CLI still reads a host when the cache lacks a locked commit.</li>
 *   <li><b>Lock</b>, <b>check for updates</b> ({@code ingot outdated}) and listing tags contact
 *       the git hosts, and run only from a user action.</li>
 * </ul>
 */
@Service(Service.Level.PROJECT)
public final class IngotService implements Disposable {
    public static final String MANIFEST = "ingot.toml";
    public static final String LOCK = "ingot.lock";

    /** Published on the project's message bus, on the event dispatch thread, after the state changed. */
    public static final Topic<Listener> TOPIC = Topic.create("Ingot state", Listener.class);

    public interface Listener {
        void stateChanged(State state);
    }

    /**
     * What the tool window shows.
     *
     * @param model the graph, when the lock is current and {@code ingot model} succeeded
     * @param problems the lock problems {@code ingot lsp} reported
     * @param outdated the last {@code ingot outdated} report, until the next lock
     * @param error why the graph could not be read, or {@code null}
     * @param busy whether a refresh is running
     */
    public record State(IngotModel model, List<LockProblem> problems, OutdatedReport outdated, String error, boolean busy) {
        static final State EMPTY = new State(null, List.of(), null, null, false);

        State with(IngotModel m, List<LockProblem> p, String e) {
            return new State(m, p, outdated, e, false);
        }
    }

    private final Project project;
    private final AtomicReference<State> state = new AtomicReference<>(State.EMPTY);
    private final AtomicBoolean refreshing = new AtomicBoolean();
    /** Locks the plugin started and that have not finished; their manifest edits are not drift. */
    private final AtomicInteger locking = new AtomicInteger();
    /** Counts lock starts and ends, so a refresh that overlapped a lock does not notify. */
    private final AtomicLong lockEvents = new AtomicLong();
    private final AtomicBoolean pending = new AtomicBoolean();
    private volatile List<LockProblem> notified = List.of();
    private final Alarm refreshAlarm;

    public IngotService(Project project) {
        this.project = project;
        this.refreshAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this);
    }

    public static IngotService getInstance(Project project) {
        return project.getService(IngotService.class);
    }

    public State state() {
        return state.get();
    }

    /** The directory of the project's root {@code ingot.toml}, if it has one. */
    public Optional<Path> root() {
        String base = project.getBasePath();
        if (base == null) {
            return Optional.empty();
        }
        Path dir = Path.of(base);
        return Files.isRegularFile(dir.resolve(MANIFEST)) ? Optional.of(dir) : Optional.empty();
    }

    private IngotCli cli() {
        return project.getService(IngotCli.class);
    }

    // Synchronous steps, run on a background thread. Tests call them directly.

    /** The lock problems of the manifest in {@code dir}, from {@code ingot lsp}, without the network. */
    public List<LockProblem> lockProblems(Path dir, ProgressIndicator indicator) throws IngotException {
        Path manifest = dir.resolve(MANIFEST);
        String text;
        try {
            text = Files.readString(manifest, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("Cannot read " + manifest + ": " + e.getMessage(), e);
        }
        String uri = manifest.toUri().toString();
        return cli().lsp(dir, indicator, session -> LspQueries.lockProblems(session, uri, text));
    }

    /** {@code ingot model --no-fetch} in {@code dir}, parsed. */
    public IngotModel model(Path dir, ProgressIndicator indicator) throws IngotException {
        IngotCli.Result r = cli().run(dir, List.of("model", "--no-fetch"), indicator);
        if (!r.ok()) {
            throw new IngotException(r.error());
        }
        try {
            return IngotModel.parse(r.stdout());
        } catch (Json.JsonException e) {
            throw new IngotException("ingot model printed a document the plugin cannot read: " + e.getMessage(), e);
        }
    }

    /** {@code ingot why <path> --json} in {@code dir}, parsed. Offline. */
    public WhyReport why(Path dir, String path, ProgressIndicator indicator) throws IngotException {
        IngotCli.Result r = cli().run(dir, List.of("why", path, "--json"), indicator);
        try {
            return WhyReport.parse(r.stdout());
        } catch (Json.JsonException e) {
            throw new IngotException(r.ok() ? "ingot why printed a document the plugin cannot read: " + e.getMessage() : r.error(), e);
        }
    }

    /** {@code ingot outdated --format json} in {@code dir}, parsed. Reads every git host of the lock. */
    public OutdatedReport outdated(Path dir, ProgressIndicator indicator) throws IngotException {
        // Exit status 1 also means "a tag moved" or "a host could not be read"; the report says which.
        IngotCli.Result r = cli().run(dir, List.of("outdated", "--format", "json"), indicator);
        try {
            return OutdatedReport.parse(r.stdout());
        } catch (Json.JsonException e) {
            throw new IngotException(r.ok() ? "ingot outdated printed a document the plugin cannot read: " + e.getMessage() : r.error(), e);
        }
    }

    /** {@code ingot lock} in {@code dir}. Reads the git hosts when the cache cannot answer. */
    public void lock(Path dir, ProgressIndicator indicator) throws IngotException {
        IngotCli.Result r = cli().run(dir, List.of("lock"), indicator);
        if (!r.ok()) {
            throw new IngotException(r.error());
        }
    }

    /** The version tags of the git package {@code path}, from {@code ingot lsp}. Reads its git host. */
    public List<Tag> tags(Path dir, String path, ProgressIndicator indicator) throws IngotException {
        return cli().lsp(dir, indicator, session -> LspQueries.tags(session, path));
    }

    // Background tasks, started from the UI or from file events.

    /** A {@link #refresh()} a second from now, so a burst of file events (a pull, a lock) reads once. */
    public void scheduleRefresh() {
        refreshAlarm.cancelAllRequests();
        refreshAlarm.addRequest(this::refresh, 1000);
    }

    /**
     * Re-reads the lock problems and, when the lock is current, the graph. Requests that arrive
     * during a refresh run once after it. Does nothing in a project without {@code ingot.toml}
     * or one that is not trusted.
     */
    public void refresh() {
        Optional<Path> root = root();
        if (root.isEmpty()) {
            update(State.EMPTY);
            return;
        }
        try {
            cli().requireTrusted();
        } catch (IngotException e) {
            update(State.EMPTY.with(null, List.of(), e.getMessage()));
            return;
        }
        if (!refreshing.compareAndSet(false, true)) {
            pending.set(true);
            return;
        }
        update(s -> new State(s.model(), s.problems(), s.outdated(), s.error(), true));
        long lockEventsAtStart = lockEvents.get();
        new Task.Backgroundable(project, "Reading the Ingot graph", true) {
            @Override
            public void run(ProgressIndicator indicator) {
                Path dir = root.get();
                List<LockProblem> problems = List.of();
                try {
                    problems = lockProblems(dir, indicator);
                    boolean current = problems.stream().noneMatch(p -> LspQueries.LOCK_CODES.contains(p.code()));
                    IngotModel model = current ? model(dir, indicator) : null;
                    List<LockProblem> found = problems;
                    update(s -> s.with(model, found, null));
                } catch (IngotException e) {
                    List<LockProblem> found = problems;
                    update(s -> s.with(null, found, e.getMessage()));
                }
                // A lock the plugin started rewrites ingot.toml and ingot.lock; what this refresh saw
                // in between is not drift, and the refresh after the lock reports what remains.
                if (locking.get() == 0 && lockEvents.get() == lockEventsAtStart) {
                    notifyProblems(problems);
                }
            }

            @Override
            public void onCancel() {
                update(s -> s.with(s.model(), s.problems(), s.error()));
            }

            @Override
            public void onFinished() {
                refreshing.set(false);
                if (pending.getAndSet(false)) {
                    refresh();
                }
            }
        }.queue();
    }

    /** Runs {@code ingot lock}, then refreshes; {@code after} runs on success, on the event dispatch thread. */
    public void runLock(Runnable after) {
        Optional<Path> root = root();
        if (root.isEmpty()) {
            return;
        }
        locking.incrementAndGet();
        lockEvents.incrementAndGet();
        new Task.Backgroundable(project, "Running ingot lock", true) {
            @Override
            public void run(ProgressIndicator indicator) {
                try {
                    lock(root.get(), indicator);
                    // The report described the previous lock.
                    update(s -> new State(s.model(), s.problems(), null, s.error(), s.busy()));
                    IngotNotifications.info(project, "ingot.lock is up to date.");
                    if (after != null) {
                        ApplicationManager.getApplication().invokeLater(after, project.getDisposed());
                    }
                } catch (IngotException e) {
                    IngotNotifications.error(project, "ingot lock failed", e.getMessage());
                }
            }

            @Override
            public void onFinished() {
                lockEvents.incrementAndGet();
                locking.decrementAndGet();
                refresh();
            }
        }.queue();
    }

    /** Runs {@code ingot outdated}, keeps the report for the tool window and reports moved or deleted tags. */
    public void checkUpdates() {
        Optional<Path> root = root();
        if (root.isEmpty()) {
            return;
        }
        new Task.Backgroundable(project, "Checking the git hosts for updates", true) {
            @Override
            public void run(ProgressIndicator indicator) {
                try {
                    OutdatedReport report = outdated(root.get(), indicator);
                    update(s -> new State(s.model(), s.problems(), report, s.error(), s.busy()));
                    IngotNotifications.outdated(project, report);
                } catch (IngotException e) {
                    IngotNotifications.error(project, "ingot outdated failed", e.getMessage());
                }
            }
        }.queue();
    }

    /** Runs {@code ingot why <path>} and hands the text to {@code show} on the event dispatch thread. */
    public void explain(String path, Consumer<String> show) {
        Optional<Path> root = root();
        if (root.isEmpty()) {
            return;
        }
        new Task.Backgroundable(project, "Explaining " + path, true) {
            @Override
            public void run(ProgressIndicator indicator) {
                String text;
                try {
                    text = why(root.get(), path, indicator).describe();
                } catch (IngotException e) {
                    text = e.getMessage();
                }
                String t = text;
                ApplicationManager.getApplication().invokeLater(() -> show.accept(t), project.getDisposed());
            }
        }.queue();
    }

    private void notifyProblems(List<LockProblem> problems) {
        if (problems.isEmpty()) {
            notified = List.of();
            return;
        }
        if (problems.equals(notified)) {
            return;
        }
        notified = problems;
        IngotNotifications.lockProblems(project, problems);
    }

    private void update(State s) {
        update(old -> s);
    }

    /** Changes the state atomically and tells the listeners, on the event dispatch thread, what it is then. */
    private void update(UnaryOperator<State> change) {
        state.updateAndGet(change);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!project.isDisposed()) {
                project.getMessageBus().syncPublisher(TOPIC).stateChanged(state.get());
            }
        }, project.getDisposed());
    }

    @Override
    public void dispose() {
        // Background tasks stop with the project; nothing else is held.
    }
}
