package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.api.ApiSurface;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.TreeExport;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The API of a package at a git commit (ING-51, docs/release.md#how-a-version-is-built): the
 * commit's tree is exported with {@link TreeExport} into a temporary directory and built there
 * by the standalone build (ING-16) with its one recipe, git packages coming from the output
 * cache (ING-32) and Maven artifacts from {@code ingot-maven-resolver}; then the package's jar
 * is read by {@link ApiSurface}. Both sides of a diff are built the same way, on the same JDK, so
 * a difference in the classes is a difference in the sources. Surfaces are kept per commit for
 * the life of this object.
 */
final class ApiBuilds {
    /**
     * Where the package lives in its repository.
     *
     * @param top the repository's top-level directory
     * @param workspace the directory the command runs in (a package, or a workspace root), relative to {@code top}
     * @param subdir the package's directory relative to {@code top}, which prefixes its tags (ADR-0016); empty at the root
     * @param name the package's {@code [package]} name in the working tree
     */
    record Target(Path top, String workspace, String subdir, String name) {
        /** {@code lib/} for {@code lib}, empty for the root: what precedes {@code v} in the package's tags. */
        String prefix() {
            return Version.tagPrefix(subdir);
        }

        /** How messages name the package: its name, and its directory when it is not the repository root. */
        String label() {
            return subdir.isEmpty() ? name : name + " (" + subdir + ")";
        }
    }

    /**
     * One side of a diff.
     *
     * @param label how the user named it, or the tag it resolved to
     * @param commit the commit, or {@code null} for a jar or a directory of classes
     */
    record Side(String label, String commit, ApiSurface surface) {
        String text() {
            return commit == null ? label : label + " (" + commit.substring(0, 7) + ")";
        }
    }

    private final GitRunner git;
    private final Target target;
    private final Function<Path, Workspace> workspaces;
    private final Path home;
    private final Map<String, String> env;
    private final PrintStream progress;
    private final PrintStream err;
    private final boolean offline;
    private final Map<String, ApiSurface> built = new HashMap<>();

    /**
     * @param workspaces the project in a directory, with the git source the CLI configures
     * @param progress where build progress goes (standard error, so standard output stays the diff or JSON)
     */
    ApiBuilds(GitRunner git, Target target, Function<Path, Workspace> workspaces, Path home, Map<String, String> env,
            PrintStream progress, PrintStream err, boolean offline) {
        this.git = git;
        this.target = target;
        this.workspaces = workspaces;
        this.home = home;
        this.env = Map.copyOf(env);
        this.progress = progress;
        this.err = err;
        this.offline = offline;
    }

    /**
     * The repository and package of {@code dir}, the package being {@code member} (a
     * subdirectory of {@code dir}) or {@code dir} itself.
     */
    static Optional<Target> target(GitRunner git, Path dir, String member) {
        GitRunner.Result top = git.run(dir, List.of("rev-parse", "--show-toplevel"));
        if (top.exitCode() != 0) {
            return Optional.empty();
        }
        try {
            Path root = Path.of(top.out().strip()).toRealPath();
            Path here = dir.toRealPath();
            Path pkg = member == null ? here : here.resolve(member).toRealPath();
            if (!here.startsWith(root) || !pkg.startsWith(root)) {
                throw new IngotException(dir + " is not inside the repository " + root);
            }
            String name = Files.isRegularFile(pkg.resolve(ManifestParser.FILE_NAME)) ? ManifestParser.read(pkg).pkg().name() : pkg.getFileName().toString();
            return Optional.of(new Target(root, slashes(root.relativize(here)), slashes(root.relativize(pkg)), name));
        } catch (IOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
    }

    private static String slashes(Path p) {
        return p.toString().replace('\\', '/');
    }

    Target target() {
        return target;
    }

    /** The commit {@code ref} names, if it names one. */
    Optional<String> commit(String ref) {
        GitRunner.Result r = git.run(target.top(), List.of("rev-parse", "--verify", "--quiet", "--end-of-options", ref + "^{commit}"));
        return r.exitCode() == 0 ? Optional.of(r.out().strip()) : Optional.empty();
    }

    /**
     * One side of {@code ingot api-diff}: a git ref ({@code v1.2.0}, {@code lib/v1.2.0}, a branch,
     * a commit, {@code HEAD}), a version of the package ({@code 1.2.0} is its tag, prefix
     * included), or a jar or directory of classes built elsewhere.
     */
    Side side(String arg, Path dir) {
        Optional<Version> version = arg.contains("/") ? Optional.empty() : Version.tryParse(arg.startsWith("v") ? arg.substring(1) : arg);
        if (version.isPresent() && !target.subdir().isEmpty()) {
            // For a package in a subdirectory, a version is its own tag, never the root's tag of that version.
            String tag = version.get().tag(target.subdir());
            Optional<String> tagged = commit("refs/tags/" + tag);
            if (tagged.isEmpty()) {
                throw new IngotException("no tag " + tag + " for " + target.label() + (commit(arg).isPresent() ? "; \"" + arg
                        + "\" names another package's tag here, so name it as refs/tags/" + arg + " to compare that commit" : ""));
            }
            return new Side(tag, tagged.get(), surface(tagged.get(), tag));
        }
        Optional<String> commit = commit(arg);
        if (commit.isPresent()) {
            return new Side(arg, commit.get(), surface(commit.get(), arg));
        }
        if (version.isPresent()) {
            String tag = version.get().tag(target.subdir());
            Optional<String> tagged = commit("refs/tags/" + tag);
            if (tagged.isPresent()) {
                return new Side(tag, tagged.get(), surface(tagged.get(), tag));
            }
        }
        return classes(arg, dir).orElseThrow(() -> new IngotException("\"" + arg + "\" is neither a git ref, nor a version of "
                + target.label() + " (no tag " + version.map(v -> v.tag(target.subdir())).orElse(target.prefix() + "v<version>")
                + "), nor a jar or a directory of classes"));
    }

    /** A jar or a directory of classes, for {@code ingot api-diff} outside a repository or of jars built elsewhere. */
    static Optional<Side> classes(String arg, Path dir) {
        Path p = dir.resolve(arg);
        if (Files.isDirectory(p) || (Files.isRegularFile(p) && arg.endsWith(".jar"))) {
            return Optional.of(new Side(arg, null, ApiSurface.read(p)));
        }
        return Optional.empty();
    }

    /** The API of the package at {@code commit}, built once per commit. */
    ApiSurface surface(String commit, String label) {
        ApiSurface known = built.get(commit);
        if (known != null) {
            return known;
        }
        Path tmp;
        try {
            tmp = Files.createTempDirectory("ingot-api-");
        } catch (IOException e) {
            throw new IngotException("cannot create a temporary directory: " + e.getMessage(), e);
        }
        try {
            progress.println("building " + target.label() + " at " + label + " (" + commit.substring(0, 7) + ")");
            String what = target.label() + " at " + label;
            TreeExport.export(git, target.top(), commit, target.workspace(), tmp, what);
            Path workspace = tmp.resolve(target.workspace()).normalize();
            Path pkg = tmp.resolve(target.subdir()).normalize();
            if (!Files.isRegularFile(pkg.resolve(ManifestParser.FILE_NAME))) {
                throw new IngotException(label + " has no " + (target.subdir().isEmpty() ? "" : target.subdir() + "/")
                        + ManifestParser.FILE_NAME + ": the package does not exist at that commit");
            }
            if (!Files.isRegularFile(workspace.resolve(Lockfile.FILE_NAME))) {
                throw new IngotException("cannot build " + what + ": it has no " + Lockfile.FILE_NAME + ". A commit is built with the lock"
                        + " it holds and never resolved again; commit an up-to-date " + Lockfile.FILE_NAME + " (`ingot lock`)");
            }
            StandaloneBuild build = new StandaloneBuild(workspaces.apply(workspace), home, env, progress, err)
                    .trusted(workspaces.apply(target.top().resolve(target.workspace())));
            StandaloneBuild.Built result;
            try {
                result = build.build(new StandaloneBuild.Options(true, false, false, offline));
            } catch (IngotException e) {
                throw new IngotException("cannot build " + what + ": " + e.getMessage(), e);
            }
            Path jar = result.jars().stream().filter(j -> j.startsWith(pkg.resolve(Unit.BUILD))).findFirst()
                    .orElseThrow(() -> new IngotException(label + " built no jar for " + target.label() + "; at a workspace root without sources, name the member with --member"));
            ApiSurface surface = ApiSurface.read(jar);
            built.put(commit, surface);
            return surface;
        } finally {
            deleteQuietly(tmp, w -> err.println("warning: " + w));
        }
    }

    /**
     * Deletes {@code dir} and everything below it, as far as it can: a file that cannot be deleted
     * is reported once to {@code warn} and never hides the outcome of the command.
     */
    static void deleteQuietly(Path dir, java.util.function.Consumer<String> warn) {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        IOException first = null;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    if (first == null) {
                        first = e;
                    }
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            first = e instanceof IOException io ? io : ((java.io.UncheckedIOException) e).getCause();
        }
        if (first != null) {
            warn.accept("could not delete the temporary directory " + dir + ": " + first);
        }
    }
}
