package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.TracingGit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ING-40: on generated graphs and random manifest edits, with no tag moved, the build list
 * that reuses settled packages is the one a full online resolution gives, at every job
 * count, with the same warnings and the same first error. Newer tags appear upstream between
 * edits, which MVS must ignore unless a requirement asks for them.
 */
class SettledResolutionPropertyTest {
    private static final int PACKAGES = 6;
    private static final int EDITS = 5;
    private static final List<String> VERSIONS = List.of("1.0.0", "1.1.0", "1.2.0");
    private static final String MISSING = "1.9.0";

    @TempDir
    Path tmp;

    private final Map<String, GitFixture> repos = new LinkedHashMap<>();
    private final Map<String, Integer> releases = new TreeMap<>();
    private Random random;

    private static String name(int i) {
        return "p" + i;
    }

    private static String path(String name) {
        return "example.com/gen/" + name;
    }

    private String url(String name) {
        return tmp.resolve("repos").resolve(name).toUri().toString();
    }

    private String requirement(String name, String version) {
        return "\"" + path(name) + "\" = { version = \"" + version + "\", git = \"" + url(name) + "\" }";
    }

    /** A release of package {@code i} requiring random later packages, so the graph has no cycle. */
    private void release(int i, String version) {
        String name = name(i);
        GitFixture f = repos.computeIfAbsent(name, n -> GitFixture.create(tmp.resolve("repos").resolve(n)));
        List<String> lines = new ArrayList<>();
        for (int j = i + 1; j < PACKAGES; j++) {
            if (random.nextInt(3) == 0) {
                lines.add(requirement(name(j), VERSIONS.get(random.nextInt(VERSIONS.size()))));
            }
        }
        f.manifest(GitFixture.packageManifest(name, lines.toArray(String[]::new)));
        f.file("src/main/java/gen/" + name + "/V.java", "class V { String v = \"" + version + "\"; }\n");
        f.commit(name + " " + version);
        f.tag("v" + version);
        releases.merge(name, 1, Integer::sum);
    }

    private void writeRoot(Path app, Map<String, String> root) throws IOException {
        StringBuilder deps = new StringBuilder();
        root.forEach((n, v) -> deps.append(requirement(n, v)).append('\n'));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + deps);
    }

    /** What one lock run produced: the rendered lock and its warnings, or its error. */
    private record Outcome(String lock, String error, List<String> warnings) {}

    private Outcome lock(Path app, GitRunner git, int jobs, boolean write, boolean refresh) {
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        Workspace w = new Workspace(app, new GitSource(tmp.resolve("home"), git, warnings::add), Parallel.jobs(jobs));
        try {
            Workspace.LockResult r = w.lock(false, write, refresh);
            return new Outcome(r.lockfile().render(), null, List.copyOf(warnings));
        } catch (IngotException e) {
            return new Outcome(null, e.getMessage(), List.copyOf(warnings));
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {11, 23, 47})
    void theBuildListEqualsAFullResolutionWhenNoTagMoved(long seed) throws IOException {
        random = new Random(seed);
        for (int i = PACKAGES - 1; i >= 0; i--) {
            for (String v : VERSIONS) {
                release(i, v);
            }
        }
        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        Map<String, String> root = new TreeMap<>();
        root.put(name(0), "1.0.0");
        root.put(name(1 + random.nextInt(2)), VERSIONS.get(random.nextInt(VERSIONS.size())));
        writeRoot(app, root);
        Outcome first = lock(app, new GitRunner(), 4, true, false);
        assertEquals(null, first.error(), "seed " + seed);

        CountingGit counting = CountingGit.create(tmp.resolve("counting"));
        TracingGit jittery = TracingGit.create(tmp.resolve("tracing"), 30);
        int optimizedReads = 0;
        int fullReads = 0;
        for (int edit = 0; edit < EDITS; edit++) {
            edit(root);
            writeRoot(app, root);

            counting.reset();
            Outcome sequential = lock(app, counting.runner(), 1, false, false);
            optimizedReads += counting.networkCalls().size();
            Outcome parallel = lock(app, jittery.runner(), 8, false, false);
            counting.reset();
            Outcome full = lock(app, counting.runner(), 3, false, true);
            fullReads += counting.networkCalls().size();
            String where = "seed " + seed + ", edit " + edit + ", root " + root;
            assertEquals(full, sequential, where);
            assertEquals(full, parallel, where);
            // Advance as a user would: write the lock the optimized resolution gives.
            assertEquals(full, lock(app, new GitRunner(), 2, true, false), where);
        }
        assertTrue(optimizedReads < fullReads, "settled packages must save host reads: " + optimizedReads + " against " + fullReads);
    }

    /**
     * One random change: a root requirement raised, lowered, added or removed, or set to a
     * version that does not exist; sometimes a newer release appears upstream first.
     */
    private void edit(Map<String, String> root) {
        if (random.nextInt(3) == 0) {
            int i = random.nextInt(PACKAGES);
            release(i, "1." + releases.get(name(i)) + ".0");
        }
        root.values().removeIf(MISSING::equals);
        String target = name(random.nextInt(PACKAGES));
        int op = random.nextInt(6);
        if (op == 0 && root.size() > 1) {
            root.remove(new ArrayList<>(root.keySet()).get(random.nextInt(root.size())));
        } else if (op == 1) {
            root.put(target, MISSING);
        } else {
            root.put(target, "1." + random.nextInt(releases.get(target)) + ".0");
        }
    }
}
