package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-56: without a lock, a package's dependencies are fetched as soon as its own manifest is
 * read, not after the slowest fetch of its level, and the lock is the one a sequential run
 * writes.
 */
class PipelinedResolutionTest {
    @TempDir
    Path tmp;

    private String url(String name) {
        return tmp.resolve("repos").resolve(name).toUri().toString();
    }

    private String requirement(String name) {
        return "\"example.com/acme/" + name + "\" = { version = \"1.0.0\", git = \"" + url(name) + "\" }";
    }

    private void release(String name, String... deps) {
        GitFixture f = GitFixture.create(tmp.resolve("repos").resolve(name));
        List<String> lines = new ArrayList<>();
        for (String d : deps) {
            lines.add(requirement(d));
        }
        f.manifest(GitFixture.packageManifest(name, lines.toArray(String[]::new)));
        f.file("src/main/java/com/acme/" + name + "/V.java", "class V {}\n");
        f.commit(name);
        f.tag("v1.0.0");
    }

    /**
     * A git that logs when each fetch starts and ends, with the repository it fetches, and
     * makes fetches of the repository named {@code slow} take {@code millis}.
     */
    private GitRunner timedGit(Path log, int millis) throws IOException {
        Path script = tmp.resolve("timed-git");
        Files.writeString(script, "#!/bin/sh\n"
                + "repo=''\nfor a in \"$@\"; do case \"$a\" in file:*) repo=$(basename \"$a\");; esac; done\n"
                + "[ \"$1\" = fetch ] && printf '+ %s\\n' \"$repo\" >> '" + Shell.path(log) + "'\n"
                + "[ \"$1\" = fetch ] && [ \"$repo\" = slow ] && sleep " + (millis / 1000.0) + "\n"
                + "git \"$@\"\ncode=$?\n"
                + "[ \"$1\" = fetch ] && printf -- '- %s\\n' \"$repo\" >> '" + Shell.path(log) + "'\n"
                + "exit $code\n", StandardCharsets.UTF_8);
        assertTrue(script.toFile().setExecutable(true));
        return Shell.runner(script);
    }

    private Path app() throws IOException {
        release("deep");
        release("next", "deep");
        release("fast", "next");
        release("slow");
        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + requirement("slow") + "\n"
                + requirement("fast") + "\n");
        return app;
    }

    @Test
    void theNextLevelIsFetchedWhileASlowFetchOfThisLevelRuns() throws IOException {
        Path app = app();
        new Workspace(app, new GitSource(tmp.resolve("sequential"), new GitRunner(), m -> {}), Parallel.jobs(1)).lock(false, true);
        String sequential = Files.readString(app.resolve(Lockfile.FILE_NAME));
        Files.delete(app.resolve(Lockfile.FILE_NAME));

        Path log = tmp.resolve("fetches.log");
        new Workspace(app, new GitSource(tmp.resolve("home"), timedGit(log, 3000), m -> {}), Parallel.jobs(4)).lock(false, true);
        List<String> events = Files.readAllLines(log);
        int slowEnds = events.indexOf("- slow");
        assertTrue(events.indexOf("+ next") < slowEnds && events.indexOf("+ deep") < slowEnds,
                "two levels below fast are fetched before the slow fetch of the first level ends: " + events);
        assertEquals(sequential, Files.readString(app.resolve(Lockfile.FILE_NAME)));
    }
}
