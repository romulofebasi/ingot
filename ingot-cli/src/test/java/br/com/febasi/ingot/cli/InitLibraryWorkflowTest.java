package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The release job that {@code ingot init --library} writes (ING-92), run step by step with bash
 * as GitHub Actions runs it, against real repositories: the real {@code ingot release} (this
 * build, through a launcher script), real SSH keys, and a local bare repository as
 * {@code origin}. Only checkout, the JDK and the Ingot download are left out; the workflows are
 * also checked with actionlint where it is installed.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "the steps are bash scripts, as on ubuntu-latest")
class InitLibraryWorkflowTest {
    private static final String PACKAGE = "github.com/acme/money";

    @TempDir
    Path tmp;

    private SigningKeys keys;
    private SigningKeys.SshKey release;
    private GitFixture repo;
    private Path bare;
    private Path temp;
    private Path output;

    private record Run(int code, String out) {}

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        release = keys.ssh("release");
        bare = tmp.resolve("origin.git");
        repo = GitFixture.create(tmp.resolve("money"));
        repo.git("init", "--quiet", "--bare", bare.toString());
        repo.git("config", "user.name", "Ingot Test");
        repo.git("config", "user.email", "test@example.invalid");
        repo.git("config", "tag.gpgsign", "false");
        repo.git("remote", "add", "origin", bare.toString());
        repo.file("src/main/java/com/acme/money/Money.java", "package com.acme.money;\npublic class Money {}\n");
        repo.file(".gitignore", "build/\n");
        Files.createDirectories(repo.directory().resolve(".github"));
        temp = Files.createDirectories(tmp.resolve("runner-temp"));
        output = temp.resolve("github-output");
        Files.writeString(output, "");
    }

    @AfterEach
    void close() {
        if (keys != null) {
            keys.close();
        }
    }

    private int ingot(Path dir, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(out, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir, new GitRunner()).run(args);
        assertEquals(0, code, String.join(" ", args) + ": " + out.toString(StandardCharsets.UTF_8));
        return code;
    }

    /** The library with the kit applied, locked, committed and pushed; returns the release workflow. */
    private String library() throws IOException {
        ingot(repo.directory(), "init", "--library", "--package", PACKAGE, "--release-key", release.privateKey() + ".pub", "--yes");
        ingot(repo.directory(), "lock");
        repo.commit("money");
        repo.git("push", "--quiet", "origin", "main");
        return Files.readString(repo.directory().resolve(".github/workflows/ingot-release.yml"));
    }

    // Running a step

    /** A launcher for this build's CLI, as the install step puts the released one on PATH. */
    private Path ingotOnPath() throws IOException {
        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path launcher = bin.resolve("ingot");
        Files.writeString(launcher, "#!/bin/sh\nexec '" + java + "' -cp '" + System.getProperty("java.class.path")
                + "' br.com.febasi.ingot.cli.Main \"$@\"\n");
        assertTrue(launcher.toFile().setExecutable(true));
        return bin;
    }

    /**
     * Runs the step {@code name} of the release job: its script with the job's and the step's
     * environment, {@code ${{ ... }}} replaced from {@code expressions}, in the package directory.
     */
    private Run step(String workflow, String name, Path bin, Map<String, String> expressions) throws IOException, InterruptedException {
        Job job = Job.of(workflow, "release");
        Job.Step step = job.steps.get(name);
        assertTrue(step != null, "no step " + name + " in " + job.steps.keySet());
        Map<String, String> env = new HashMap<>(System.getenv());
        Path empty = Files.writeString(tmp.resolve("empty-gitconfig"), "");
        env.put("GIT_CONFIG_GLOBAL", empty.toString());
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("INGOT_HOME", tmp.resolve("home").toString());
        env.put("RUNNER_TEMP", temp.toString());
        env.put("GITHUB_OUTPUT", output.toString());
        env.put("PATH", bin + ":" + env.get("PATH"));
        for (Map<String, String> vars : List.of(job.env, step.env)) {
            vars.forEach((k, v) -> env.put(k, resolve(v, expressions)));
        }
        Path script = Files.writeString(temp.resolve("step.sh"), step.run);
        ProcessBuilder pb = new ProcessBuilder("bash", "--noprofile", "--norc", "-eo", "pipefail", script.toString())
                .directory(repo.directory().toFile()).redirectErrorStream(true);
        pb.environment().clear();
        pb.environment().putAll(env);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(p.waitFor(), out);
    }

    private static String resolve(String value, Map<String, String> expressions) {
        Matcher m = Pattern.compile("\\$\\{\\{\\s*(.*?)\\s*}}").matcher(value);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = expressions.get(m.group(1));
            assertTrue(v != null, "no value for ${{ " + m.group(1) + " }}");
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private Map<String, String> expressions(String secret) throws IOException {
        Map<String, String> e = new HashMap<>();
        e.put("inputs.level", "minor");
        e.put("github.event.repository.default_branch", "main");
        e.put("secrets.INGOT_RELEASE_KEY != ''", secret.isEmpty() ? "false" : "true");
        e.put("secrets.INGOT_RELEASE_KEY", secret);
        e.put("github.token", "t0ken");
        e.put("runner.temp", temp.toString());
        String out = Files.readString(output);
        Matcher tag = Pattern.compile("(?m)^tag=(.*)$").matcher(out);
        if (tag.find()) {
            e.put("steps.tag.outputs.tag", tag.group(1));
        }
        return e;
    }

    private String remoteTags() {
        return repo.git("ls-remote", "--tags", bare.toString());
    }

    // The release job

    @Test
    void theReleaseJobTagsWithoutTheKeySignsChecksAndPushesExactlyTheNewTag() throws Exception {
        String workflow = library();
        // Pre-releases on HEAD, one of them sorting before the new tag: neither is the release.
        repo.tag("v0.1.0-rc.1").tag("v0.0.1-rc.1");
        Path bin = ingotOnPath();
        String secret = Files.readString(release.privateKey());

        Run tagged = step(workflow, "Compare the API and create the tag, without the key", bin, expressions(secret));
        assertEquals(0, tagged.code(), tagged.out());
        assertEquals("tag=v0.1.0\n", Files.readString(output), "the new tag, not the rc tag already on HEAD");

        Run signed = step(workflow, "Sign the tag with the release key and check it against TRUST.md", bin, expressions(secret));
        assertEquals(0, signed.code(), signed.out());
        assertFalse(Files.exists(temp.resolve("ingot-release-key")), "the key file is gone after the step");
        assertTrue(repo.git("cat-file", "tag", "v0.1.0").contains("\ningot-package: " + PACKAGE + "\n"));

        Run pushed = step(workflow, "Push the tag", bin, expressions(secret));
        assertEquals(0, pushed.code(), pushed.out());
        assertTrue(remoteTags().contains("refs/tags/v0.1.0\n"), remoteTags());
        assertFalse(remoteTags().contains("rc"), "only the new tag is pushed: " + remoteTags());
        assertFalse(Files.readString(repo.directory().resolve(".git/config")).contains("extraheader"), "no credential is stored");

        // A consumer that trusts TRUST.md locks the pushed tag, bound to the package.
        String trust = Files.readString(repo.directory().resolve("TRUST.md"));
        String snippet = trust.substring(trust.indexOf("```toml\n") + 8, trust.indexOf("```", trust.indexOf("```toml\n") + 8));
        Path app = Files.createDirectories(tmp.resolve("app"));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n\"" + PACKAGE
                + "\" = { version = \"0.1.0\", git = \"" + bare.toUri() + "\" }\n\n" + snippet);
        ingot(app, "lock");
        String lock = Files.readString(app.resolve("ingot.lock"));
        assertTrue(lock.contains("signer = \"ssh:" + release.fingerprint() + "\""), lock);
        assertTrue(lock.contains("binding = \"message\""), lock);
    }

    @Test
    void aKeyThatIsNotTheOneInTrustMdIsRefusedAndNothingIsPushed() throws Exception {
        String workflow = library();
        Path bin = ingotOnPath();
        String other = Files.readString(keys.ssh("other").privateKey());

        assertEquals(0, step(workflow, "Compare the API and create the tag, without the key", bin, expressions(other)).code());
        Run signed = step(workflow, "Sign the tag with the release key and check it against TRUST.md", bin, expressions(other));
        assertNotEquals(0, signed.code(), signed.out());
        assertTrue(signed.out().contains("not signed by the key in TRUST.md"), signed.out());
        assertFalse(Files.exists(temp.resolve("ingot-release-key")), "the key file is gone after a failure too");
        assertEquals("", repo.git("tag", "--list", "v0.1.0").strip(), "the wrongly signed tag is deleted");
        assertEquals("", remoteTags().strip());
    }

    @Test
    void theJobFailsUnlessIngotReleaseCreatedExactlyOneTag() throws Exception {
        String workflow = library();
        Path bin = Files.createDirectories(tmp.resolve("fake-bin"));
        Path fake = bin.resolve("ingot");
        Files.writeString(fake, "#!/bin/sh\ngit tag v0.1.0\ngit tag v0.2.0\n");
        assertTrue(fake.toFile().setExecutable(true));
        Run two = step(workflow, "Compare the API and create the tag, without the key", bin, expressions("key"));
        assertNotEquals(0, two.code(), two.out());
        assertTrue(two.out().contains("exactly one tag"), two.out());
        assertEquals("", Files.readString(output), "no tag is handed to the signing step");

        Files.writeString(fake, "#!/bin/sh\ntrue\n");
        repo.git("tag", "-d", "v0.1.0", "v0.2.0");
        assertNotEquals(0, step(workflow, "Compare the API and create the tag, without the key", bin, expressions("key")).code(),
                "no new tag fails too");
    }

    @Test
    void withoutTheSecretTheJobPrintsTheCommandsToRunLocally() throws Exception {
        String workflow = library();
        Run printed = step(workflow, "Without a release key, print the commands to run on your machine", tmp, expressions(""));
        assertEquals(0, printed.code(), printed.out());
        assertTrue(printed.out().contains("  ingot release minor --yes --sign --package " + PACKAGE + "\n"), printed.out());
        assertTrue(printed.out().contains("  git switch main && git pull --ff-only\n"), printed.out());
    }

    @Test
    void theGeneratedWorkflowsPassActionlint() throws Exception {
        assumeTrue(runs("actionlint", "-version"), "actionlint is not installed");
        library();
        Process p = new ProcessBuilder("actionlint", ".github/workflows/ingot-release.yml", ".github/workflows/ingot-ci.yml")
                .directory(repo.directory().toFile()).redirectErrorStream(true).start();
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

    /**
     * A job of a workflow, read as the template writes it: the job's {@code env}, and each step's
     * {@code env} and {@code run} script. Not a YAML parser; enough for these files.
     */
    private record Job(Map<String, String> env, Map<String, Step> steps) {
        record Step(Map<String, String> env, String run) {}

        static Job of(String workflow, String name) {
            List<String> lines = workflow.lines().toList();
            int start = lines.indexOf("  " + name + ":");
            assertTrue(start >= 0, "no job " + name);
            int end = start + 1;
            while (end < lines.size() && (lines.get(end).isEmpty() || lines.get(end).startsWith("   "))) {
                end++;
            }
            List<String> job = lines.subList(start + 1, end);
            Map<String, String> env = map(job, job.indexOf("    env:"), 6);
            Map<String, Step> steps = new LinkedHashMap<>();
            for (int i = 0; i < job.size(); i++) {
                if (!job.get(i).startsWith("      - name: ")) {
                    continue;
                }
                String stepName = job.get(i).substring("      - name: ".length());
                int j = i + 1;
                while (j < job.size() && job.get(j).startsWith("        ")) {
                    j++;
                }
                List<String> body = job.subList(i + 1, j);
                int run = body.indexOf("        run: |");
                StringBuilder script = new StringBuilder();
                if (run >= 0) {
                    for (String l : body.subList(run + 1, body.size())) {
                        if (!l.startsWith("          ")) {
                            break;
                        }
                        script.append(l.substring(10)).append('\n');
                    }
                }
                steps.put(stepName, new Step(map(body, body.indexOf("        env:"), 10), script.toString()));
            }
            return new Job(env, steps);
        }

        private static Map<String, String> map(List<String> lines, int at, int indent) {
            Map<String, String> m = new LinkedHashMap<>();
            if (at < 0) {
                return m;
            }
            String prefix = " ".repeat(indent);
            for (String l : lines.subList(at + 1, lines.size())) {
                if (!l.startsWith(prefix) || l.charAt(indent) == ' ') {
                    break;
                }
                if (l.strip().startsWith("#")) {
                    continue;
                }
                int colon = l.indexOf(": ");
                String value = l.substring(colon + 2).strip();
                if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
                    value = value.substring(1, value.length() - 1).replace("''", "'");
                }
                m.put(l.substring(indent, colon), value);
            }
            return m;
        }
    }
}
