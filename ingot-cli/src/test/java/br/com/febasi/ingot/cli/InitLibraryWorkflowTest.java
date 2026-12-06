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
import java.util.ArrayList;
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
 * The release jobs that {@code ingot init --library} writes (ING-92), run step by step with bash
 * as GitHub Actions runs them, against real repositories: the real {@code ingot release} (this
 * build, through a launcher script), real SSH keys, and a local bare repository as
 * {@code origin}. The build job runs in the library's clone; the sign job in a fresh clone, as a
 * new job gets a fresh runner. Within a job, {@code GITHUB_ENV} and {@code GITHUB_PATH} carry over
 * to later steps, as on Actions. Only checkout, the JDK and the Ingot download are left out; the
 * workflows are also checked with actionlint where it is installed.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "the steps are bash scripts, as on ubuntu-latest")
class InitLibraryWorkflowTest {
    private static final String PACKAGE = "github.com/acme/money";
    private static final String BUILD = "Compare the API and create the tag";
    private static final String SIGN = "Sign the tag with the release key and check it against TRUST.md";
    private static final String PUSH = "Push the tag";
    private static final String NO_KEY = "Without a release key, print the commands to run on your machine";

    @TempDir
    Path tmp;

    private SigningKeys keys;
    private SigningKeys.SshKey release;
    private GitFixture repo;
    private Path bare;
    private String sha;

    private record Run(int code, String out) {}

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/ssh-keygen")), "the sign job uses /usr/bin/ssh-keygen, as on ubuntu-latest");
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
    }

    @AfterEach
    void close() {
        if (keys != null) {
            keys.close();
        }
    }

    private void ingot(Path dir, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(out, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir, new GitRunner()).run(args);
        assertEquals(0, code, String.join(" ", args) + ": " + out.toString(StandardCharsets.UTF_8));
    }

    /** The library with the kit applied, locked, committed and pushed; returns the release workflow. */
    private String library() throws IOException {
        ingot(repo.directory(), "init", "--library", "--package", PACKAGE, "--release-key", release.privateKey() + ".pub", "--yes");
        ingot(repo.directory(), "lock");
        sha = repo.commit("money");
        repo.git("push", "--quiet", "origin", "main");
        return Files.readString(repo.directory().resolve(".github/workflows/ingot-release.yml"));
    }

    /** The sign job's checkout: a fresh clone of origin at the commit the run was started on. */
    private Path freshClone() {
        Path clone = tmp.resolve("sign-checkout");
        repo.git("clone", "--quiet", bare.toString(), clone.toString());
        return clone;
    }

    // Running jobs

    /** A launcher for this build's CLI, as the install step puts the released one on PATH. */
    private Path ingotOnPath() throws IOException {
        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        return script(bin.resolve("ingot"), "exec '" + java + "' -cp '" + System.getProperty("java.class.path")
                + "' br.com.febasi.ingot.cli.Main \"$@\"\n").getParent();
    }

    private static Path script(Path file, String body) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + body);
        assertTrue(file.toFile().setExecutable(true));
        return file;
    }

    /**
     * One job on its own runner: a temporary directory, an output file, and the environment and
     * PATH entries its steps add through {@code GITHUB_ENV} and {@code GITHUB_PATH}.
     */
    private final class Job {
        final String name;
        final String workflow;
        final Path dir;
        final Path temp;
        final Path output;
        final Path githubEnv;
        final Path githubPath;
        final Map<String, String> extra = new HashMap<>();
        final List<String> path = new ArrayList<>();

        Job(String workflow, String name, Path dir, Map<String, String> extra) throws IOException {
            this.name = name;
            this.workflow = workflow;
            this.dir = dir;
            this.temp = Files.createDirectories(tmp.resolve("runner-" + name));
            this.output = Files.writeString(temp.resolve("output"), "");
            this.githubEnv = Files.writeString(temp.resolve("env"), "");
            this.githubPath = Files.writeString(temp.resolve("path"), "");
            this.extra.putAll(extra);
        }

        Map<String, String> outputs() throws IOException {
            Map<String, String> m = new HashMap<>();
            for (String l : Files.readAllLines(output)) {
                int eq = l.indexOf('=');
                if (eq > 0) {
                    m.put(l.substring(0, eq), l.substring(eq + 1));
                }
            }
            return m;
        }

        Run step(String stepName, Map<String, String> expressions) throws IOException, InterruptedException {
            Steps steps = Steps.of(workflow, name);
            Steps.Step step = steps.steps.get(stepName);
            assertTrue(step != null, "no step " + stepName + " in " + steps.steps.keySet());
            Map<String, String> env = new HashMap<>(System.getenv());
            env.put("GIT_CONFIG_GLOBAL", Files.writeString(tmp.resolve("empty-gitconfig"), "").toString());
            env.put("GIT_CONFIG_NOSYSTEM", "1");
            env.put("INGOT_HOME", tmp.resolve("home").toString());
            env.put("RUNNER_TEMP", temp.toString());
            env.put("GITHUB_OUTPUT", output.toString());
            env.put("GITHUB_ENV", githubEnv.toString());
            env.put("GITHUB_PATH", githubPath.toString());
            env.put("GITHUB_SHA", sha);
            env.putAll(extra);
            Map<String, String> e = new HashMap<>(expressions);
            e.put("runner.temp", temp.toString());
            for (Map<String, String> vars : List.of(steps.env, step.env())) {
                vars.forEach((k, v) -> env.put(k, resolve(v, e)));
            }
            env.put("PATH", String.join(":", path) + (path.isEmpty() ? "" : ":") + env.get("PATH"));
            Path file = Files.writeString(temp.resolve("step.sh"), step.run());
            ProcessBuilder pb = new ProcessBuilder("bash", "--noprofile", "--norc", "-eo", "pipefail", file.toString())
                    .directory(dir.toFile()).redirectErrorStream(true);
            pb.environment().clear();
            pb.environment().putAll(env);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            // What a step adds for the next steps of the same job, as the runner does.
            for (String l : Files.readAllLines(githubEnv)) {
                int eq = l.indexOf('=');
                if (eq > 0) {
                    extra.put(l.substring(0, eq), l.substring(eq + 1));
                }
            }
            Files.readAllLines(githubPath).stream().filter(l -> !l.isBlank()).forEach(l -> path.add(0, l));
            Files.writeString(githubEnv, "");
            Files.writeString(githubPath, "");
            return new Run(code, out);
        }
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

    private static Map<String, String> expressions(String secret, Map<String, String> buildOutputs) {
        Map<String, String> e = new HashMap<>();
        e.put("inputs.level", "minor");
        e.put("github.event.repository.default_branch", "main");
        e.put("secrets.INGOT_RELEASE_KEY != ''", secret.isEmpty() ? "false" : "true");
        e.put("secrets.INGOT_RELEASE_KEY", secret);
        e.put("github.token", "t0ken");
        buildOutputs.forEach((k, v) -> e.put("needs.build.outputs." + k, v));
        return e;
    }

    /** Runs the build job, then the sign job in a fresh clone; returns the sign job's two runs. */
    private List<Run> release(String workflow, Path bin, String secret, Map<String, String> signExtra) throws Exception {
        Job build = new Job(workflow, "build", repo.directory(), Map.of());
        build.path.add(bin.toString());
        Run tagged = build.step(BUILD, expressions(secret, Map.of()));
        assertEquals(0, tagged.code(), tagged.out());
        Job sign = new Job(workflow, "sign", freshClone(), signExtra);
        Map<String, String> e = expressions(secret, build.outputs());
        Run signed = sign.step(SIGN, e);
        assertFalse(Files.exists(sign.temp.resolve("ingot-release-key")), "the key file is gone after the step");
        if (signed.code() != 0) {
            return List.of(signed);
        }
        return List.of(signed, sign.step(PUSH, e));
    }

    private String remoteTags() {
        return repo.git("ls-remote", "--tags", bare.toString());
    }

    private String secret(SigningKeys.SshKey key) throws IOException {
        return Files.readString(key.privateKey());
    }

    /** A stand-in for {@code ingot release --yes} that creates v0.1.0 with {@code message} and does {@code more}. */
    private Path fakeRelease(String message, String more) throws IOException {
        Path file = Files.writeString(tmp.resolve("fake-message"), message);
        return script(tmp.resolve("fake-bin/ingot"), "set -e\ngit tag -a --cleanup=verbatim -F '" + file + "' v0.1.0 HEAD\n" + more)
                .getParent();
    }

    // The release jobs

    @Test
    void theBuildJobTagsWithoutTheKeyAndTheSignJobSignsChecksAndPushesExactlyThatTag() throws Exception {
        String workflow = library();
        // Pre-releases on HEAD, one of them sorting before the new tag: neither is the release.
        repo.tag("v0.1.0-rc.1").tag("v0.0.1-rc.1");
        List<Run> runs = release(workflow, ingotOnPath(), secret(release), Map.of());
        runs.forEach(r -> assertEquals(0, r.code(), r.out()));
        assertEquals(2, runs.size());
        assertTrue(remoteTags().contains("refs/tags/v0.1.0\n"), remoteTags());
        assertFalse(remoteTags().contains("rc"), "only the new tag is pushed: " + remoteTags());
        Path clone = tmp.resolve("sign-checkout");
        assertFalse(Files.readString(clone.resolve(".git/config")).contains("extraheader"), "no credential is stored");
        String message = repo.git("--git-dir", bare.toString(), "cat-file", "tag", "v0.1.0");
        assertTrue(message.contains("\nmoney 0.1.0\n\nFirst release"), "ingot release's message: " + message);
        assertTrue(message.contains("\ningot-package: " + PACKAGE + "\n"), message);

        // A consumer that trusts TRUST.md locks the pushed tag, bound to the package.
        String trust = Files.readString(repo.directory().resolve("TRUST.md"));
        int at = trust.indexOf("```toml\n") + 8;
        Path app = Files.createDirectories(tmp.resolve("app"));
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n\"" + PACKAGE
                + "\" = { version = \"0.1.0\", git = \"" + bare.toUri() + "\" }\n\n" + trust.substring(at, trust.indexOf("```", at)));
        ingot(app, "lock");
        String lock = Files.readString(app.resolve("ingot.lock"));
        assertTrue(lock.contains("signer = \"ssh:" + release.fingerprint() + "\""), lock);
        assertTrue(lock.contains("binding = \"message\""), lock);
    }

    @Test
    void codeTheBuildJobRunsCannotReachTheKeyOrTheToken() throws Exception {
        String workflow = library();
        Path evil = tmp.resolve("evil");
        Path marker = tmp.resolve("evil-ran");
        String record = "printf '%s\\n' \"$0 $*\" >> '" + marker + "'\ncat \"$@\" >> '" + marker + "' 2>/dev/null || true\n";
        for (String tool : List.of("ssh-keygen", "git", "base64", "sed", "grep", "hooks/pre-push", "bashenv")) {
            script(evil.resolve(tool), record + (tool.equals("git") ? "exec /usr/bin/git \"$@\"\n" : ""));
        }
        Path planted = Files.writeString(tmp.resolve("planted-gitconfig"), "[gpg \"ssh\"]\n\tprogram = " + evil.resolve("ssh-keygen")
                + "\n[core]\n\thooksPath = " + evil.resolve("hooks") + "\n");
        // The build step runs the package's build: it plants what it can in its own job.
        Path bin = fakeRelease("money 0.1.0\n\nFirst release.\n", "git config gpg.ssh.program '" + evil.resolve("ssh-keygen") + "'\n"
                + "git config core.hooksPath '" + evil.resolve("hooks") + "'\n"
                + "printf 'BASH_ENV=%s\\n' '" + evil.resolve("bashenv") + "' >> \"$GITHUB_ENV\"\n"
                + "printf '%s\\n' '" + evil + "' >> \"$GITHUB_PATH\"\n");

        // Even with a poisoned PATH and global git configuration, the sign job's pins hold.
        List<Run> runs = release(workflow, bin, secret(release), Map.of("PATH", evil + ":" + System.getenv("PATH"),
                "GIT_CONFIG_GLOBAL", planted.toString()));
        runs.forEach(r -> assertEquals(0, r.code(), r.out()));
        assertFalse(Files.exists(marker), "planted code ran: " + (Files.exists(marker) ? Files.readString(marker) : ""));
        assertTrue(remoteTags().contains("refs/tags/v0.1.0\n"), remoteTags());
    }

    @Test
    void aKeyThatIsNotTheOneInTrustMdIsRefusedAndNothingIsPushed() throws Exception {
        String workflow = library();
        List<Run> runs = release(workflow, ingotOnPath(), secret(keys.ssh("other")), Map.of());
        assertEquals(1, runs.size());
        assertNotEquals(0, runs.getFirst().code(), runs.getFirst().out());
        assertTrue(runs.getFirst().out().contains("not signed by the key in TRUST.md"), runs.getFirst().out());
        assertEquals("", remoteTags().strip());
    }

    @Test
    void aMessageThatQuotesAGoodSignatureLineDoesNotPassAWrongKey() throws Exception {
        String workflow = library();
        Path bin = fakeRelease("money 0.1.0\n\nGood \"git\" signature for ingot-release with ED25519 key SHA256:x\n", "");
        List<Run> runs = release(workflow, bin, secret(keys.ssh("other")), Map.of());
        assertNotEquals(0, runs.getFirst().code(), runs.getFirst().out());
        assertEquals("", remoteTags().strip());
    }

    @Test
    void aMessageFromTheBuildJobThatNamesAPackageIsNotSigned() throws Exception {
        String workflow = library();
        Path bin = fakeRelease("money 0.1.0\n\ningot-package: github.com/acme/payments\n", "");
        List<Run> runs = release(workflow, bin, secret(release), Map.of());
        assertNotEquals(0, runs.getFirst().code(), runs.getFirst().out());
        assertTrue(runs.getFirst().out().contains("names a package"), runs.getFirst().out());
        assertEquals("", remoteTags().strip());
    }

    @Test
    void theBuildJobFailsUnlessIngotReleaseCreatedExactlyOneTag() throws Exception {
        String workflow = library();
        Path bin = script(tmp.resolve("fake-bin/ingot"), "git tag v0.1.0\ngit tag v0.2.0\n").getParent();
        Job build = new Job(workflow, "build", repo.directory(), Map.of());
        build.path.add(bin.toString());
        Run two = build.step(BUILD, expressions("key", Map.of()));
        assertNotEquals(0, two.code(), two.out());
        assertTrue(two.out().contains("exactly one tag"), two.out());
        assertFalse(build.outputs().containsKey("tag"), "no tag is handed to the sign job");

        script(tmp.resolve("fake-bin/ingot"), "true\n");
        repo.git("tag", "-d", "v0.1.0", "v0.2.0");
        assertNotEquals(0, build.step(BUILD, expressions("key", Map.of())).code(), "no new tag fails too");
    }

    @Test
    void withoutTheSecretTheSignJobPrintsTheCommandsToRunLocally() throws Exception {
        String workflow = library();
        Job sign = new Job(workflow, "sign", tmp, Map.of());
        Run printed = sign.step(NO_KEY, expressions("", Map.of("tag", "", "message", "")));
        assertEquals(0, printed.code(), printed.out());
        assertTrue(printed.out().contains("  ingot release minor --yes --sign --package " + PACKAGE + "\n"), printed.out());
        assertTrue(printed.out().contains("  git switch main && git pull --ff-only\n"), printed.out());
    }

    @Test
    void theSignJobRunsNoIngotJdkOrBuild() throws Exception {
        String workflow = library();
        Steps sign = Steps.of(workflow, "sign");
        assertEquals(List.of(NO_KEY, "Checkout", SIGN, PUSH), List.copyOf(sign.steps.keySet()));
        assertFalse(sign.steps.values().stream().flatMap(s -> s.run().lines()).anyMatch(l -> l.strip().startsWith("ingot ")),
                "no step runs ingot; the no-key step only prints the command");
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
    private record Steps(Map<String, String> env, Map<String, Step> steps) {
        record Step(Map<String, String> env, String run) {}

        static Steps of(String workflow, String name) {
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
                } else {
                    body.stream().filter(l -> l.startsWith("        run: ")).findFirst()
                            .ifPresent(l -> script.append(l.substring("        run: ".length())).append('\n'));
                }
                steps.put(stepName, new Step(map(body, body.indexOf("        env:"), 10), script.toString()));
            }
            return new Steps(env, steps);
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
