package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-65 (ADR-0028 decision 5): git runs with long paths on Windows, and nothing else changes. */
class GitRunnerTest {
    @TempDir
    Path tmp;

    @Test
    void onWindowsGitRunsWithLongPathsBeforeTheSubcommand() {
        assertEquals(List.of("git", "-c", "core.longpaths=true", "fetch", "--quiet"),
                GitRunner.command("git", List.of("fetch", "--quiet"), true));
        assertEquals(List.of("git", "fetch", "--quiet"), GitRunner.command("git", List.of("fetch", "--quiet"), false));
    }

    @Test
    void onWindowsGitSeesTheSetting() {
        assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"),
                "the setting is passed on Windows only");
        GitRunner.Result r = new GitRunner().run(tmp, List.of("config", "--get", "core.longpaths"));
        assertEquals("true", r.out().strip());
    }
}
