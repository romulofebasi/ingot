package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void onWindowsGitRunsWithLongPathsAfterTheInheritedConfiguration() {
        assertEquals("'core.longpaths=true'", GitRunner.configParameters(null, true));
        assertEquals("'core.longpaths=true'", GitRunner.configParameters("", true));
        assertEquals("'user.name=x' 'core.longpaths=true'", GitRunner.configParameters("'user.name=x'", true));
        assertNull(GitRunner.configParameters("'user.name=x'", false), "elsewhere the environment is left alone");
    }

    @Test
    void onWindowsGitSeesTheSetting() {
        assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"),
                "the setting is passed on Windows only");
        GitRunner.Result r = new GitRunner().run(tmp, List.of("config", "--get", "core.longpaths"));
        assertEquals("true", r.out().strip());
    }
}
