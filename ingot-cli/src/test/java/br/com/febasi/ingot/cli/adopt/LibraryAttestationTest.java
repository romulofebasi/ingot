package br.com.febasi.ingot.cli.adopt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.cli.WorkflowSteps;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The provenance check of the Ingot the {@code ingot init --library} workflows install (ING-105):
 * after the SHA-256 check, {@code gh attestation verify} against Ingot's release workflow, only
 * for a pinned release that carries attestations, with the token in that one step.
 */
class LibraryAttestationTest {
    private static final String INSTALL = "Install Ingot, checked against INGOT_SHA256";
    private static final String VERIFY = "Verify the build provenance of the Ingot archive";
    private static final String HASH = "1".repeat(64);
    private static final Library.Target TARGET =
            new Library.Target(Path.of("money"), "", "github.com/acme/money", "--package", "github.com", true);

    @TempDir
    Path tmp;

    private static Library library(String running, Map<String, IngotArchives.Archive> archives) {
        return new Library(new GitRunner(), running, new Library.Request(null, null, null), archives);
    }

    private static Map<String, String> workflows(Library library) {
        return Map.of(
                "ingot-release.yml", library.releaseWorkflow(TARGET, PackageInfo.DEFAULT_JAVA),
                "ingot-ci.yml", library.ciWorkflow(TARGET, PackageInfo.DEFAULT_JAVA, "./gradlew check", "main"));
    }

    /** The jobs that install Ingot, as (workflow file, job). */
    private static final List<List<String>> INSTALLING = List.of(
            List.of("ingot-release.yml", "api-diff"), List.of("ingot-release.yml", "build"), List.of("ingot-ci.yml", "build"));

    @Test
    void theReleasesBeforeAttestationsAreNotVerified() {
        // 0.11.1 and 0.12.0 were released before release.yml attested its archives.
        assertFalse(IngotArchives.pin("0.11.1").attested());
        assertFalse(IngotArchives.pin("0.12.0").attested());
        for (String text : workflows(library("0.12.0", IngotArchives.LINUX_X64)).values()) {
            assertFalse(text.contains("gh attestation"), text);
            assertFalse(text.contains("GH_TOKEN"), text);
        }
    }

    @Test
    void anUnattestedPinHasNoVerifyStep() {
        Map<String, String> w = workflows(library("1.0.0", Map.of("1.0.0", new IngotArchives.Archive(HASH, false))));
        for (List<String> job : INSTALLING) {
            List<String> steps = List.copyOf(WorkflowSteps.of(w.get(job.get(0)), job.get(1)).steps().keySet());
            assertTrue(steps.contains(INSTALL), job + ": " + steps);
            assertFalse(steps.contains(VERIFY), job + ": " + steps);
        }
    }

    @Test
    void anAttestedPinIsVerifiedRightAfterTheChecksumInEveryJobThatInstallsIngot() {
        Map<String, String> w = workflows(library("1.0.0", Map.of("1.0.0", new IngotArchives.Archive(HASH, true))));
        for (List<String> job : INSTALLING) {
            WorkflowSteps steps = WorkflowSteps.of(w.get(job.get(0)), job.get(1));
            List<String> names = List.copyOf(steps.steps().keySet());
            assertEquals(names.indexOf(INSTALL) + 1, names.indexOf(VERIFY), job + ": " + names);
            assertEquals(Map.of("GH_TOKEN", "${{ github.token }}"), steps.steps().get(VERIFY).env(), job.toString());
            assertFalse(steps.env().containsKey("GH_TOKEN"), job + ": the token is in the verify step only");
            steps.steps().forEach((name, step) -> assertTrue(name.equals(VERIFY) || !step.env().containsKey("GH_TOKEN"),
                    job + ": " + name + " gets no token"));
        }
        assertFalse(WorkflowSteps.of(w.get("ingot-release.yml"), "sign").steps().containsKey(VERIFY), "the sign job installs nothing");
    }

    @Test
    void theVerificationFollowsThePinnedRelease() {
        // A development build of 1.1.0 pins 1.0.0, the newest release it knows, and its flag.
        Map<String, IngotArchives.Archive> table = Map.of(
                "0.9.0", new IngotArchives.Archive(HASH, false),
                "1.0.0", new IngotArchives.Archive("2".repeat(64), true));
        IngotArchives.Pin pin = IngotArchives.pin("1.1.0-SNAPSHOT", table);
        assertEquals(new IngotArchives.Pin("1.0.0", "2".repeat(64), true), pin);
        assertEquals(new IngotArchives.Pin("0.9.0", HASH, false), IngotArchives.pin("0.9.5", table));
        assertFalse(workflows(library("0.9.5", table)).get("ingot-ci.yml").contains(VERIFY));
        assertTrue(workflows(library("1.1.0-SNAPSHOT", table)).get("ingot-ci.yml").contains(VERIFY));
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "the step is a bash script, as on ubuntu-latest")
    @Test
    void theStepVerifiesThePinnedArchiveAgainstIngotsReleaseWorkflowAndFailsClosed() throws Exception {
        String ci = workflows(library("1.0.0", Map.of("1.0.0", new IngotArchives.Archive(HASH, true)))).get("ingot-ci.yml");
        Path runner = Files.createDirectories(tmp.resolve("runner"));
        Files.writeString(runner.resolve("ingot-1.0.0-linux-x64.tar.gz"), "archive");
        Path args = tmp.resolve("gh-args");
        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Path gh = Files.writeString(bin.resolve("gh"), "#!/bin/sh\n"
                + "[ \"$GH_TOKEN\" = t0ken ] || exit 3\n"
                + "[ -f \"$3\" ] || exit 4\n"
                + "printf '%s\\n' \"$@\" > \"$GH_ARGS\"\n"
                + "exit \"$GH_EXIT\"\n");
        assertTrue(gh.toFile().setExecutable(true));

        assertEquals(0, runVerify(ci, runner, bin, args, 0));
        assertEquals(List.of("attestation", "verify", "ingot-1.0.0-linux-x64.tar.gz",
                "--repo", "romulofebasi/ingot",
                "--signer-workflow", "romulofebasi/ingot/.github/workflows/release.yml",
                "--source-ref", "refs/tags/v1.0.0",
                "--deny-self-hosted-runners"), Files.readAllLines(args));

        assertNotEquals(0, runVerify(ci, runner, bin, args, 1), "a failed verification fails the job");
    }

    /** Runs the verify step of the CI job as Actions would, with {@code gh} on PATH exiting with {@code ghExit}. */
    private int runVerify(String workflow, Path runner, Path bin, Path args, int ghExit) throws IOException, InterruptedException {
        WorkflowSteps job = WorkflowSteps.of(workflow, "build");
        WorkflowSteps.Step step = job.steps().get(VERIFY);
        assertTrue(step != null, "no step " + VERIFY);
        Map<String, String> env = new HashMap<>();
        env.put("PATH", bin + ":/usr/bin:/bin");
        env.put("GH_ARGS", args.toString());
        env.put("GH_EXIT", Integer.toString(ghExit));
        job.env().forEach(env::put);
        step.env().forEach((k, v) -> env.put(k, v.equals("${{ github.token }}") ? "t0ken" : v));
        Path script = Files.writeString(tmp.resolve("step.sh"), step.run());
        List<String> command = new ArrayList<>(List.of("bash", "--noprofile", "--norc", "-eo", "pipefail", script.toString()));
        ProcessBuilder pb = new ProcessBuilder(command).directory(runner.toFile()).redirectErrorStream(true);
        pb.environment().clear();
        pb.environment().putAll(env);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        assertTrue(code == 0 || ghExit != 0, out);
        return code;
    }

    @Test
    void theAttestedWorkflowsPassActionlint() throws Exception {
        assumeTrue(runs("actionlint", "-version"), "actionlint is not installed");
        Path dir = Files.createDirectories(tmp.resolve("repo/.github/workflows"));
        Map<String, String> w = workflows(library("1.0.0", Map.of("1.0.0", new IngotArchives.Archive(HASH, true))));
        for (Map.Entry<String, String> e : w.entrySet()) {
            Files.writeString(dir.resolve(e.getKey()), e.getValue());
        }
        Process p = new ProcessBuilder("actionlint", ".github/workflows/ingot-release.yml", ".github/workflows/ingot-ci.yml")
                .directory(tmp.resolve("repo").toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }

    private static boolean runs(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
