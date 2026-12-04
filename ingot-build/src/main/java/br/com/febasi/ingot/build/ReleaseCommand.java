package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.api.ApiChange;
import br.com.febasi.ingot.api.ApiDiff;
import br.com.febasi.ingot.api.Bump;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.manifest.WorkspaceInfo;
import br.com.febasi.ingot.trust.TrustInfo;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.version.Version;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * {@code ingot release} and {@code ingot api-diff} (ING-51, ADR-0021, docs/release.md). Both
 * compile, so like the standalone build the CLI creates this class by name and the native image
 * hands the command to a JVM (docs/native-image.md#what-runs-native-what-runs-on-a-jvm).
 *
 * <p>{@link #applyAsInt} takes the command and its arguments and returns the exit code: 0
 * success (a dry run included), 1 a failure (a refused release, a dirty tree, a build error),
 * 2 a usage error.
 */
public final class ReleaseCommand implements ToIntFunction<List<String>> {
    private static final int USAGE = 2;
    /** How many entries an annotated tag's message lists before it says how many more there are. */
    private static final int TAG_MESSAGE_ENTRIES = 100;

    private final PrintStream out;
    private final PrintStream err;
    private final Map<String, String> env;
    private final Path home;
    private final Path dir;
    private final Function<Path, Workspace> workspaces;
    private final GitRunner git;

    /**
     * @param home the Ingot home: the output cache and the Maven repository live there
     * @param dir the directory the command runs in
     * @param workspaces the project in a directory, with the git source the CLI configures
     */
    public ReleaseCommand(PrintStream out, PrintStream err, Map<String, String> env, Path home, Path dir,
            Function<Path, Workspace> workspaces, GitRunner git) {
        this.out = out;
        this.err = err;
        this.env = Map.copyOf(env);
        this.home = home;
        this.dir = dir;
        this.workspaces = workspaces;
        this.git = git;
    }

    private static final class Usage extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Usage(String message) {
            super(message);
        }
    }

    @Override
    public int applyAsInt(List<String> argv) {
        try {
            String command = argv.getFirst();
            List<String> args = new ArrayList<>(argv.subList(1, argv.size()));
            String member = value(args, "--member");
            return switch (command) {
                case "api-diff" -> apiDiff(args, member);
                case "release" -> release(args, member);
                default -> throw new Usage("unknown command \"" + command + "\"");
            };
        } catch (Usage e) {
            err.println("ingot: " + e.getMessage());
            err.println("Run `ingot --help` for usage.");
            return USAGE;
        } catch (IngotException e) {
            err.println("error: " + e.getMessage());
            return 1;
        } catch (RuntimeException e) {
            err.println("error: " + e.getMessage() + " (" + e.getClass().getSimpleName() + ")");
            return 1;
        }
    }

    // ingot api-diff -------------------------------------------------------------------------------

    private int apiDiff(List<String> args, String member) {
        Set<String> options = options(args, Set.of("--json", "--offline"));
        if (args.size() != 2) {
            throw new Usage("api-diff needs two versions: ingot api-diff <from> <to> (a tag, a version, a commit, or a jar)");
        }
        long start = System.nanoTime();
        Optional<ApiBuilds.Target> target = ApiBuilds.target(git, dir, member(member));
        ApiBuilds.Side from;
        ApiBuilds.Side to;
        if (target.isPresent()) {
            if (!java.nio.file.Files.exists(dir.resolve(args.get(0))) || !java.nio.file.Files.exists(dir.resolve(args.get(1)))) {
                requirePackage(member);
            }
            ApiBuilds builds = builds(target.get(), options.contains("--offline"));
            from = builds.side(args.get(0), dir);
            to = builds.side(args.get(1), dir);
        } else {
            from = ApiBuilds.classes(args.get(0), dir).orElseThrow(() -> notARepository(args.get(0)));
            to = ApiBuilds.classes(args.get(1), dir).orElseThrow(() -> notARepository(args.get(1)));
        }
        ApiDiff diff = ApiDiff.compare(from.surface(), to.surface());
        if (options.contains("--json")) {
            out.print(Json.write(json(target.orElse(null), from, to, diff)));
        } else {
            out.println("api-diff " + from.text() + " -> " + to.text() + ": " + summary(diff));
            diff.changes().forEach(c -> out.println("  " + c.text()));
            err.printf(Locale.ROOT, "compared %d and %d API types in %.2fs%n", from.surface().size(), to.surface().size(),
                    (System.nanoTime() - start) / 1e9);
        }
        return 0;
    }

    private static IngotException notARepository(String arg) {
        return new IngotException("not in a git repository, and \"" + arg + "\" is not a jar or a directory of classes");
    }

    /** {@code ingot.api-diff/1} (schemas/ingot.api-diff-1.schema.json). */
    static Map<String, Object> json(ApiBuilds.Target target, ApiBuilds.Side from, ApiBuilds.Side to, ApiDiff diff) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schema", "ingot.api-diff/1");
        m.put("subdir", target == null ? null : target.subdir());
        m.put("from", side(from));
        m.put("to", side(to));
        m.put("required", diff.required().id());
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("major", diff.count(Bump.MAJOR));
        counts.put("minor", diff.count(Bump.MINOR));
        m.put("counts", counts);
        m.put("changes", diff.changes().stream().map(ApiChange::json).toList());
        return m;
    }

    private static Map<String, Object> side(ApiBuilds.Side s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", s.label());
        m.put("commit", s.commit());
        m.put("types", s.surface().size());
        return m;
    }

    private static String summary(ApiDiff diff) {
        long major = diff.count(Bump.MAJOR);
        long minor = diff.count(Bump.MINOR);
        if (major + minor == 0) {
            return "no API change (patch)";
        }
        return String.format(Locale.ROOT, "%s required (%d major, %d minor)", diff.required().id(), major, minor);
    }

    // ingot release --------------------------------------------------------------------------------

    private int release(List<String> args, String member) {
        String override = value(args, "--override");
        String packageOption = value(args, "--package");
        String prebuilt = value(args, "--prebuilt");
        Set<String> options = options(args, Set.of("--yes", "--tag", "--sign", "--offline"));
        if (args.size() > 1) {
            throw new Usage("release takes at most one level: ingot release [major|minor|patch]");
        }
        Bump asked = null;
        if (args.size() == 1) {
            asked = Bump.parse(args.getFirst()).orElseThrow(() -> new Usage("the level is major, minor or patch, not \"" + args.getFirst() + "\""));
        }
        if (override != null && override.isBlank()) {
            throw new Usage("--override needs a reason, which the tag message records");
        }
        if (override != null && override.chars().anyMatch(Character::isISOControl)) {
            throw new Usage("--override takes one line of text without control characters: the tag message records it as written");
        }
        if (override != null && asked == null) {
            throw new Usage("--override needs an explicit level: ingot release <level> --override \"<reason>\"");
        }
        boolean create = options.contains("--yes") || options.contains("--tag");
        if (options.contains("--sign") && !create) {
            throw new Usage("--sign signs the tag that --yes creates; a dry run creates none");
        }
        // A dry run takes --package and --prebuilt to show what --yes --sign would do; a tag needs --sign for them.
        if (packageOption != null && create && !options.contains("--sign")) {
            throw new Usage("--package names the package in the signed tag message (ingot-package: <path>); it needs --sign");
        }
        if (prebuilt != null && create && !options.contains("--sign")) {
            throw new Usage("--prebuilt <dir> needs --yes and --sign: the statement of the prebuilt jar goes into the signed tag,"
                    + " and consumers trust it only from a signed tag (docs/prebuilt.md#publishing-a-prebuilt-jar)");
        }
        ApiBuilds.Target target = ApiBuilds.target(git, dir, member(member))
                .orElseThrow(() -> new IngotException("ingot release tags a commit, and " + dir + " is not in a git repository"));
        requirePackage(member);
        String declaredPath = options.contains("--sign") || !create ? packagePath(target, packageOption) : null;
        String packagePath = options.contains("--sign") ? declaredPath : null;
        if (prebuilt != null && declaredPath == null) {
            // As for bind = "message" (ING-60): the path is declared, never inferred from a remote.
            throw new Usage("--prebuilt needs the package path: pass --package <path>, or declare [workspace] repository in"
                    + " ingot.toml (docs/prebuilt.md#publishing-a-prebuilt-jar)");
        }
        String prebuiltPath = prebuilt == null ? null : PrebuiltRelease.packagePath(git, target, declaredPath);
        clean(target);
        ApiBuilds builds = builds(target, options.contains("--offline"));
        String head = builds.commit("HEAD").orElseThrow(() -> new IngotException("the repository has no commit to release"));
        Optional<Version> last = lastRelease(target);
        StringBuilder message = new StringBuilder();
        Bump level;
        if (last.isEmpty()) {
            level = asked == null ? Bump.MINOR : asked;
            out.println("first release of " + target.label() + ": no earlier " + target.prefix() + "vX.Y.Z tag reachable from HEAD,"
                    + " so there is no API to compare");
            message.append("First release: no earlier version to compare the API with.\n");
            if (override != null) {
                throw new Usage("--override is for a level lower than the API diff requires, and a first release has no diff");
            }
        } else {
            String lastTag = last.get().tag(target.subdir());
            String lastCommit = builds.commit("refs/tags/" + lastTag).orElseThrow();
            if (lastCommit.equals(head)) {
                throw new IngotException("HEAD is " + lastTag + " already; there is nothing to release");
            }
            ApiDiff diff = ApiDiff.compare(builds.surface(lastCommit, lastTag), builds.surface(head, "HEAD"));
            Bump required = diff.required();
            out.println("api-diff " + lastTag + " (" + lastCommit.substring(0, 7) + ") -> HEAD (" + head.substring(0, 7) + "): "
                    + summary(diff));
            diff.changes().forEach(c -> out.println("  " + c.text()));
            level = asked == null ? required : asked;
            message.append("API diff against ").append(lastTag).append(" (").append(lastCommit, 0, 7).append("): ")
                    .append(summary(diff)).append('\n');
            List<ApiChange> changes = diff.changes();
            for (int i = 0; i < Math.min(changes.size(), TAG_MESSAGE_ENTRIES); i++) {
                message.append("  ").append(changes.get(i).text()).append('\n');
            }
            if (changes.size() > TAG_MESSAGE_ENTRIES) {
                message.append("  and ").append(changes.size() - TAG_MESSAGE_ENTRIES).append(" more\n");
            }
            if (level.compareTo(required) < 0) {
                if (override == null) {
                    List<String> breaking = changes.stream().filter(c -> c.level() == required).map(ApiChange::subject).toList();
                    throw new IngotException("refused: a " + level.id() + " release of " + target.label() + " after " + lastTag
                            + ", but the API diff requires " + required.id() + " (" + String.join(", ", breaking.subList(0, Math.min(5, breaking.size())))
                            + (breaking.size() > 5 ? " and " + (breaking.size() - 5) + " more" : "") + "). Release "
                            + required.id() + ", or pass --override \"<reason>\" to record why this " + level.id() + " release is right");
                }
                message.append("\nOverride: released as ").append(level.id()).append(" although the API diff requires ")
                        .append(required.id()).append(".\nReason: ").append(override.strip()).append('\n');
                out.println("override: releasing as " + level.id() + " although " + required.id() + " is required; the reason goes into the tag message");
            } else if (override != null) {
                throw new Usage("--override is for a level lower than the API diff requires, and " + level.id() + " is enough here");
            }
        }
        Version next = bump(last.orElse(Version.parse("0.0.0")), level);
        String tag = next.tag(target.subdir());
        if (builds.commit("refs/tags/" + tag).isPresent()) {
            throw new IngotException("the tag " + tag + " exists already but is not reachable from HEAD; release from a branch that contains it, or pick another level");
        }
        if (packagePath != null) {
            // Signed with the rest of the message, so bind = "message" rules accept the tag (ING-60).
            message.append('\n').append(TrustInfo.PACKAGE_LINE).append(packagePath).append('\n');
        }
        String text = target.name() + " " + next + "\n\n" + message;
        if (!create) {
            out.println("next version: " + tag + " (" + level.id() + ")");
            if (declaredPath != null) {
                out.println("package path: " + declaredPath + (prebuilt == null ? "" : " (the prebuilt jar is stated for exactly this path)"));
            }
            out.println("dry run: no tag created; run `ingot release" + (asked == null ? "" : " " + asked.id())
                    + (override == null ? "" : " --override \"...\"") + (prebuilt == null ? "" : " --sign --prebuilt <dir>")
                    + " --yes` to create " + tag);
            return 0;
        }
        List<java.nio.file.Path> assets = List.of();
        if (prebuilt != null) {
            String path = prebuiltPath;
            br.com.febasi.ingot.output.Prebuilt.Published built = PrebuiltRelease.build(git, target, head, path, next.toString(),
                    workspaces, home, err);
            assets = PrebuiltRelease.write(built, dir.resolve(prebuilt));
            text = text + "\n" + built.statement().line() + "\n";
            out.println("built the prebuilt jar of " + path + " " + next + ": " + built.statement().jar());
        }
        List<String> tagArgs = new ArrayList<>(List.of("tag", options.contains("--sign") ? "-s" : "-a", "--cleanup=verbatim", "-F", "-", "--end-of-options", tag, head));
        GitRunner.Result r = git.run(target.top(), tagArgs, text.getBytes(StandardCharsets.UTF_8));
        if (r.exitCode() != 0) {
            throw new IngotException("git tag " + tag + " failed: " + r.stderr());
        }
        out.println("created " + (options.contains("--sign") ? "signed" : "annotated") + " tag " + tag + " at " + head.substring(0, 7));
        if (options.contains("--sign") && packagePath == null) {
            err.println("note: the tag message does not name the package, so consumers whose trust rule has bind = \"message\" refuse"
                    + " this tag; pass --package <package path> to name it (docs/trust.md#binding-a-signature-to-the-package)");
        }
        out.println("push it with: git push origin " + tag);
        if (!assets.isEmpty()) {
            out.println("then attach the prebuilt jars to its GitHub release: gh release create " + tag + " "
                    + String.join(" ", assets.stream().map(a -> StandaloneBuild.shown(dir.toAbsolutePath().normalize().relativize(a.toAbsolutePath().normalize()))).toList()));
        }
        return 0;
    }

    /** Refuses a working tree with changes: the release tags HEAD, and HEAD is what the API diff built. */
    private void clean(ApiBuilds.Target target) {
        String status = git.check(target.top(), List.of("status", "--porcelain")).out().strip();
        if (!status.isEmpty()) {
            List<String> lines = status.lines().toList();
            throw new IngotException("the working tree has uncommitted changes (" + String.join(", ", lines.subList(0, Math.min(5, lines.size())).stream()
                    .map(String::strip).toList()) + (lines.size() > 5 ? " and " + (lines.size() - 5) + " more" : "")
                    + "); commit or stash them first: a release tags HEAD, and HEAD is what the API diff builds");
        }
    }

    /** The highest release (no pre-release) of the package among the tags reachable from HEAD. */
    private Optional<Version> lastRelease(ApiBuilds.Target target) {
        String tags = git.check(target.top(), List.of("tag", "--list", "--merged", "HEAD", "--end-of-options", target.prefix() + "v*")).out();
        return tags.lines().map(String::strip).map(t -> Version.fromTag(t, target.subdir())).flatMap(Optional::stream)
                .filter(v -> !v.isPreRelease()).max(Version::compareTo);
    }

    static Version bump(Version v, Bump level) {
        return switch (level) {
            case MAJOR -> Version.parse((v.major() + 1) + ".0.0");
            case MINOR -> Version.parse(v.major() + "." + (v.minor() + 1) + ".0");
            case PATCH -> Version.parse(v.major() + "." + v.minor() + "." + (v.patch() + 1));
        };
    }

    // Arguments ------------------------------------------------------------------------------------

    private ApiBuilds builds(ApiBuilds.Target target, boolean offline) {
        return new ApiBuilds(git, target, workspaces, home, env, err, err, offline);
    }

    /** Refuses a workspace root that builds nothing itself when no member is named: there is no package to release. */
    private void requirePackage(String member) {
        if (member != null || !java.nio.file.Files.isRegularFile(dir.resolve(br.com.febasi.ingot.manifest.ManifestParser.FILE_NAME))
                || java.nio.file.Files.isDirectory(dir.resolve("src"))) {
            return;
        }
        List<Workspace.Member> members = workspaces.apply(dir).members();
        if (!members.isEmpty()) {
            throw new Usage(dir + " is a workspace root without sources: name the package with --member ("
                    + String.join(", ", members.stream().map(Workspace.Member::subdir).toList()) + ")");
        }
    }

    /** The member's subdirectory, from its name or subdirectory, or {@code null} for the package in {@code dir}. */
    private String member(String member) {
        if (member == null) {
            return null;
        }
        for (Workspace.Member m : workspaces.apply(dir).members()) {
            if (m.subdir().equals(member) || m.manifest().pkg().name().equals(member)) {
                return m.subdir();
            }
        }
        throw new IngotException("the workspace has no member \"" + member + "\"");
    }

    /**
     * The package path the signed tag message names (ING-60): for a workspace (its
     * {@code [workspace] repository}), the root package's repository path or a member's
     * {@code <repository>/<member>}; otherwise {@code given}, which must be a package path that
     * ends with the package's subdirectory. {@code null} when neither says it.
     */
    private String packagePath(ApiBuilds.Target target, String given) {
        Path root = target.top().resolve(target.workspace());
        String known = null;
        if (java.nio.file.Files.isRegularFile(root.resolve(ManifestParser.FILE_NAME))) {
            Optional<WorkspaceInfo> ws = ManifestParser.read(root).workspaceInfo();
            if (ws.isPresent()) {
                String rel = target.workspace().isEmpty() ? target.subdir()
                        : target.subdir().equals(target.workspace()) ? "" : target.subdir().substring(target.workspace().length() + 1);
                known = rel.isEmpty() ? ws.get().repository() : ws.get().repository() + "/" + rel;
            }
        }
        if (given == null) {
            return known;
        }
        if (known != null && !known.equals(given)) {
            throw new Usage("--package " + given + " does not match the workspace, which names this package " + known
                    + "; drop --package");
        }
        String problem = PackagePath.problem(given);
        if (problem != null) {
            throw new Usage("--package " + given + ": " + problem);
        }
        if (!target.subdir().isEmpty() && !given.endsWith("/" + target.subdir())) {
            throw new Usage("--package " + given + ": the package in " + target.subdir() + " has a path that ends with /"
                    + target.subdir() + " (ADR-0016)");
        }
        return given;
    }

    /** Removes the flags in {@code allowed} from {@code args} and returns them; any other option is a usage error. */
    private static Set<String> options(List<String> args, Set<String> allowed) {
        Set<String> out = new HashSet<>();
        for (String a : List.copyOf(args)) {
            if (a.startsWith("-")) {
                if (!allowed.contains(a)) {
                    throw new Usage("unknown option " + a);
                }
                if (!out.add(a)) {
                    throw new Usage(a + " is given twice");
                }
                args.remove(a);
            }
        }
        return out;
    }

    private static String value(List<String> args, String flag) {
        int i = args.indexOf(flag);
        if (i < 0) {
            return null;
        }
        if (i + 1 >= args.size()) {
            throw new Usage(flag + " needs a value");
        }
        String v = args.get(i + 1);
        args.remove(i + 1);
        args.remove(i);
        if (args.contains(flag)) {
            throw new Usage(flag + " is given twice");
        }
        return v;
    }
}
