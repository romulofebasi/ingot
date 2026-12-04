package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.output.Prebuilt;
import br.com.febasi.ingot.resolve.Classpaths;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.TreeExport;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The prebuilt jar of a release ({@code ingot release --prebuilt <dir>}, ING-19, ADR-0027 rule 8,
 * docs/prebuilt.md#publishing): the package at the commit being tagged, exported from git and
 * compiled with binary mode's recipe against the packages of its own committed lock, exactly as a
 * consumer that selects those versions would compile it. The statement goes into the signed tag
 * message; the two jars go into a directory, for the maintainer to upload to the release.
 */
final class PrebuiltRelease {
    /** The forms of a GitHub remote URL: https (with or without a user), scp-like ssh, and ssh. */
    private static final Pattern GITHUB = Pattern.compile(
            "(?:https://(?:[^@/]+@)?github\\.com/|git@github\\.com:|ssh://git@github\\.com/)([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9._-]+?)(?:\\.git)?/?");

    private PrebuiltRelease() {}

    /**
     * The package path of {@code target} as consumers lock it (ADR-0027 rule 8): {@code declared}
     * ({@code --package}, or the workspace's {@code [workspace] repository} with the package's
     * subdirectory) when there is one, otherwise {@code github.com/<owner>/<repo>} from the
     * {@code origin} remote plus the subdirectory (ADR-0016). When both are known they must be
     * equal, case included: a statement names one exact path, and Ingot does not guess which one
     * consumers lock. The remote URL itself is never printed, since it may carry a credential.
     */
    static String packagePath(GitRunner git, ApiBuilds.Target target, java.util.Optional<String> declared) {
        GitRunner.Result r = git.run(target.top(), List.of("config", "--get", "remote.origin.url"));
        Matcher m = GITHUB.matcher(r.exitCode() == 0 ? r.out().strip() : "");
        boolean github = m.matches() && !m.group(2).equals(".") && !m.group(2).equals("..");
        String fromOrigin = github ? "github.com/" + m.group(1) + "/" + m.group(2) + (target.subdir().isEmpty() ? "" : "/" + target.subdir())
                : null;
        if (declared.isPresent()) {
            if (fromOrigin != null && !fromOrigin.equals(declared.get())) {
                throw new IngotException("--prebuilt: the package is " + declared.get() + " (--package or [workspace] repository), and"
                        + " the origin remote names " + fromOrigin + ". A prebuilt jar is stated for one exact path, case included,"
                        + " and consumers use it only when they lock that path; make the two agree"
                        + " (docs/prebuilt.md#publishing-a-prebuilt-jar)");
            }
            return declared.get();
        }
        if (fromOrigin == null) {
            throw new IngotException("--prebuilt needs [workspace] repository, --package or the package's GitHub repository as the"
                    + " origin remote: the package path is taken from it (docs/prebuilt.md#publishing-a-prebuilt-jar)");
        }
        return fromOrigin;
    }

    /** Compiles the package at {@code commit} for {@code version} and returns its statement and jars. */
    static Prebuilt.Published build(GitRunner git, ApiBuilds.Target target, String commit, String path, String version,
            Function<Path, Workspace> workspaces, Path home, PrintStream err) {
        if (!target.workspace().equals(target.subdir())) {
            throw new IngotException("--prebuilt does not support a workspace member yet; release it from its own directory"
                    + " when it is not part of a workspace (docs/prebuilt.md#what-qualifies)");
        }
        Path tmp;
        try {
            tmp = Files.createTempDirectory("ingot-prebuilt-");
        } catch (IOException e) {
            throw new IngotException("cannot create a temporary directory: " + e.getMessage(), e);
        }
        try {
            String what = target.label() + " at " + commit.substring(0, 7);
            TreeExport.export(git, target.top(), commit, target.workspace(), tmp, what);
            Path dir = tmp.resolve(target.subdir()).normalize();
            if (!Files.isRegularFile(dir.resolve(ManifestParser.FILE_NAME))) {
                throw new IngotException(what + " has no " + ManifestParser.FILE_NAME);
            }
            if (!Files.isRegularFile(dir.resolve(Lockfile.FILE_NAME))) {
                throw new IngotException("cannot build the prebuilt jar of " + what + ": it has no " + Lockfile.FILE_NAME + ". The jar is"
                        + " compiled against the versions of the committed lock; commit an up-to-date " + Lockfile.FILE_NAME);
            }
            Workspace workspace = workspaces.apply(dir);
            Workspace.LockResult r = workspace.lock(true, false);
            Manifest manifest = workspace.manifest();
            if (!manifest.build().processors().isEmpty()) {
                throw new IngotException(path + " declares annotation processors, and prebuilt jars are compiled without them for now"
                        + " (docs/prebuilt.md#what-qualifies)");
            }
            Classpaths.Classpath compile = new Classpaths(r.resolution()).rootCompile();
            if (!compile.maven().isEmpty()) {
                throw new IngotException(path + " needs Maven artifacts to compile, and prebuilt jars are compiled by Ingot alone for"
                        + " now (docs/prebuilt.md#what-qualifies)");
            }
            OutputCache cache = new OutputCache(home, w -> err.println("warning: " + w));
            Map<String, Output> plan = cache.plan(r.resolution(), r.sources(), r.lockfile());
            String release = Optional.ofNullable(manifest.pkg().java()).orElse(PackageInfo.DEFAULT_JAVA);
            return Prebuilt.build(path, version, release, dir, compile.packages(), plan, cache);
        } finally {
            ApiBuilds.deleteQuietly(tmp, w -> err.println("warning: " + w));
        }
    }

    /** Writes the two jars into {@code dir}, created when missing, and returns their paths. */
    static List<Path> write(Prebuilt.Published p, Path dir) {
        try {
            Files.createDirectories(dir);
            Path jar = dir.resolve(Prebuilt.jarName(p.statement().path(), p.statement().version()));
            Path sources = dir.resolve(Prebuilt.sourcesName(p.statement().path(), p.statement().version()));
            Files.write(jar, p.jar());
            Files.write(sources, p.sources());
            return List.of(jar, sources);
        } catch (IOException e) {
            throw new IngotException("cannot write the prebuilt jars to " + dir + ": " + e.getMessage(), e);
        }
    }
}
