package br.com.febasi.ingot.intellij;

import br.com.febasi.ingot.intellij.cli.Fixtures;
import br.com.febasi.ingot.intellij.cli.IngotModel;
import br.com.febasi.ingot.intellij.cli.LspQueries;
import br.com.febasi.ingot.intellij.cli.OutdatedReport;
import br.com.febasi.ingot.intellij.settings.IngotSettings;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import java.nio.file.Files;
import org.junit.Assert;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * The plugin's process handling against a fake {@code ingot} ({@link FakeIngot}): fixed
 * arguments, JSON read as data, failures reported with the CLI's message, timeouts and
 * cancellation that stop the process, and nothing run in an untrusted project.
 */
public class IngotCliTest extends BasePlatformTestCase {
    private Path fake;
    private Path projectDir;
    private String previousExecutable;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        fake = Files.createTempDirectory("ingot-fake");
        projectDir = Files.createTempDirectory("ingot-project");
        Files.writeString(projectDir.resolve("ingot.toml"), "[package]\nname = \"billing\"\n");
        Path script = FakeIngot.install(fake);
        previousExecutable = IngotSettings.getInstance().executable();
        IngotSettings.getInstance().setExecutable(script.toString());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            IngotSettings.getInstance().setExecutable(previousExecutable);
            TrustedProjects.setProjectTrusted(getProject(), true);
            NioFiles.deleteRecursively(fake);
            NioFiles.deleteRecursively(projectDir);
        } finally {
            super.tearDown();
        }
    }

    private IngotService service() {
        return IngotService.getInstance(getProject());
    }

    private IngotCli cli() {
        return getProject().getService(IngotCli.class);
    }

    /** Runs {@code work} on a pooled thread, as the plugin does: processes are never awaited on the event dispatch thread. */
    private static <T> T offEdt(Callable<T> work) throws Exception {
        try {
            // A plain thread: the platform's pool logs a failing task as an error, which fails the test.
            FutureTask<T> task = new FutureTask<>(work);
            new Thread(task, "ingot-test-worker").start();
            return task.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    private List<String> calls() throws Exception {
        Path log = fake.resolve("args.log");
        return Files.exists(log) ? Files.readAllLines(log) : List.of();
    }

    public void testReadsTheModelFromModelNoFetch() throws Exception {
        Files.writeString(fake.resolve("model.json"), Fixtures.read("model.json"));
        IngotModel model = offEdt(() -> service().model(projectDir, null));
        assertEquals("billing", model.root().name());
        assertEquals(5, model.packages().size());
        assertEquals(List.of("model --no-fetch"), calls());
    }

    public void testOutputThatIsNotTheContractIsAnErrorNotAGraph() throws Exception {
        Files.writeString(fake.resolve("model.json"), "{\"schema\": \"ingot.model/9\"}");
        IngotException e = Assert.assertThrows(IngotException.class, () -> offEdt(() -> service().model(projectDir, null)));
        assertTrue(e.getMessage(), e.getMessage().contains("ingot.model/1"));
    }

    public void testOutdatedIsReadEvenWhenItExitsWithOneForAMovedTag() throws Exception {
        Files.writeString(fake.resolve("outdated.json"), Fixtures.read("outdated.json"));
        OutdatedReport report = offEdt(() -> service().outdated(projectDir, null));
        assertEquals(1, report.drifted().size());
        assertEquals(List.of("outdated --format json"), calls());
    }

    public void testWhyAsksForOnePackage() throws Exception {
        Files.writeString(fake.resolve("why.json"), Fixtures.read("why.json"));
        String text = offEdt(() -> service().why(projectDir, "github.com/acme/decimal-java", null).describe());
        assertTrue(text, text.contains("(decisive)"));
        assertEquals(List.of("why github.com/acme/decimal-java --json"), calls());
    }

    public void testLockRunsInTheProjectAndReportsTheCliMessageOnFailure() throws Exception {
        offEdt(() -> {
            service().lock(projectDir, null);
            return null;
        });
        assertTrue(Files.exists(projectDir.resolve("ingot.lock")));
        Files.writeString(fake.resolve("lock-fails"), "");
        IngotException e = Assert.assertThrows(IngotException.class, () -> offEdt(() -> {
            service().lock(projectDir, null);
            return null;
        }));
        assertEquals("error: cannot read github.com/acme/money-java from its git host", e.getMessage());
    }

    public void testATimeoutStopsTheProcess() throws Exception {
        Files.writeString(fake.resolve("slow"), "");
        long start = System.nanoTime();
        IngotException e = Assert.assertThrows(IngotException.class,
                () -> offEdt(() -> cli().run(projectDir, List.of("lock"), null, Duration.ofSeconds(2))));
        assertTrue(e.getMessage(), e.getMessage().contains("did not finish within 2 seconds"));
        IngotException lsp = Assert.assertThrows(IngotException.class,
                () -> offEdt(() -> cli().lsp(projectDir, null, Duration.ofSeconds(2), s -> s.initialize())));
        assertTrue(lsp.getMessage(), lsp.getMessage().contains("did not answer within 2 seconds"));
        assertTrue("took " + (System.nanoTime() - start) / 1_000_000 + " ms", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30));
    }

    public void testCancellingTheProgressStopsTheProcess() throws Exception {
        Files.writeString(fake.resolve("slow"), "");
        EmptyProgressIndicator indicator = new EmptyProgressIndicator();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            indicator.cancel();
        });
        Assert.assertThrows(ProcessCanceledException.class,
                () -> offEdt(() -> cli().lsp(projectDir, indicator, Duration.ofSeconds(50), s -> s.initialize())));
    }

    public void testListsTagsAndLockProblemsThroughTheLanguageServer() throws Exception {
        Files.writeString(fake.resolve("tags.txt"), "1.10.2\n1.10.1\n");
        List<LspQueries.Tag> tags = offEdt(() -> service().tags(projectDir, "github.com/spf13/cobra", null));
        assertEquals(List.of("1.10.2", "1.10.1"), tags.stream().map(LspQueries.Tag::version).toList());

        Files.writeString(fake.resolve("diagnostics.json"),
                "[{\"range\":{\"start\":{\"line\":3,\"character\":0},\"end\":{\"line\":3,\"character\":1}},\"code\":\"lock-missing\",\"message\":\"there is no ingot.lock yet\"}]");
        List<LspQueries.LockProblem> problems = offEdt(() -> service().lockProblems(projectDir, null));
        assertEquals(List.of(new LspQueries.LockProblem("lock-missing", "there is no ingot.lock yet", 3)), problems);
        assertEquals(List.of("lsp", "lsp"), calls());
    }

    public void testNothingRunsInAnUntrustedProject() throws Exception {
        TrustedProjects.setProjectTrusted(getProject(), false);
        Assert.assertThrows(IngotException.class, () -> offEdt(() -> service().model(projectDir, null)));
        Assert.assertThrows(IngotException.class, () -> offEdt(() -> service().lockProblems(projectDir, null)));
        assertEquals(List.of(), calls());
    }

    public void testAMissingExecutableSaysWhereToSetIt() throws Exception {
        IngotSettings.getInstance().setExecutable(fake.resolve("no-such-ingot").toString());
        IngotException e = Assert.assertThrows(IngotException.class, () -> offEdt(() -> service().model(projectDir, null)));
        assertTrue(e.getMessage(), e.getMessage().contains("Settings, Tools, Ingot"));
    }
}
