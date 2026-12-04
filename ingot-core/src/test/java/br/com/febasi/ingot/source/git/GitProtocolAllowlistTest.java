package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * git itself refuses every transport Ingot does not support (ING-71), even for a URL that
 * reached git without Ingot's own checks. A remote helper on the PATH stands in for one that
 * runs a program: it would create a marker file, and the marker must never exist.
 */
class GitProtocolAllowlistTest {
    @TempDir
    Path tmp;

    private Path marker;
    private Path wrapper;

    @BeforeEach
    void helperOnThePath() throws Exception {
        marker = tmp.resolve("marker");
        Path helpers = Files.createDirectories(tmp.resolve("helpers"));
        Path helper = helpers.resolve("git-remote-ingotprobe");
        Files.writeString(helper, "#!/bin/sh\ntouch '" + Shell.path(marker) + "'\nexit 1\n", StandardCharsets.UTF_8);
        assertTrue(helper.toFile().setExecutable(true));
        Path bin = Files.createDirectories(tmp.resolve("bin"));
        wrapper = bin.resolve("git-with-helpers");
        Files.writeString(wrapper, "#!/bin/sh\nPATH='" + Shell.path(helpers) + "':\"$PATH\"\nexport PATH\nexec git \"$@\"\n",
                StandardCharsets.UTF_8);
        assertTrue(wrapper.toFile().setExecutable(true));
    }

    @Test
    void withoutTheAllowlistTheHelperRuns() throws Exception {
        // The control: the same git, started without GitRunner, runs the helper.
        List<String> command = new java.util.ArrayList<>(Shell.command(wrapper));
        command.addAll(List.of("ls-remote", "ingotprobe::x"));
        ProcessBuilder pb = new ProcessBuilder(command).directory(tmp.toFile());
        pb.environment().remove("GIT_ALLOW_PROTOCOL");
        pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
        assertTrue(Files.exists(marker), "the helper is reachable, so the next tests mean something");
    }

    @Test
    void gitRunnerRefusesARemoteHelper() {
        GitRunner.Result r = Shell.runner(wrapper).run(tmp, List.of("ls-remote", "ingotprobe::x"));
        assertNotEquals(0, r.exitCode());
        assertTrue(r.stderr().contains("not allowed"), r.stderr());
        assertFalse(Files.exists(marker), "the helper ran");
    }

    @Test
    void theTimedRunWithAnEnvironmentRefusesARemoteHelperToo() {
        // ingot doctor --online runs ls-remote this way; an environment it passes can never widen the list.
        GitRunner git = new GitRunner(wrapper.toString());
        GitRunner.Result r = git.run(tmp, List.of("ls-remote", "ingotprobe::x"),
                java.util.Map.of("GIT_ALLOW_PROTOCOL", "ingotprobe:https"), java.time.Duration.ofSeconds(30)).orElseThrow();
        assertNotEquals(0, r.exitCode());
        assertTrue(r.stderr().contains("not allowed"), r.stderr());
        assertFalse(Files.exists(marker), "the helper ran");
    }

    @Test
    void gitRunnerRefusesExt() {
        GitRunner.Result r = Shell.runner(wrapper).run(tmp, List.of("ls-remote", "ext::sh -c touch% " + Shell.path(marker)));
        assertNotEquals(0, r.exitCode());
        assertFalse(Files.exists(marker), "ext ran a command");
    }

    @Test
    void gitRunnerStillReadsALocalRepository() {
        GitFixture repo = GitFixture.create(tmp.resolve("repo"));
        repo.commit("first");
        repo.tag("v1.0.0");
        GitRunner git = Shell.runner(wrapper);
        for (String url : List.of(repo.url(), repo.directory().toString())) {
            GitRunner.Result r = git.run(tmp, List.of("ls-remote", "--tags", "--end-of-options", url));
            assertEquals(0, r.exitCode(), r.stderr());
            assertTrue(r.out().contains("refs/tags/v1.0.0"), r.out());
        }
    }

    @Test
    void aListTheUserSetOnlyNarrowsIt() {
        assertEquals("https:http:ssh:git:file", GitRunner.allowedProtocols(null));
        assertEquals("https:http:ssh:git:file", GitRunner.allowedProtocols(""));
        assertEquals("https:ssh", GitRunner.allowedProtocols("https:ext:ssh:fd"));
        assertEquals("none", GitRunner.allowedProtocols("ext:fd"));
    }
}
