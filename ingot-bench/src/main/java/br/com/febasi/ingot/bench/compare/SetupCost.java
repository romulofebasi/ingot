package br.com.febasi.ingot.bench.compare;

import br.com.febasi.ingot.bench.net.PrivateRegistry;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Measures the setup cost of ADR-0011 rule 2 (ING-25) by running scripted steps and counting
 * what each one changes, so no number in docs/benchmarks.md is counted by hand.
 *
 * <p>A task is a directory {@code scripts/compare/setup/<tool>/<task>/} with:
 *
 * <ul>
 *   <li>{@code base.sh} (optional, not counted): the starting point, for example a project
 *       that builds but does not use the library yet, and the git credentials a developer
 *       already has.
 *   <li>{@code NN-<name>.sh}: one step each, run in order in {@code $PROJECT}. A header names
 *       it ({@code # step: ...}), says who does it ({@code # kind: edit} for a change a person
 *       types, {@code command} for a command a person runs, {@code manual} for something done
 *       outside the machine, such as creating a token on a web page) and, when the step
 *       needs a new credential, names it ({@code # secret: ...}).
 *   <li>{@code verify.sh} (not counted): proves the setup works, for example by building the
 *       consumer against the private registry. A setup that does not verify is reported as
 *       such.
 * </ul>
 *
 * <p>Around each step the files under {@code $HOME} and {@code $PROJECT} are compared:
 * files created, modified and deleted, and lines added and removed as a line diff would
 * count them, blank lines excluded. Build outputs, caches and {@code .git} are not
 * configuration and are skipped, and so is {@code ~/.git-credentials}: the credential a
 * developer already has for the git host, which the credential store rewrites when it is
 * used. After the last step, every file the steps touched that holds the token is listed: a
 * credential written to disk.
 */
public final class SetupCost {
    /** What one step changed. Paths under {@code $HOME} start with {@code ~/}; others are relative to {@code $PROJECT}. */
    public record Step(String file, String name, String kind, String secret, int filesCreated, int filesModified, int filesDeleted,
            int linesAdded, int linesRemoved, List<String> files) {}

    /** All steps of one task, whether the result works, and where the token ended up. */
    public record Task(String tool, String task, List<Step> steps, boolean verified, String verifyOutput, List<String> filesHoldingToken) {
        /** New credentials the steps ask for. */
        public int secrets() {
            return (int) steps.stream().filter(s -> s.secret() != null).count();
        }
    }

    record LineDiff(int added, int removed) {}

    /** Files that tools rewrite on their own: the credential store saves the credentials it used. */
    private static final Set<String> SKIPPED_FILES = Set.of(".git-credentials");

    /** Directories that hold outputs, caches or repositories, never configuration. */
    private static final Set<String> SKIPPED = Set.of(".git", "build", "target", ".ingot", "repository", "caches", "daemon", "native",
            "wrapper", "jdks", ".tmp", "kotlin-profile", "workers", "notifications", ".kotlin");

    private SetupCost() {}

    static Task runTask(String tool, Path taskDir, Path sandbox, Map<String, String> env, String token) throws IOException {
        Path home = Path.of(env.get("HOME"));
        Path project = Path.of(env.get("PROJECT"));
        Files.createDirectories(home);
        Files.createDirectories(project);
        String task = taskDir.getFileName().toString();
        Path base = taskDir.resolve("base.sh");
        if (Files.isRegularFile(base)) {
            Proc.Result r = Proc.run(sandbox, env, List.of("sh", base.toString()));
            if (r.exitCode() != 0) {
                return new Task(tool, task, List.of(), false, "base.sh failed:\n" + tail(r.output()), List.of());
            }
        }
        List<Path> scripts;
        try (Stream<Path> s = Files.list(taskDir)) {
            scripts = s.filter(p -> p.getFileName().toString().matches("\\d+-.*\\.sh")).sorted().toList();
        }
        List<Step> steps = new ArrayList<>();
        for (Path script : scripts) {
            Map<String, String> header = header(script);
            Map<String, String> before = snapshot(home, project);
            Proc.Result r = Proc.run(project, env, List.of("sh", script.toString()));
            if (r.exitCode() != 0) {
                return new Task(tool, task, steps, false, script.getFileName() + " failed:\n" + tail(r.output()), List.of());
            }
            Map<String, String> after = snapshot(home, project);
            steps.add(step(script, header, before, after));
        }
        Map<String, String> last = snapshot(home, project);
        Set<String> touched = new java.util.HashSet<>();
        steps.forEach(st -> touched.addAll(st.files()));
        List<String> holding = last.entrySet().stream().filter(e -> touched.contains(e.getKey()) && e.getValue().contains(token))
                .map(Map.Entry::getKey).sorted().toList();
        Path verify = taskDir.resolve("verify.sh");
        boolean verified = true;
        String output = "";
        if (Files.isRegularFile(verify)) {
            Proc.Result r = Proc.run(project, env, List.of("sh", verify.toString()));
            verified = r.exitCode() == 0;
            output = tail(r.output());
        }
        return new Task(tool, task, steps, verified, output, holding);
    }

    private static String tail(String s) {
        return s.length() <= 4000 ? s : "..." + s.substring(s.length() - 4000);
    }

    private static Map<String, String> header(Path script) throws IOException {
        Map<String, String> h = new LinkedHashMap<>();
        for (String line : Files.readAllLines(script, StandardCharsets.UTF_8)) {
            if (!line.startsWith("#")) {
                break;
            }
            String body = line.substring(1).strip();
            int colon = body.indexOf(':');
            if (colon > 0) {
                h.put(body.substring(0, colon).strip(), body.substring(colon + 1).strip());
            }
        }
        if (!h.containsKey("step") || !Set.of("edit", "command", "manual").contains(h.get("kind"))) {
            throw new IllegalArgumentException(script + " needs '# step: <name>' and '# kind: edit|command|manual' headers");
        }
        return h;
    }

    private static Step step(Path script, Map<String, String> header, Map<String, String> before, Map<String, String> after) {
        int created = 0;
        int modified = 0;
        int deleted = 0;
        int added = 0;
        int removed = 0;
        List<String> files = new ArrayList<>();
        Set<String> names = new java.util.TreeSet<>(before.keySet());
        names.addAll(after.keySet());
        for (String name : names) {
            String a = before.get(name);
            String b = after.get(name);
            if (a != null && a.equals(b)) {
                continue;
            }
            if (a == null) {
                created++;
            } else if (b == null) {
                deleted++;
            } else {
                modified++;
            }
            LineDiff d = diff(a == null ? List.of() : a.lines().toList(), b == null ? List.of() : b.lines().toList());
            added += d.added();
            removed += d.removed();
            files.add(name);
        }
        return new Step(script.getFileName().toString(), header.get("step"), header.get("kind"), header.get("secret"), created, modified,
                deleted, added, removed, files);
    }

    /** Lines added and removed between two versions, as a line diff counts them; blank lines are ignored. */
    static LineDiff diff(List<String> before, List<String> after) {
        List<String> a = before.stream().map(String::stripTrailing).filter(s -> !s.isBlank()).toList();
        List<String> b = after.stream().map(String::stripTrailing).filter(s -> !s.isBlank()).toList();
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        int common = lcs[0][0];
        return new LineDiff(b.size() - common, a.size() - common);
    }

    /** The text files under {@code home} (as {@code ~/...}) and {@code project}, outputs and caches skipped. */
    static Map<String, String> snapshot(Path home, Path project) throws IOException {
        Map<String, String> files = new TreeMap<>();
        walk(project, project, "", files);
        if (!project.startsWith(home)) {
            walk(home, home, "~/", files);
        }
        return files;
    }

    private static void walk(Path root, Path relativeTo, String prefix, Map<String, String> files) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(root)) {
                    return FileVisitResult.CONTINUE;
                }
                String name = dir.getFileName().toString();
                // A project's .gradle holds the configuration cache; ~/.gradle holds gradle.properties.
                boolean projectGradle = name.equals(".gradle") && (prefix.isEmpty() || !dir.getParent().equals(root));
                return SKIPPED.contains(name) || projectGradle ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile() && !SKIPPED_FILES.contains(file.getFileName().toString())) {
                    files.put(prefix + relativeTo.relativize(file).toString().replace('\\', '/'), text(file));
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String text(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return "binary " + Fixture.digest("SHA-256", bytes);
        }
    }

    // ---------------------------------------------------------------- command line

    record Options(Path steps, Path work, Path out, Path javaHome, Path maven39, Path maven4, Path gradle, Path ingot, Path pluginJar,
            Path coreJar, Path extensionJar, String ingotVersion) {}

    public static void main(String[] args) {
        try {
            run(parse(args));
        } catch (IllegalArgumentException e) {
            System.err.println("ingot-setup-cost: " + e.getMessage());
            System.exit(2);
        } catch (IOException | RuntimeException e) {
            System.err.println("ingot-setup-cost: " + e);
            System.exit(1);
        }
    }

    /** Takes the tool locations scripts/compare.sh passes to both runners; options of the speed runner are ignored. */
    static Options parse(String[] args) {
        Map<String, String> v = new LinkedHashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                throw new IllegalArgumentException("expected --option value, got " + args[i]);
            }
            v.put(args[i].substring(2), args[i + 1]);
        }
        for (String required : List.of("steps", "work", "out", "maven39", "maven4", "gradle", "ingot", "plugin-jar", "core-jar",
                "extension-jar", "ingot-version")) {
            if (!v.containsKey(required)) {
                throw new IllegalArgumentException("--" + required + " is required");
            }
        }
        return new Options(p(v.get("steps")), p(v.get("work")), p(v.get("out")), p(v.getOrDefault("java-home", System.getProperty("java.home"))),
                p(v.get("maven39")), p(v.get("maven4")), p(v.get("gradle")), p(v.get("ingot")), p(v.get("plugin-jar")), p(v.get("core-jar")),
                p(v.get("extension-jar")), v.get("ingot-version"));
    }

    private static Path p(String s) {
        return Path.of(s).toAbsolutePath().normalize();
    }

    static void run(Options o) throws IOException {
        Fixture.delete(o.work());
        Files.createDirectories(o.work());
        Path seeds = o.work().resolveSibling("seed");
        Seeds.ensure(o.maven39(), seeds.resolve("maven-3.9"), o.javaHome(), o.extensionJar(), o.ingotVersion(), o.work());
        Seeds.ensure(o.maven4(), seeds.resolve("maven-4"), o.javaHome(), o.extensionJar(), o.ingotVersion(), o.work());
        Path pluginRepo = o.work().resolve("plugin-repository");
        ToolRepository.writePluginRepository(pluginRepo, o.pluginJar(), o.coreJar(), o.ingotVersion());
        Path emptyCentral = Files.createDirectories(o.work().resolve("central-empty"));
        Path globalSettings = o.work().resolve("global-settings.xml");
        Files.writeString(globalSettings, Projects.mavenGlobalSettings(emptyCentral.toUri().toString()), StandardCharsets.UTF_8);
        GitRunner git = new GitRunner();

        List<Task> tasks = new ArrayList<>();
        List<Path> toolDirs;
        try (Stream<Path> s = Files.list(o.steps())) {
            toolDirs = s.filter(Files::isDirectory).sorted().toList();
        }
        for (Path toolDir : toolDirs) {
            List<Path> taskDirs;
            try (Stream<Path> s = Files.list(toolDir)) {
                taskDirs = s.filter(Files::isDirectory).sorted().toList();
            }
            for (Path taskDir : taskDirs) {
                String tool = toolDir.getFileName().toString();
                String task = taskDir.getFileName().toString();
                Path sandbox = o.work().resolve(tool).resolve(task);
                Files.createDirectories(sandbox);
                String token = token();
                Path server = sandbox.resolve("server");
                Fixture.write(server.resolve("maven"), server.resolve("git"), 1, git);
                git.check(server, List.of("init", "--quiet", "--bare", server.resolve("git/" + Fixture.GIT_OWNER + "/lib-r.git").toString()));
                try (PrivateRegistry registry = PrivateRegistry.start(server.resolve("maven"), server.resolve("git"), token)) {
                    String url = "http://127.0.0.1:" + registry.port();
                    Path home = sandbox.resolve("home");
                    existingHome(home, url, token, seeds);
                    Map<String, String> env = new LinkedHashMap<>();
                    env.put("HOME", home.toString());
                    env.put("WORKSPACE", sandbox.resolve("workspace").toString());
                    env.put("PROJECT", sandbox.resolve("workspace").resolve(task.equals("first-release") ? "lib-r" : "app").toString());
                    env.put("TOKEN", token);
                    env.put("REGISTRY_URL", url);
                    env.put("MAVEN_URL", url + "/maven");
                    env.put("GIT_HOST", Fixture.GIT_HOST);
                    env.put("JAVA_HOME", o.javaHome().toString());
                    env.put("PATH", o.javaHome().resolve("bin") + java.io.File.pathSeparator + System.getenv("PATH"));
                    env.put("MAVEN_HOME_39", o.maven39().toString());
                    env.put("MAVEN_HOME_4", o.maven4().toString());
                    env.put("GRADLE_HOME", o.gradle().toString());
                    env.put("INGOT", o.ingot().toString());
                    env.put("INGOT_VERSION", o.ingotVersion());
                    env.put("PLUGIN_REPO_URL", pluginRepo.toUri().toString());
                    env.put("EXTENSION_REPO", seeds.resolve("maven-3.9").toString());
                    // Harness, not setup: Maven Central is an empty local mirror (see Projects.mavenGlobalSettings).
                    env.put("MAVEN_ARGS", "-B -gs " + globalSettings);
                    env.put("GIT_CONFIG_NOSYSTEM", "1");
                    env.put("GIT_TERMINAL_PROMPT", "0");
                    // The JVM takes user.home from the account, not from $HOME: point every tool at the sandbox.
                    env.put("MAVEN_OPTS", "-Duser.home=" + home);
                    env.put("GRADLE_USER_HOME", home.resolve(".gradle").toString());
                    env.put("INGOT_HOME", home.resolve(".ingot").toString());
                    System.err.println("setup: " + tool + " " + task);
                    Task t = runTask(tool, taskDir, sandbox, env, token);
                    tasks.add(t);
                    Proc.run(sandbox, env, List.of(o.gradle().resolve("bin/gradle").toString(), "--stop", "-q"));
                    if (!t.verified()) {
                        System.err.println("setup: " + tool + " " + task + " did not verify:\n" + t.verifyOutput());
                    }
                }
                // Keep the counted files and the JSON; the caches are large and regenerated on every run.
                Fixture.delete(sandbox.resolve("home/.m2/repository"));
                Fixture.delete(sandbox.resolve("home/.gradle/caches"));
                Fixture.delete(sandbox.resolve("home/.ingot"));
            }
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.setup/1");
        doc.put("timestamp", Instant.now().toString());
        doc.put("steps", o.steps().toString());
        List<Object> list = new ArrayList<>();
        for (Task t : tasks) {
            list.add(json(t));
        }
        doc.put("tasks", list);
        Files.createDirectories(o.out().getParent());
        Files.writeString(o.out(), Json.write(doc), StandardCharsets.UTF_8);
        System.err.println("wrote " + o.out());
        System.out.print(table(tasks));
        if (tasks.stream().anyMatch(t -> !t.verified())) {
            throw new IllegalStateException("a setup did not verify; see " + o.out());
        }
    }

    private static String token() {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        return "bench_" + HexFormat.of().formatHex(random);
    }

    /**
     * What a developer's machine already has before any setup, and what every tool shares:
     * git credentials for the private host (a credential helper), the tools' own plugins in
     * their caches. The host rewrite is part of the harness: it sends the invalid host to
     * the local server.
     */
    private static void existingHome(Path home, String url, String token, Path seeds) throws IOException {
        Files.createDirectories(home);
        Files.writeString(home.resolve(".git-credentials"), "http://bench:" + token + "@" + url.substring("http://".length()) + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(home.resolve(".gitconfig"), "[url \"" + url + "/git/\"]\n\tinsteadOf = https://" + Fixture.GIT_HOST + "/\n"
                + "[credential]\n\thelper = store\n[user]\n\tname = Developer\n\temail = developer@example.invalid\n"
                + "[init]\n\tdefaultBranch = main\n", StandardCharsets.UTF_8);
        Path repo = home.resolve(".m2/repository");
        Proc.copyTree(seeds.resolve("maven-3.9"), repo);
        boolean mac = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");
        List<String> merge = new ArrayList<>(List.of("cp"));
        if (mac) {
            merge.add("-c");
        }
        merge.addAll(List.of("-R", seeds.resolve("maven-4") + "/.", repo.toString()));
        Proc.check(home, Map.of(), merge);
        // The seeds carry the Ingot extension for the speed runs; a developer installs it as a setup step.
        Fixture.delete(repo.resolve("br/com/febasi/ingot"));
        Files.createDirectories(home.resolve(".gradle"));
    }

    private static Map<String, Object> json(Task t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tool", t.tool());
        m.put("task", t.task());
        m.put("verified", t.verified());
        m.put("steps", t.steps().size());
        m.put("secrets", t.secrets());
        m.put("filesTouched", filesTouched(t));
        m.put("linesAdded", t.steps().stream().mapToInt(Step::linesAdded).sum());
        m.put("linesRemoved", t.steps().stream().mapToInt(Step::linesRemoved).sum());
        m.put("handLinesAdded", t.steps().stream().filter(s -> s.kind().equals("edit")).mapToInt(Step::linesAdded).sum());
        m.put("filesHoldingToken", t.filesHoldingToken());
        List<Object> steps = new ArrayList<>();
        for (Step s : t.steps()) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("script", s.file());
            sm.put("step", s.name());
            sm.put("kind", s.kind());
            sm.put("secret", s.secret());
            sm.put("filesCreated", s.filesCreated());
            sm.put("filesModified", s.filesModified());
            sm.put("filesDeleted", s.filesDeleted());
            sm.put("linesAdded", s.linesAdded());
            sm.put("linesRemoved", s.linesRemoved());
            sm.put("files", s.files());
            steps.add(sm);
        }
        m.put("stepDetails", steps);
        m.put("verifyOutput", t.verifyOutput());
        return m;
    }

    private static int filesTouched(Task t) {
        Set<String> files = new java.util.TreeSet<>();
        t.steps().forEach(s -> files.addAll(s.files()));
        return files.size();
    }

    static String table(List<Task> tasks) {
        StringBuilder sb = new StringBuilder(
                "| Tool | Task | Steps | Manual | Commands | Files touched | Lines added (by hand) | Lines removed | Secrets | Files holding the token | Verified |\n");
        sb.append("| :-- | :-- | --: | --: | --: | --: | --: | --: | --: | :-- | :-- |\n");
        for (Task t : tasks) {
            long manual = t.steps().stream().filter(s -> s.kind().equals("manual")).count();
            long commands = t.steps().stream().filter(s -> s.kind().equals("command")).count();
            int added = t.steps().stream().mapToInt(Step::linesAdded).sum();
            int hand = t.steps().stream().filter(s -> s.kind().equals("edit")).mapToInt(Step::linesAdded).sum();
            int removed = t.steps().stream().mapToInt(Step::linesRemoved).sum();
            sb.append("| ").append(t.tool()).append(" | ").append(t.task()).append(" | ").append(t.steps().size()).append(" | ").append(manual)
                    .append(" | ").append(commands).append(" | ").append(filesTouched(t)).append(" | ").append(added).append(" (")
                    .append(hand).append(") | ").append(removed).append(" | ").append(t.secrets()).append(" | ")
                    .append(t.filesHoldingToken().isEmpty() ? "none" : String.join(", ", t.filesHoldingToken())).append(" | ")
                    .append(t.verified() ? "yes" : "no").append(" |\n");
        }
        return sb.toString();
    }
}
