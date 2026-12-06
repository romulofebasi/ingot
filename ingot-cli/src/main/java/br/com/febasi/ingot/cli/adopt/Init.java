package br.com.febasi.ingot.cli.adopt;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.cli.ide.GitIgnore;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code ingot init} (ING-67, ADR-0029): detects the build from its files, and proposes the
 * whole setup as a unified diff: {@code ingot.toml} (with a workspace for a multi-project
 * build), the Gradle settings plugin or the Maven core extension, and {@code .gitignore}
 * entries. It is a dry run unless {@code --yes}. It never runs the build, never edits
 * dependencies, refuses a file it cannot edit with certainty (and prints what to add instead),
 * refuses to edit a tracked file with uncommitted changes unless {@code --force}, and ends with
 * the offline {@code ingot doctor}.
 */
public final class Init {
    /**
     * Whether {@code pluginManagement} gets {@code mavenCentral()} by default: needed while the
     * Gradle Plugin Portal review of the plugin is pending (docs/gradle-plugin.md#getting-the-plugin).
     * Once the Portal lists it, set this to {@code false} and drop {@code --no-plugin-repository}.
     */
    public static final boolean PLUGIN_REPOSITORY = true;

    private static final String SCHEMA_URL =
            "https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json";

    private static final Pattern JITPACK_GRADLE = Pattern.compile("[\"']com\\.github\\.([\\w-]+):([\\w.-]+):([^\"'\\s]+)[\"']");
    private static final Pattern DEPENDENCY = Pattern.compile("(?s)<dependency>(.*?)</dependency>");
    private static final Pattern GIT_REPOSITORY = Pattern.compile(
            "gitRepository\\s*\\(\\s*(?:uri\\s*\\(\\s*)?[\"']([^\"']+)[\"']\\s*\\)?\\s*\\)?\\s*\\{([^}]*)}");
    private static final Pattern PRODUCES = Pattern.compile("producesModule\\s*\\(\\s*[\"']([^\"':]+):([^\"']+)[\"']\\s*\\)");
    private static final Pattern HEX = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * What {@code ingot init} is asked to do.
     *
     * @param yes apply the changes instead of printing them only
     * @param force edit tracked files that have uncommitted changes
     * @param mode the build to set up, or {@code null} to detect it
     * @param pluginRepository add Maven Central to {@code pluginManagement} ({@link #PLUGIN_REPOSITORY})
     * @param single set up one package at the root, without a workspace for a multi-project build
     * @param library the library publishing kit ({@code --library}, ING-92), or {@code null}
     */
    public record Options(boolean yes, boolean force, BuildMode mode, boolean pluginRepository, boolean single,
            Library.Request library) {}

    /** A file to write: {@code before} is {@code null} for a new one. Paths are relative to the root, with {@code /}. */
    record Change(String file, String before, String after, String summary) {}

    /** A file that is not edited, and what to add to it by hand. */
    private record Manual(String file, String why, String where, String snippet) {}

    private final PrintStream out;
    private final GitRunner git;
    private final String version;
    private final Doctor doctor;

    /**
     * @param version the running Ingot version, written as the plugin and extension version
     * @param doctor the offline checks printed at the end
     */
    public Init(PrintStream out, GitRunner git, String version, Doctor doctor) {
        this.out = out;
        this.git = git;
        this.version = version;
        this.doctor = doctor;
    }

    /**
     * Runs {@code ingot init} in {@code dir}: 0, or 1 when a build file is left for a manual edit
     * (the other files are still applied). Failures the user can act on are {@link IngotException}s.
     */
    public int run(Path dir, Options o) {
        Library library = o.library() == null ? null : new Library(git, version, o.library());
        // Asked first: every piece of the kit names the package path.
        Library.Target target = library == null ? null : library.target(dir);
        BuildMode mode = o.mode() != null ? o.mode() : BuildMode.detect(dir);
        Detection d = Detection.read(dir, mode);
        boolean hasManifest = Files.isRegularFile(dir.resolve(ManifestParser.FILE_NAME));
        List<Change> changes = new ArrayList<>();
        List<Manual> manuals = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        buildFiles(dir, d, o, changes, manuals);
        Library.Plan kit = null;
        if (hasManifest) {
            if (library != null) {
                kit = library.plan(dir, target, d, Detection.read(dir.resolve(ManifestParser.FILE_NAME)));
            }
            if (changes.isEmpty() && manuals.isEmpty() && (kit == null || kit.changes().isEmpty())) {
                out.println("nothing to change: " + dir + (mode == BuildMode.GRADLE || mode == BuildMode.MAVEN
                        ? " is set up for " + mode.label() + " with Ingot" : " has an " + ManifestParser.FILE_NAME)
                        + (kit == null ? "" : " and the library kit"));
                if (kit != null) {
                    out.println();
                    kit.report().forEach(out::println);
                }
                doctor(dir);
                return 0;
            }
            notes.add(ManifestParser.FILE_NAME + " exists and is kept; only the build files" + (kit == null ? "" : " and the library kit")
                    + " are proposed");
        } else {
            changes.addAll(0, manifests(dir, d, o, manuals, notes));
            gitignore(dir, mode).ifPresent(changes::add);
            if (library != null) {
                String proposed = changes.stream().filter(c -> c.file().equals(ManifestParser.FILE_NAME)).map(Change::after).findFirst()
                        .orElseThrow();
                kit = library.plan(dir, target, d, proposed);
            }
        }
        if (kit != null) {
            changes.addAll(kit.changes());
        }

        header(d, o.mode() != null);
        notes.forEach(n -> out.println("note: " + n));
        out.println();
        for (Change c : changes) {
            out.print(UnifiedDiff.of(c.file(), c.before(), c.after()));
        }
        for (Manual m : manuals) {
            out.println((m.file().equals(ManifestParser.FILE_NAME) ? "not proposed: the workspace" : "not edited: " + m.file())
                    + ", because " + m.why() + ". Add by hand, " + m.where() + ":");
            m.snippet().lines().forEach(l -> out.println(l.isEmpty() ? "" : "    " + l));
        }
        List<String> hints = hints(dir, d);
        hints.forEach(out::println);
        if (kit != null) {
            out.println();
            kit.report().forEach(out::println);
        }
        if (!changes.isEmpty() || !manuals.isEmpty()) {
            out.println();
        }
        int width = changes.stream().mapToInt(c -> c.file().length()).max().orElse(0);
        for (Change c : changes) {
            out.println(String.format(Locale.ROOT, "%-" + width + "s  %s", c.file(), c.summary()));
        }
        long refused = manuals.stream().filter(m -> !m.file().equals(ManifestParser.FILE_NAME)).count();
        String manual = refused == 0 ? "" : "; " + refused + (refused == 1 ? " build file needs" : " build files need")
                + " the edit shown above by hand";
        String again = "ingot init " + (library == null ? "" : "--library ") + "--yes";
        if (changes.isEmpty()) {
            out.println("nothing to change automatically" + manual);
        } else if (o.yes()) {
            apply(dir, changes, o.force());
            out.println("applied " + changes.size() + (changes.size() == 1 ? " file" : " files") + manual
                    + (library == null ? "" : "; nothing was pushed, tagged or published"));
        } else {
            out.println("dry run: " + changes.size() + (changes.size() == 1 ? " file" : " files")
                    + " would change" + manual + "; run `" + again + "` with the same options to apply");
        }
        doctor(dir);
        // A build file left for a manual edit fails the command, so a script or CI job notices it.
        return refused == 0 ? 0 : 1;
    }

    private void header(Detection d, boolean chosen) {
        String build = switch (d.mode) {
            case GRADLE -> "Gradle (" + (d.groovy ? "Groovy" : "Kotlin") + " DSL), " + d.settings;
            case MAVEN -> "Maven, pom.xml";
            case STANDALONE -> "standalone, src/main/java without build files";
            case NONE -> "no build files";
        };
        out.println((chosen ? "mode (--mode): " : "detected: ") + build);
        fact("name", d.name, d.name.value());
        fact("java", d.java, PackageInfo.DEFAULT_JAVA);
        fact("module", d.module, null);
    }

    private void fact(String key, Detection.Fact f, String otherwise) {
        String value = f.value() != null ? f.value() : otherwise;
        StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "  %-7s %s", key, value == null ? "(not set)" : value));
        if (f.value() != null && !f.source().isEmpty()) {
            line.append(" (").append(f.source()).append(')');
        } else if (value != null) {
            line.append(" (the default)");
        }
        if (f.computed() != null) {
            line.append("; computed by the build: ").append(f.computed()).append(", so it is not read. Set [package] ").append(key)
                    .append(" by hand");
        }
        out.println(line);
    }

    // The build files

    private void buildFiles(Path dir, Detection d, Options o, List<Change> changes, List<Manual> manuals) {
        if (d.mode == BuildMode.GRADLE) {
            Path file = dir.resolve(d.settings);
            if (!Files.isRegularFile(file)) {
                changes.add(new Change(d.settings, null, GradleSettings.newFile(d.groovy, version, o.pluginRepository(), d.name.value()),
                        "new: the plugin " + GradleSettings.PLUGIN + " " + version
                                + (o.pluginRepository() ? ", Maven Central in pluginManagement" : "")));
                return;
            }
            String text = Detection.read(file);
            GradleSettings.Edit e = GradleSettings.edit(text, d.groovy, version, o.pluginRepository());
            if (e.refused()) {
                manuals.add(new Manual(d.settings, e.refusal(), "at the top of " + d.settings + " (pluginManagement first, then"
                        + " plugins, before any other statement; lines go into the blocks that exist)", e.snippet()));
            } else if (e.text() != null) {
                changes.add(new Change(d.settings, text, e.text(), String.join(", ", e.changes())));
            }
        } else if (d.mode == BuildMode.MAVEN) {
            Path file = dir.resolve(MavenExtensions.FILE);
            if (!Files.isRegularFile(file)) {
                changes.add(new Change(MavenExtensions.FILE, null, MavenExtensions.newFile(version),
                        "new: the extension " + MavenExtensions.ARTIFACT + " " + version));
                return;
            }
            String text = Detection.read(file);
            GradleSettings.Edit e = MavenExtensions.edit(text, version);
            if (e.refused()) {
                manuals.add(new Manual(MavenExtensions.FILE, e.refusal(), "inside <extensions>", e.snippet()));
            } else if (e.text() != null) {
                changes.add(new Change(MavenExtensions.FILE, text, e.text(), String.join(", ", e.changes())));
            }
        }
    }

    // The manifests

    private List<Change> manifests(Path dir, Detection d, Options o, List<Manual> manuals, List<String> notes) {
        List<Change> changes = new ArrayList<>();
        String java = d.java.value() != null ? d.java.value() : PackageInfo.DEFAULT_JAVA;
        String workspace = null;
        List<Detection.Member> members = List.of();
        if (d.membersProblem != null) {
            notes.add("multi-project build: " + d.membersProblem + ". No workspace is proposed; add [workspace] by hand if the"
                    + " subprojects are Ingot packages (docs/manifest.md#workspace)");
        } else if (!d.members.isEmpty() && o.single()) {
            notes.add("multi-project build: --single keeps one package at the root; no workspace is proposed");
        } else if (!d.members.isEmpty()) {
            members = d.members;
            String problem = membersProblem(dir, members);
            Optional<String> repository = problem == null ? repository(dir) : Optional.empty();
            String list = String.join(", ", members.stream().map(Detection.Member::dir).toList());
            if (problem == null && repository.isEmpty()) {
                problem = "the repository path cannot be told from the git remote origin";
            }
            if (problem != null) {
                manuals.add(new Manual(ManifestParser.FILE_NAME, problem, "with the repository path the members are published"
                        + " from, then an ingot.toml in each member (docs/manifest.md#workspace)",
                        workspace("<repository path, for example github.com/acme/mono>", members)));
                members = List.of();
            } else {
                workspace = workspace(repository.get(), members);
                out.println("workspace: the build has " + members.size() + (members.size() == 1 ? " subproject, " : " subprojects, ")
                        + list + "; each becomes a member with its own ingot.toml. Check the list in the diff below;"
                        + " --single sets up the root alone");
            }
        }
        changes.add(new Change(ManifestParser.FILE_NAME, null, manifest(d.name.value(), d.module.value(), java, workspace, true),
                "new: package " + d.name.value() + ", java " + java + (workspace == null ? "" : ", workspace of " + members.size()
                        + (members.size() == 1 ? " member" : " members"))));
        for (Detection.Member m : members) {
            String file = m.dir() + "/" + ManifestParser.FILE_NAME;
            if (Files.exists(dir.resolve(file))) {
                notes.add(file + " exists and is kept");
                continue;
            }
            String memberJava = m.java().value() != null ? m.java().value() : java;
            changes.add(new Change(file, null, manifest(m.name().value(), m.module().value(), memberJava, null, false),
                    "new: workspace member " + m.name().value() + ", java " + memberJava));
        }
        return changes;
    }

    /** Why these members cannot form a workspace, or {@code null}. */
    private static String membersProblem(Path dir, List<Detection.Member> members) {
        for (Detection.Member m : members) {
            String unsafe = PackagePath.subdirectoryProblem(m.dir());
            if (unsafe != null) {
                return "the member " + m.dir() + " is not a valid subdirectory: " + unsafe;
            }
            if (link(dir, m.dir()) != null) {
                return "the member directory " + m.dir() + " is, or is under, a symbolic link (" + link(dir, m.dir())
                        + "), and a workspace member cannot be one";
            }
            if (!Files.isDirectory(dir.resolve(m.dir()))) {
                return "the member directory " + m.dir() + " does not exist";
            }
            for (Detection.Member other : members) {
                if (other != m && other.dir().startsWith(m.dir() + "/")) {
                    return "the member " + other.dir() + " is inside the member " + m.dir() + ", and a workspace cannot nest members";
                }
            }
        }
        return null;
    }

    private static String workspace(String repository, List<Detection.Member> members) {
        return "[workspace]\nrepository = \"" + repository + "\"\nmembers = ["
                + String.join(", ", members.stream().map(m -> "\"" + m.dir() + "\"").toList()) + "]\n";
    }

    /** The manifest {@code ingot init} writes; {@code workspace} is a {@code [workspace]} table or {@code null}. */
    static String manifest(String name, String module, String java, String workspace, boolean examples) {
        StringBuilder sb = new StringBuilder("#:schema " + SCHEMA_URL + "\n\n[package]\nname = \"" + name + "\"\n");
        if (module != null) {
            sb.append("module = \"").append(module).append("\"\n");
        }
        sb.append("java = \"").append(java).append("\"\n");
        if (workspace != null) {
            sb.append('\n').append(workspace);
        }
        sb.append("\n[dependencies]\n");
        if (examples) {
            sb.append("# \"github.com/owner/repo\" = \"1.0.0\"\n# \"maven:group:artifact\" = \"1.0.0\"\n");
        }
        return sb.toString();
    }

    /** The repository path of the git remote {@code origin}, read from the configuration without contacting it. */
    private Optional<String> repository(Path dir) {
        try {
            GitRunner.Result r = git.run(dir, List.of("config", "--get", "remote.origin.url"));
            if (r.exitCode() != 0) {
                return Optional.empty();
            }
            return repositoryPath(r.out().strip()).filter(p -> PackagePath.problem(p) == null);
        } catch (IngotException e) {
            return Optional.empty();
        }
    }

    /** The package path of a git URL: {@code https://user@github.com/acme/mono.git} is {@code github.com/acme/mono}. */
    static Optional<String> repositoryPath(String url) {
        String host;
        String path;
        int scheme = url.indexOf("://");
        if (scheme > 0) {
            String rest = url.substring(scheme + 3);
            int slash = rest.indexOf('/');
            if (slash < 0) {
                return Optional.empty();
            }
            String authority = rest.substring(0, slash);
            host = authority.substring(authority.lastIndexOf('@') + 1).replaceFirst(":\\d*$", "");
            path = rest.substring(slash + 1);
        } else {
            int colon = url.indexOf(':');
            if (colon <= 0 || url.indexOf('/') >= 0 && url.indexOf('/') < colon) {
                return Optional.empty();
            }
            String authority = url.substring(0, colon);
            host = authority.substring(authority.lastIndexOf('@') + 1);
            path = url.substring(colon + 1);
        }
        path = path.replaceAll("/+$", "").replaceFirst("\\.git$", "");
        if (host.isEmpty() || path.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(host.toLowerCase(Locale.ROOT) + "/" + path);
    }

    // .gitignore

    private static Optional<Change> gitignore(Path dir, BuildMode mode) {
        String file = ".gitignore";
        Path path = dir.resolve(file);
        String before = Files.isRegularFile(path) ? Detection.read(path) : null;
        String after;
        String summary;
        if (mode == BuildMode.STANDALONE || mode == BuildMode.NONE) {
            Optional<String> proposed = GitIgnore.proposed(dir);
            if (proposed.isEmpty()) {
                return Optional.empty();
            }
            after = proposed.get();
            summary = "the files `ingot ide sync` writes";
        } else if (mode == BuildMode.MAVEN) {
            Set<String> lines = before == null ? Set.of() : new LinkedHashSet<>(before.lines().map(String::strip).toList());
            if (lines.contains(".ingot") || lines.contains(".ingot/") || lines.contains("/.ingot") || lines.contains("/.ingot/")) {
                return Optional.empty();
            }
            String existing = before == null ? "" : before;
            after = existing + (existing.isEmpty() ? "" : existing.endsWith("\n") ? "\n" : "\n\n")
                    + "# Written by the Ingot Maven extension on every build (docs/maven-extension.md#layout).\n/.ingot/\n";
            summary = "/.ingot/, which the Maven extension writes";
        } else {
            return Optional.empty();
        }
        return Optional.of(new Change(file, before, after, (before == null ? "new: " : "") + summary));
    }

    // Applying

    private void apply(Path dir, List<Change> changes, boolean force) {
        List<String> dirty = new ArrayList<>();
        for (Change c : changes) {
            Path target = dir.resolve(c.file());
            String link = link(dir, c.file());
            if (link != null) {
                throw new IngotException(dir.resolve(link) + " is a symbolic link; Ingot does not write through links, so nothing"
                        + " was written. Make the change to " + c.file() + " by hand");
            }
            boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
            if ((c.before() == null) == exists || exists && !c.before().equals(Detection.read(target))) {
                throw new IngotException(target + " changed while ingot init ran, so nothing was written; run it again");
            }
            if (c.before() != null && !force && dirty(dir, c.file())) {
                dirty.add(c.file());
            }
        }
        if (!dirty.isEmpty()) {
            throw new IngotException("not applied: " + String.join(", ", dirty) + (dirty.size() == 1 ? " has" : " have")
                    + " uncommitted changes. Commit or stash them first, so the edit can be reviewed on its own, or pass --force");
        }
        List<String> written = new ArrayList<>();
        for (Change c : changes) {
            try {
                write(dir.resolve(c.file()), c.after());
            } catch (IngotException e) {
                List<String> rest = changes.subList(changes.indexOf(c), changes.size()).stream().map(Change::file).toList();
                throw new IngotException(e.getMessage() + ". " + (written.isEmpty() ? "Nothing was written"
                        : "Already written: " + String.join(", ", written)) + "; not written: " + String.join(", ", rest), e);
            }
            written.add(c.file());
            out.println((c.before() == null ? "wrote " : "updated ") + c.file());
        }
    }

    /** The first path from {@code dir} to {@code file} (relative, with {@code /}) that is a symbolic link, or {@code null}. */
    private static String link(Path dir, String file) {
        Path p = dir;
        StringBuilder relative = new StringBuilder();
        for (String segment : file.split("/")) {
            p = p.resolve(segment);
            relative.append(relative.isEmpty() ? "" : "/").append(segment);
            if (Files.isSymbolicLink(p)) {
                return relative.toString();
            }
        }
        return null;
    }

    /**
     * Whether git tracks {@code file} and it has uncommitted changes. Outside a repository it is
     * not tracked; any other failure of git refuses the edit, since it cannot be told safe.
     */
    private boolean dirty(Path dir, String file) {
        String refused = "cannot tell whether " + file + " has uncommitted changes, so nothing was written";
        GitRunner.Result r;
        try {
            r = git.run(dir, List.of("status", "--porcelain", "--", file));
        } catch (IngotException e) {
            throw new IngotException(refused + ": " + e.getMessage() + ". Pass --force to edit it anyway", e);
        }
        if (r.exitCode() != 0) {
            if (r.stderr().contains("not a git repository")) {
                return false;
            }
            throw new IngotException(refused + ": git status failed: " + r.stderr().lines().findFirst().orElse("exit " + r.exitCode())
                    + ". Pass --force to edit it anyway");
        }
        return r.out().lines().anyMatch(l -> !l.isBlank() && !l.startsWith("??") && !l.startsWith("!!"));
    }

    /** Writes {@code text} to a temporary file next to {@code target} and moves it into place atomically. */
    private static void write(Path target, String text) {
        try {
            Path parent = target.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            // Created with the default permissions, which follow the umask, unlike a temporary file's 0600.
            Path tmp = Files.createFile(parent.resolve("." + target.getFileName() + "."
                    + Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong()) + ".ingot-init"));
            try {
                Files.writeString(tmp, text, StandardCharsets.UTF_8);
                PosixFileAttributeView from = Files.exists(target) ? Files.getFileAttributeView(target, PosixFileAttributeView.class) : null;
                if (from != null) {
                    Files.setPosixFilePermissions(tmp, from.readAttributes().permissions());
                }
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new IngotException("cannot write " + target + ": " + e.getMessage(), e);
        }
    }

    // Migration hints (ADR-0029, item 4): printed, never applied

    private List<String> hints(Path dir, Detection d) {
        List<String> hints = new ArrayList<>();
        for (String file : d.buildFiles) {
            String text = Detection.read(dir.resolve(file));
            if (file.endsWith("pom.xml")) {
                Matcher dep = DEPENDENCY.matcher(MavenExtensions.mask(text));
                while (dep.find()) {
                    Pom p = new Pom("<dependency>" + dep.group(1) + "</dependency>");
                    String group = p.get("dependency/groupId");
                    String artifact = p.get("dependency/artifactId");
                    String tag = p.get("dependency/version");
                    if (group != null && artifact != null && group.matches("com\\.github\\.[\\w-]+")) {
                        String path = "github.com/" + group.substring("com.github.".length()) + "/" + artifact;
                        hints.add(jitpack(file + ":" + line(text, dep.start()), group + ":" + artifact + (tag == null ? "" : ":" + tag), path,
                                tag, "a <dependency> on " + path.substring(0, path.lastIndexOf('/')).replace('/', '.') + ":" + artifact
                                        + " in its place, and the JitPack <repository> can go"));
                    }
                }
                continue;
            }
            String code = new Script(text).noComments;
            Matcher m = JITPACK_GRADLE.matcher(code);
            while (m.find()) {
                String path = "github.com/" + m.group(1) + "/" + m.group(2);
                hints.add(jitpack(file + ":" + line(text, m.start()), "com.github." + m.group(1) + ":" + m.group(2) + ":" + m.group(3),
                        path, m.group(3), "ingot(\"" + path + "\") in its place, and the JitPack repository can go"));
            }
            Matcher source = GIT_REPOSITORY.matcher(code);
            while (source.find()) {
                Optional<String> path = repositoryPath(source.group(1)).filter(p -> PackagePath.problem(p) == null);
                Matcher produces = PRODUCES.matcher(source.group(2));
                if (path.isEmpty() || !produces.find()) {
                    continue;
                }
                String coordinate = produces.group(1) + ":" + produces.group(2);
                String tag = null;
                for (String other : d.buildFiles) {
                    Matcher v = Pattern.compile("[\"']" + Pattern.quote(coordinate) + ":([^\"']+)[\"']").matcher(Detection.read(dir.resolve(other)));
                    if (v.find()) {
                        tag = v.group(1);
                        break;
                    }
                }
                hints.add("hint: " + file + ":" + line(text, source.start()) + " builds " + coordinate + " from the git repository "
                        + Doctor.redact(source.group(1)) + " (Gradle source dependencies). With Ingot:\n"
                        + "        ingot.toml   \"" + path.get() + "\" = " + requirement(tag) + "\n"
                        + "        build files  ingot(\"" + path.get() + "\") in place of \"" + coordinate + (tag == null ? "" : ":" + tag)
                        + "\", and the sourceControl block can go");
            }
        }
        return hints;
    }

    private static String jitpack(String where, String coordinate, String path, String tag, String build) {
        return "hint: " + where + " takes " + coordinate + " from JitPack. With Ingot:\n"
                + "        ingot.toml   \"" + path + "\" = " + requirement(tag) + "\n"
                + "        build file   " + build;
    }

    /** The requirement for a JitPack or Gradle version: a version, a commit, or a placeholder. */
    private static String requirement(String tag) {
        if (tag == null) {
            return "\"<version>\"";
        }
        Optional<Version> v = Version.tryParse(tag.startsWith("v") ? tag.substring(1) : tag);
        if (v.isPresent()) {
            return "\"" + v.get() + "\"";
        }
        if (HEX.matcher(tag).matches()) {
            return "{ rev = \"" + tag + "\" }";
        }
        return "\"<version>\" (" + tag + " is not a semantic version; pick a release tag)";
    }

    private static int line(String text, int offset) {
        int n = 1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    private void doctor(Path dir) {
        out.println();
        out.println("ingot doctor:");
        Doctor.text(doctor.checks(dir, false), out);
    }
}
