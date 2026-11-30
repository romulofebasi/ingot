package br.com.febasi.ingot.bench.graph;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Writes a {@link Graph} as bare repositories {@code <dir>/pkg-NNNN.git}, one commit and one
 * lightweight tag per version. Repositories are built with {@code git fast-import} and fixed
 * timestamps, so the same graph always produces the same commit ids.
 */
public final class GitGraphWriter {
    private static final long EPOCH = 1_700_000_000L;

    private final GitRunner git;

    public GitGraphWriter(GitRunner git) {
        this.git = git;
    }

    /** Creates every repository of the graph, the extra package included, in parallel. */
    public void write(Graph graph, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int threads = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < graph.repositoryCount(); i++) {
                int index = i;
                jobs.add(pool.submit(() -> writeOne(graph, index, dir.resolve(Graph.name(index) + ".git"))));
            }
            for (Future<?> job : jobs) {
                job.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("cannot write the graph: " + e.getCause().getMessage(), e.getCause());
        }
    }

    private void writeOne(Graph graph, int index, Path repo) {
        check(git.run(null, List.of("init", "--bare", "--quiet", "-b", "main", repo.toString())), "init");
        check(git.run(repo, List.of("fast-import", "--quiet", "--done"), stream(graph, index)), "fast-import");
    }

    private static byte[] stream(Graph graph, int index) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int mark = 0;
        for (String version : Graph.VERSIONS) {
            mark++;
            text(out, "commit refs/heads/main\nmark :" + mark + "\n");
            text(out, "committer Ingot Bench <bench@example.invalid> " + (EPOCH + 60L * mark) + " +0000\n");
            data(out, ("release " + version + "\n").getBytes(StandardCharsets.UTF_8));
            text(out, "deleteall\n");
            for (Map.Entry<String, byte[]> f : graph.files(index, version).entrySet()) {
                text(out, "M 100644 inline " + f.getKey() + "\n");
                data(out, f.getValue());
            }
            text(out, "\nreset refs/tags/v" + version + "\nfrom :" + mark + "\n\n");
        }
        text(out, "done\n");
        return out.toByteArray();
    }

    private static void data(ByteArrayOutputStream out, byte[] bytes) {
        text(out, "data " + bytes.length + "\n");
        out.writeBytes(bytes);
        out.write('\n');
    }

    private static void text(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    private static void check(GitRunner.Result r, String what) {
        if (r.exitCode() != 0) {
            throw new IllegalStateException("git " + what + " failed: " + r.stderr());
        }
    }
}
