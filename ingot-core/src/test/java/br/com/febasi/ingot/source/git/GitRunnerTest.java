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
    void settingsGivenToARunnerReachEveryGitItStartsAndWinOverTheUsersConfiguration() throws Exception {
        // ING-82: the pre-merge export runs git with http.followRedirects=false, whatever ~/.gitconfig says.
        java.nio.file.Path config = tmp.resolve("user.gitconfig");
        java.nio.file.Files.writeString(config, "[http]\n\tfollowRedirects = true\n");
        GitRunner runner = new GitRunner().withConfig(List.of("http.followRedirects=false"));
        GitRunner.Result r = runner.run(tmp, List.of("config", "--get", "http.followRedirects"),
                java.util.Map.of("GIT_CONFIG_GLOBAL", config.toString()), java.time.Duration.ofSeconds(30)).orElseThrow();
        assertEquals("false", r.out().strip());
        GitRunner.Result plain = new GitRunner().run(tmp, List.of("config", "--get", "http.followRedirects"),
                java.util.Map.of("GIT_CONFIG_GLOBAL", config.toString()), java.time.Duration.ofSeconds(30)).orElseThrow();
        assertEquals("true", plain.out().strip(), "a runner without settings leaves the configuration alone");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> runner.withConfig(List.of("a.b='x")));
    }

    @Test
    void onWindowsGitSeesTheSetting() {
        assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"),
                "the setting is passed on Windows only");
        GitRunner.Result r = new GitRunner().run(tmp, List.of("config", "--get", "core.longpaths"));
        assertEquals("true", r.out().strip());
    }
}
