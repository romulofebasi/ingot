package br.com.febasi.ingot.cli.adopt;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The library publishing kit of {@code ingot init --library} (ING-92, ADR-0033 section 3): what a
 * library author needs to ship through git, proposed next to the usual {@code init} diff. It
 * checks the manifest, lists the tags {@code ingot release} reads, and proposes a release
 * workflow (the API diff gate on pull requests, a signed release on demand), a CI job with
 * {@code --locked}, a {@code TRUST.md} snippet for consumers and the {@code ingot: package}
 * badge. It never pushes, tags, publishes or changes a remote setting, and never reads a private
 * key. Templates are code here and pin the Ingot version that wrote them.
 */
public final class Library {
    /** The secret the release workflow reads the dedicated SSH release key from. */
    static final String SECRET = "INGOT_RELEASE_KEY";
    /** The pull request label that says a major release is intended. */
    static final String MAJOR_LABEL = "ingot:major";
    static final String BADGE =
            "[![ingot: package](https://febasi.com.br/badges/ingot/package.svg)](https://febasi.com.br/products/ingot)";

    // The actions Ingot's own workflows pin, kept in step with them.
    private static final String CHECKOUT = "actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1";
    private static final String SETUP_JAVA = "actions/setup-java@d1374f8ac74474200d16ef8ecee22c7ae7a51880 # v6.3.0";
    /** Where the workflows download Ingot from, and whose release workflow attests its archives. */
    private static final String INGOT_REPO = "romulofebasi/ingot";

    private static final Pattern SSH_LINE =
            Pattern.compile("(ssh-ed25519|ssh-rsa|ecdsa-sha2-[a-z0-9]+|sk-ssh-ed25519@openssh\\.com|sk-ecdsa-sha2-[a-z0-9]+@openssh\\.com)"
                    + "\\s+([A-Za-z0-9+/]+=*)(?:\\s.*)?");
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9A-Fa-f]{40}|[0-9A-Fa-f]{64}");
    private static final Pattern OTHER_PACKAGE_TAG = Pattern.compile(".+/v\\d+\\.\\d+\\.\\d+.*");

    /** A usage problem: exit 2 with the usage hint, as {@code Main} prints it. */
    public static final class Usage extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Usage(String message) {
            super(message);
        }
    }

    /**
     * What {@code --library} asks for.
     *
     * @param packagePath {@code --package}, or {@code null} to take it from {@code origin}
     * @param releaseKey {@code --release-key}: the public half of a dedicated release key, or {@code null}
     * @param userHome the user's home directory, to expand {@code ~/} in {@code user.signingkey}
     */
    public record Request(String packagePath, Path releaseKey, Path userHome) {}

    /**
     * Where the package lives.
     *
     * @param top the root of the git repository, or the directory outside one
     * @param subdir the package's directory below {@code top}, with {@code /}, or empty
     * @param path the package path
     * @param source where the path comes from
     * @param host the host of {@code origin}, or {@code null}
     * @param git whether the directory is in a git repository
     */
    record Target(Path top, String subdir, String path, String source, String host, boolean git) {
        /** {@code ../} for each level of {@link #subdir}: from the package's directory to {@code top}. */
        String up() {
            return subdir.isEmpty() ? "" : "../".repeat(subdir.split("/").length);
        }

        String tagPrefix() {
            return Version.tagPrefix(subdir);
        }

        /** The suffix of the workflow files and names of a package in a subdirectory. */
        String suffix() {
            return subdir.isEmpty() ? "" : "-" + subdir.replace('/', '-');
        }
    }

    /** A signing key whose public half consumers trust: an SSH key line or an OpenPGP fingerprint. */
    private record Key(boolean ssh, String value, String fingerprint, String from) {}

    /** The files to write and what to print about the rest. */
    record Plan(List<Init.Change> changes, List<String> report) {}

    private final GitRunner git;
    private final String version;
    private final Request request;
    /** The release the workflows install: its archive's SHA-256 and whether it is attested. */
    private final IngotArchives.Pin pin;

    Library(GitRunner git, String version, Request request) {
        this(git, version, request, IngotArchives.LINUX_X64);
    }

    /** With another table of release archives than the compiled-in one (tests). */
    Library(GitRunner git, String version, Request request, Map<String, IngotArchives.Archive> archives) {
        this.git = git;
        this.version = version;
        this.request = request;
        this.pin = IngotArchives.pin(version, archives);
    }

    // The package path

    /**
     * The package in {@code dir}: its repository, subdirectory and package path, from
     * {@code --package} or the git remote {@code origin}. Without either it stops and asks for
     * {@code --package}, because every other piece of the kit names the path.
     */
    Target target(Path dir) {
        Path top = dir;
        String subdir = "";
        boolean inGit = false;
        Optional<String> top0 = gitOut(dir, "rev-parse", "--show-toplevel");
        if (top0.isPresent() && !top0.get().isEmpty()) {
            inGit = true;
            try {
                top = Path.of(top0.get());
            } catch (InvalidPathException e) {
                top = dir;
            }
            subdir = gitOut(dir, "rev-parse", "--show-prefix").orElse("").replaceAll("/+$", "");
            String unsafe = subdir.isEmpty() ? null : PackagePath.subdirectoryProblem(subdir);
            if (unsafe != null) {
                // The subdirectory names tags, workflow files and YAML values: only safe names get that far.
                throw new Usage("the package directory " + subdir + " cannot be a package subdirectory: " + unsafe);
            }
        }
        String host = null;
        Optional<String> origin = gitOut(dir, "config", "--get", "remote.origin.url").flatMap(Init::repositoryPath);
        if (origin.isPresent()) {
            host = origin.get().substring(0, origin.get().indexOf('/'));
        }
        String path;
        String source;
        if (request.packagePath() != null) {
            path = request.packagePath();
            source = "--package";
            String problem = PackagePath.problem(path);
            if (problem != null) {
                throw new Usage("--package " + path + ": " + problem);
            }
            if (!subdir.isEmpty() && !path.endsWith("/" + subdir)) {
                throw new Usage("--package " + path + ": the package in " + subdir + " has a path that ends with /" + subdir
                        + " (ADR-0016), so its tags are " + Version.tagPrefix(subdir) + "vX.Y.Z");
            }
        } else if (origin.isPresent() && PackagePath.problem(origin.get()) == null) {
            path = subdir.isEmpty() ? origin.get() : origin.get() + "/" + subdir;
            source = "the git remote origin";
            String problem = PackagePath.problem(path);
            if (problem != null) {
                throw new Usage("the package path " + path + " (the git remote origin and " + subdir + ") is not valid: " + problem
                        + "; pass --package <path>");
            }
        } else {
            throw new Usage("init --library needs the package path, and " + (origin.isPresent()
                    ? "the git remote origin (" + origin.get() + ") is not one" : "there is no git remote origin to take it from")
                    + ": pass --package <path>, for example --package github.com/acme/money" + (subdir.isEmpty() ? "" : "/" + subdir));
        }
        return new Target(top, subdir, path, source, host, inGit);
    }

    // The plan

    /**
     * The kit for the package in {@code dir}: {@code manifest} is the text of its
     * {@code ingot.toml}, existing or proposed by {@code init}.
     */
    Plan plan(Path dir, Target t, Detection d, String manifest) {
        List<Init.Change> changes = new ArrayList<>();
        List<String> report = new ArrayList<>();
        report.add("library: " + t.path() + " (" + t.source() + "), tags " + t.tagPrefix() + "vX.Y.Z");
        manifestChecks(manifest, report);
        String last = tags(t, report);
        String release = "ingot release --yes --sign --package " + t.path();
        if (!t.git()) {
            report.add("next release: " + dir + " is not in a git repository; ingot release tags a commit, so run `git init` first");
        } else if (last == null) {
            report.add("first release: " + release + " creates " + t.tagPrefix() + "v0.1.0 (ingot init never creates a tag)");
        } else {
            report.add("last release: " + last + ". Next: `ingot release` (a dry run) builds " + last + " and HEAD, compares"
                    + " their API and shows the level it requires; then " + release.replace("release --yes", "release <level> --yes")
                    + " and `git push origin <the tag it prints>`");
        }

        boolean github = "github.com".equals(t.host()) || Files.isDirectory(t.top().resolve(".github"));
        String test = testCommand(dir, d);
        String java = d.java.value() != null ? d.java.value() : PackageInfo.DEFAULT_JAVA;
        if (github) {
            String workflows = t.up() + ".github/workflows/";
            newFile(dir, workflows + "ingot-release" + t.suffix() + ".yml", () -> releaseWorkflow(t, java),
                    "new: the API diff gate on pull requests, a signed release on demand", changes, report);
            newFile(dir, workflows + "ingot-ci" + t.suffix() + ".yml", () -> ciWorkflow(t, java, test, defaultBranch(dir)),
                    "new: ingot lock --locked and " + test, changes, report);
            if (!pin.version().equals(version)) {
                report.add("note: the workflows install Ingot " + pin.version() + ", the newest release whose archive hash this Ingot"
                        + " (" + version + ") knows; raise INGOT_VERSION and INGOT_SHA256 together to upgrade");
            }
        } else {
            report.add("workflows: the package is not on GitHub (no origin on github.com and no .github directory), so none is"
                    + " written. In your CI:");
            report.add("    on merge requests  ingot release minor   (the API diff gate; major when a major release is intended)");
            report.add("    on every change    ingot lock --locked, then " + test);
            report.add("    to release         " + release.replace("release --yes", "release <level> --yes")
                    + " on your machine, then git push origin <the tag it prints>");
        }

        trust(dir, t, changes, report);
        badge(dir, changes, report);
        return new Plan(changes, report);
    }

    private static void newFile(Path dir, String file, java.util.function.Supplier<String> text, String summary,
            List<Init.Change> changes, List<String> report) {
        if (Files.exists(dir.resolve(file))) {
            report.add("kept: " + file + " exists");
        } else {
            changes.add(new Init.Change(file, null, text.get(), summary));
        }
    }

    // Checks

    private static void manifestChecks(String manifest, List<String> report) {
        TomlTable pkg;
        try {
            ManifestParser.parse(ManifestParser.FILE_NAME, manifest);
            Object table = TomlParser.parse(ManifestParser.FILE_NAME, manifest).get("package");
            pkg = table instanceof TomlTable t ? t : null;
        } catch (IngotException e) {
            report.add("warning: " + ManifestParser.FILE_NAME + " cannot be read: " + e.getMessage());
            return;
        }
        if (pkg == null) {
            report.add("warning: " + ManifestParser.FILE_NAME + " has no [package] table; a library needs one with its name");
            return;
        }
        if (!pkg.has("java")) {
            report.add("warning: [package] java is not declared, so the default (" + PackageInfo.DEFAULT_JAVA + ") applies, and a"
                    + " later Ingot changes the default (ADR-0031). Declare it, for example java = \"" + PackageInfo.DEFAULT_JAVA
                    + "\", so consumers build your releases for the release you test");
        }
        if (!pkg.has("module")) {
            report.add("note: [package] module is not declared; consumers on the module path get an automatic module name."
                    + " Declare the JPMS module, for example module = \"com.acme.money\"");
        }
        if (!pkg.has("license")) {
            report.add("note: [package] license is not declared; add its SPDX id, for example license = \"Apache-2.0\", so"
                    + " consumers' `ingot licenses` and SBOMs name it");
        }
    }

    /** Lists the tags {@code ingot release} reads and ignores; returns the last release reachable from HEAD, or {@code null}. */
    private String tags(Target t, List<String> report) {
        if (!t.git()) {
            return null;
        }
        List<String> all = gitOut(t.top(), "tag", "--list").map(s -> s.lines().map(String::strip).filter(l -> !l.isEmpty()).sorted().toList())
                .orElse(List.of());
        List<String> merged = gitOut(t.top(), "tag", "--list", "--merged", "HEAD").map(s -> s.lines().map(String::strip).toList())
                .orElse(List.of());
        List<String> releases = new ArrayList<>();
        List<String> pre = new ArrayList<>();
        List<String> ignored = new ArrayList<>();
        Version last = null;
        for (String tag : all) {
            Optional<Version> v = Version.fromTag(tag, t.subdir());
            if (v.isEmpty()) {
                ignored.add(tag);
            } else if (v.get().isPreRelease()) {
                pre.add(tag);
            } else {
                releases.add(tag);
                if (merged.contains(tag) && (last == null || v.get().compareTo(last) > 0)) {
                    last = v.get();
                }
            }
        }
        if (all.isEmpty()) {
            report.add("tags: none yet");
            return null;
        }
        report.add("tags:");
        if (!releases.isEmpty()) {
            report.add("    release tags: " + list(releases));
        }
        if (!pre.isEmpty()) {
            report.add("    pre-releases: " + list(pre) + " (never the base of an API diff)");
        }
        if (!ignored.isEmpty()) {
            boolean others = ignored.stream().anyMatch(tag -> OTHER_PACKAGE_TAG.matcher(tag).matches() || !t.subdir().isEmpty());
            report.add("    ignored by ingot release: " + list(ignored) + " (not " + t.tagPrefix() + "vX.Y.Z"
                    + (others ? ", or another package's" : "") + ")");
        }
        List<String> unreachable = releases.stream().filter(tag -> !merged.contains(tag)).toList();
        if (!unreachable.isEmpty()) {
            report.add("    not reachable from HEAD, so not compared: " + list(unreachable));
        }
        return last == null ? null : last.tag(t.subdir());
    }

    private static String list(List<String> tags) {
        return tags.size() <= 8 ? String.join(", ", tags) : String.join(", ", tags.subList(0, 8)) + " and " + (tags.size() - 8) + " more";
    }

    // Build commands

    /** The build's locked test command: {@code ingot test}, Gradle's {@code check} or Maven's {@code verify}. */
    private static String testCommand(Path dir, Detection d) {
        return switch (d.mode) {
            case GRADLE -> (Files.isRegularFile(dir.resolve("gradlew")) ? "./gradlew" : "gradle") + " check -Pingot.locked=true";
            case MAVEN -> (Files.isRegularFile(dir.resolve("mvnw")) ? "./mvnw" : "mvn") + " -B verify -Dingot.locked=true";
            case STANDALONE, NONE -> Files.isDirectory(dir.resolve("src/test/java")) ? "ingot test --locked" : "ingot build --locked";
        };
    }

    /** The branch CI runs on after a merge: origin's default, else the current branch, else main. */
    private String defaultBranch(Path dir) {
        Optional<String> remote = gitOut(dir, "symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD");
        if (remote.isPresent() && remote.get().startsWith("origin/") && safeBranch(remote.get().substring(7))) {
            return remote.get().substring(7);
        }
        return gitOut(dir, "symbolic-ref", "--quiet", "--short", "HEAD").filter(Library::safeBranch).orElse("main");
    }

    /** A branch name the CI workflow may name: letters, digits, '.', '_', '-' and '/', not starting with '-' or '/'. */
    static boolean safeBranch(String branch) {
        return branch.matches("[\\w.][\\w./-]*") && !branch.contains("..");
    }

    // Workflows

    /** The GitHub environment the release job runs in: its protection rules decide who may use the release key. */
    static final String ENVIRONMENT = "ingot-release";

    /**
     * A YAML scalar in single quotes. Every value that comes from the repository (package path,
     * subdirectory, branch) is validated before it gets here and quoted anyway, and the shell
     * scripts read such values only from the environment, never from their own text.
     */
    static String quoted(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private String header(String what) {
        return "# Written by `ingot init --library` (Ingot " + version + "): " + what + ".\n"
                + "# See docs/release.md#publishing-a-library in https://github.com/romulofebasi/ingot.\n";
    }

    /** The job's environment lines that install Ingot: the pinned release and its archive's SHA-256. */
    private String ingotEnv() {
        return "      INGOT_VERSION: " + quoted(pin.version()) + "\n"
                + "      # The SHA-256 of ingot-<version>-linux-x64.tar.gz in that release's SHA256SUMS. Change both together.\n"
                + "      INGOT_SHA256: " + quoted(pin.sha256()) + "\n";
    }

    /**
     * The JDK, then Ingot: the pinned archive checked against INGOT_SHA256 and, for a release that
     * carries attestations (ING-105), its build provenance checked with {@code gh attestation
     * verify}: built by Ingot's release workflow, from the release's tag, on a GitHub-hosted
     * runner. The token reaches that one step, and the job's permissions stay read-only.
     */
    private String setup(String java, String indent, String condition) {
        return install(java, indent, condition) + (!pin.attested() ? ""
                : indent + "- name: Verify the build provenance of the Ingot archive\n"
                + condition
                + indent + "  working-directory: ${{ runner.temp }}\n"
                + indent + "  shell: bash\n"
                + indent + "  env:\n"
                + indent + "    GH_TOKEN: ${{ github.token }}\n"
                + indent + "  run: |\n"
                + indent + "    set -euo pipefail\n"
                + indent + "    gh attestation verify \"ingot-$INGOT_VERSION-linux-x64.tar.gz\" \\\n"
                + indent + "      --repo " + INGOT_REPO + " \\\n"
                + indent + "      --signer-workflow " + INGOT_REPO + "/.github/workflows/release.yml \\\n"
                + indent + "      --source-ref \"refs/tags/v$INGOT_VERSION\" \\\n"
                + indent + "      --deny-self-hosted-runners\n");
    }

    private static String install(String java, String indent, String condition) {
        String javaVersion = java.equals(PackageInfo.DEFAULT_JAVA) ? quoted(java) + "\n"
                : "|\n" + indent + "      " + java + "\n" + indent + "      " + PackageInfo.DEFAULT_JAVA + "\n";
        return indent + "- name: JDK\n"
                + condition
                + indent + "  uses: " + SETUP_JAVA + "\n"
                + indent + "  with:\n"
                + indent + "    distribution: temurin\n"
                + indent + "    java-version: " + javaVersion
                + indent + "- name: Install Ingot, checked against INGOT_SHA256\n"
                + condition
                + indent + "  working-directory: ${{ runner.temp }}\n"
                + indent + "  shell: bash\n"
                + indent + "  run: |\n"
                + indent + "    set -euo pipefail\n"
                + indent + "    a=\"ingot-$INGOT_VERSION-linux-x64.tar.gz\"\n"
                + indent + "    curl -fsSL --retry 3 -o \"$a\" \"https://github.com/romulofebasi/ingot/releases/download/v$INGOT_VERSION/$a\"\n"
                + indent + "    printf '%s  %s\\n' \"$INGOT_SHA256\" \"$a\" | sha256sum -c -\n"
                + indent + "    tar -xzf \"$a\"\n"
                + indent + "    printf '%s\\n' \"$RUNNER_TEMP/ingot-$INGOT_VERSION-linux-x64\" >> \"$GITHUB_PATH\"\n";
    }

    private static String workingDirectory(Target t) {
        return t.subdir().isEmpty() ? "" : "    defaults:\n      run:\n        working-directory: " + quoted(t.subdir()) + "\n";
    }

    String releaseWorkflow(Target t, String java) {
        String name = "Ingot release" + (t.subdir().isEmpty() ? "" : " (" + t.subdir() + ")");
        return "name: " + quoted(name) + "\n\n"
                + header("the API diff gate and signed releases of " + t.path())
                + "#\n"
                + "# Pull requests: `ingot release <level>` as a dry run, the API diff gate. The level is minor, or\n"
                + "# major when the pull request has the label \"" + MAJOR_LABEL + "\", so a change that removes or changes\n"
                + "# public API fails this check until the label says a major release is intended. The job has a\n"
                + "# read-only token and no secret.\n"
                + "#\n"
                + "# Manual run (Actions, Run workflow, a level) on the default branch, in two jobs:\n"
                + "# - build: `ingot release <level> --yes` compares the API and creates the tag. It builds code,\n"
                + "#   annotation processors included, so it has no key, no environment and a read-only token.\n"
                + "# - sign: in the environment \"" + ENVIRONMENT + "\", on a fresh checkout and without Ingot or a\n"
                + "#   build, it makes the same tag from the build job's message, signs it with the dedicated SSH\n"
                + "#   key in the environment secret " + SECRET + " (no passphrase), checks the signature\n"
                + "#   against TRUST.md and pushes that one tag. Nothing the build job ran reaches this job.\n"
                + "# Anyone who can run this workflow can use the key, so give the environment required reviewers\n"
                + "# and limit its deployment branches to the default branch. Without the secret, the run prints\n"
                + "# the commands to sign and push from your machine, which stays the recommended path. gitsign is\n"
                + "# not used: Ingot reports gitsign tags as UNSUPPORTED, which consumers in require mode refuse.\n"
                + "\n"
                + "on:\n"
                + "  pull_request:\n"
                + "    types: [opened, synchronize, reopened, labeled, unlabeled]\n"
                + "  workflow_dispatch:\n"
                + "    inputs:\n"
                + "      level:\n"
                + "        description: The level to release\n"
                + "        required: true\n"
                + "        type: choice\n"
                + "        options:\n"
                + "          - patch\n"
                + "          - minor\n"
                + "          - major\n"
                + "\n"
                + "permissions:\n"
                + "  contents: read\n"
                + "\n"
                + "concurrency:\n"
                + "  group: ingot-release" + t.suffix() + "-${{ github.event_name }}-${{ github.ref }}\n"
                + "  cancel-in-progress: false\n"
                + "\n"
                + "jobs:\n"
                + "  api-diff:\n"
                + "    name: API diff gate\n"
                + "    if: github.event_name == 'pull_request'\n"
                + "    runs-on: ubuntu-latest\n"
                + "    timeout-minutes: 30\n"
                + workingDirectory(t)
                + "    env:\n"
                + ingotEnv()
                + "      LEVEL: ${{ contains(github.event.pull_request.labels.*.name, '" + MAJOR_LABEL + "') && 'major' || 'minor' }}\n"
                + "    steps:\n"
                + "      - name: Checkout, with the tags\n"
                + "        uses: " + CHECKOUT + "\n"
                + "        with:\n"
                + "          fetch-depth: 0\n"
                + "          persist-credentials: false\n"
                + setup(java, "      ", "")
                + "      - name: API diff against the last release\n"
                + "        run: ingot release \"$LEVEL\"\n"
                + "\n"
                + "  build:\n"
                + "    name: Compare the API and create the tag, without the key\n"
                + "    if: github.event_name == 'workflow_dispatch' && github.ref == format('refs/heads/{0}', github.event.repository.default_branch)\n"
                + "    runs-on: ubuntu-latest\n"
                + "    timeout-minutes: 30\n"
                + "    permissions:\n"
                + "      contents: read\n"
                + workingDirectory(t)
                + "    env:\n"
                + ingotEnv()
                + "      LEVEL: ${{ inputs.level }}\n"
                + "      TAG_PREFIX: " + quoted(t.tagPrefix()) + "\n"
                + "    outputs:\n"
                + "      tag: ${{ steps.tag.outputs.tag }}\n"
                + "      message: ${{ steps.tag.outputs.message }}\n"
                + "    steps:\n"
                + "      - name: Checkout, with the tags\n"
                + "        uses: " + CHECKOUT + "\n"
                + "        with:\n"
                + "          fetch-depth: 0\n"
                + "          persist-credentials: false\n"
                + setup(java, "      ", "")
                + "      - name: Compare the API and create the tag\n"
                + "        id: tag\n"
                + "        shell: bash\n"
                + "        run: |\n"
                + "          set -euo pipefail\n"
                + "          git config user.name 'github-actions[bot]'\n"
                + "          git config user.email '41898282+github-actions[bot]@users.noreply.github.com'\n"
                + "          git tag --list | LC_ALL=C sort > \"$RUNNER_TEMP/ingot-tags-before\"\n"
                + "          ingot release \"$LEVEL\" --yes\n"
                + "          git tag --list | LC_ALL=C sort | LC_ALL=C comm -13 \"$RUNNER_TEMP/ingot-tags-before\" - > \"$RUNNER_TEMP/ingot-tags-new\"\n"
                + "          if [ \"$(grep -c . \"$RUNNER_TEMP/ingot-tags-new\" || true)\" != 1 ]; then\n"
                + "            printf '%s\\n' '::error::ingot release must create exactly one tag; new tags:'\n"
                + "            cat \"$RUNNER_TEMP/ingot-tags-new\"\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          tag=$(cat \"$RUNNER_TEMP/ingot-tags-new\")\n"
                + "          if [[ \"$tag\" != \"$TAG_PREFIX\"v* || ! \"$tag\" =~ ^[A-Za-z0-9._/-]+$ ]]; then\n"
                + "            printf '::error::unexpected tag %s\\n' \"$tag\"\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          if [ \"$(git rev-parse \"$tag^{commit}\")\" != \"$GITHUB_SHA\" ]; then\n"
                + "            printf '::error::%s does not tag the commit this run was started on\\n' \"$tag\"\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          printf 'tag=%s\\n' \"$tag\" >> \"$GITHUB_OUTPUT\"\n"
                + "          # The message, without the tag header, as base64: data for the sign job, never script text.\n"
                + "          printf 'message=%s\\n' \"$(git cat-file tag \"$tag\" | sed '1,/^$/d' | base64 | tr -d '\\n')\" >> \"$GITHUB_OUTPUT\"\n"
                + "\n"
                + "  sign:\n"
                + "    name: Sign and push the tag\n"
                + "    needs: build\n"
                + "    runs-on: ubuntu-latest\n"
                + "    timeout-minutes: 10\n"
                + "    environment: " + ENVIRONMENT + "\n"
                + "    permissions:\n"
                + "      contents: write\n"
                + workingDirectory(t)
                + "    env:\n"
                + "      LEVEL: ${{ inputs.level }}\n"
                + "      PACKAGE: " + quoted(t.path()) + "\n"
                + "      PACKAGE_DIR: " + quoted(t.subdir().isEmpty() ? "." : t.subdir()) + "\n"
                + "      TAG_PREFIX: " + quoted(t.tagPrefix()) + "\n"
                + "      DEFAULT_BRANCH: ${{ github.event.repository.default_branch }}\n"
                + "      HAS_KEY: ${{ secrets." + SECRET + " != '' }}\n"
                + "    steps:\n"
                + "      - name: Without a release key, print the commands to run on your machine\n"
                + "        if: env.HAS_KEY != 'true'\n"
                + "        working-directory: ${{ runner.temp }}\n"
                + "        shell: bash\n"
                + "        run: |\n"
                + "          printf '%s\\n' 'There is no " + SECRET + " secret in the " + ENVIRONMENT + " environment, so nothing is signed here.'\n"
                + "          printf '%s\\n' 'Release from your machine, signed with your own key (docs/release.md#publishing-a-library):' ''\n"
                + "          printf '  git switch %s && git pull --ff-only\\n' \"$DEFAULT_BRANCH\"\n"
                + "          printf '  cd %s\\n' \"$PACKAGE_DIR\"\n"
                + "          printf '  ingot release %s --yes --sign --package %s\\n' \"$LEVEL\" \"$PACKAGE\"\n"
                + "          printf '%s\\n' '  git push origin <the tag it prints>'\n"
                + "      # A fresh checkout and no Ingot, JDK or build: nothing the build job ran can reach this job.\n"
                + "      - name: Checkout\n"
                + "        if: env.HAS_KEY == 'true'\n"
                + "        uses: " + CHECKOUT + "\n"
                + "        with:\n"
                + "          persist-credentials: false\n"
                + "      - name: Sign the tag with the release key and check it against TRUST.md\n"
                + "        if: env.HAS_KEY == 'true'\n"
                + "        shell: bash\n"
                + "        env:\n"
                + "          " + SECRET + ": ${{ secrets." + SECRET + " }}\n"
                + "          TAG: ${{ needs.build.outputs.tag }}\n"
                + "          MESSAGE: ${{ needs.build.outputs.message }}\n"
                + "        run: |\n"
                + "          set -euo pipefail\n"
                + "          export PATH=/usr/bin:/bin\n"
                + "          ssh=/usr/bin/ssh-keygen\n"
                + "          if [ ! -x \"$ssh\" ]; then printf '%s\\n' '::error::/usr/bin/ssh-keygen is missing'; exit 1; fi\n"
                + "          git=(git -c core.hooksPath=/dev/null -c gpg.format=ssh -c gpg.ssh.program=\"$ssh\")\n"
                + "          key=\"$RUNNER_TEMP/ingot-release-key\"\n"
                + "          trap 'rm -f \"$key\"' EXIT\n"
                + "          (umask 077 && printf '%s\\n' \"$" + SECRET + "\" > \"$key\")\n"
                + "          unset " + SECRET + "\n"
                + "          if [[ \"$TAG\" != \"$TAG_PREFIX\"v* || ! \"$TAG\" =~ ^[A-Za-z0-9._/-]+$ ]]; then\n"
                + "            printf '::error::unexpected tag %s\\n' \"$TAG\"\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          if [ \"$(\"${git[@]}\" rev-parse HEAD)\" != \"$GITHUB_SHA\" ]; then\n"
                + "            printf '%s\\n' '::error::the checkout is not the commit the build job tagged'\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          message=\"$RUNNER_TEMP/ingot-tag-message\"\n"
                + "          printf '%s' \"$MESSAGE\" | base64 -d > \"$message\"\n"
                + "          if grep -q -e '^ingot-package:' -e '-----BEGIN' \"$message\"; then\n"
                + "            printf '%s\\n' '::error::the message from the build job names a package or holds a signature block; nothing is signed'\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          # The line bind = \"message\" rules need, as ingot release --sign --package writes it.\n"
                + "          printf '\\ningot-package: %s\\n' \"$PACKAGE\" >> \"$message\"\n"
                + "          trusted=$(sed -n 's/^[a-z0-9._-]* = { ssh = \"\\([^\"]*\\)\" }$/\\1/p' TRUST.md)\n"
                + "          if [ -z \"$trusted\" ] || [ \"$(printf '%s\\n' \"$trusted\" | grep -c .)\" != 1 ]; then\n"
                + "            printf '%s\\n' '::error::TRUST.md must name exactly one SSH signer, the public half of the release key'\n"
                + "            exit 1\n"
                + "          fi\n"
                + "          printf 'ingot-release namespaces=\"git\" %s\\n' \"$trusted\" > \"$RUNNER_TEMP/ingot-allowed-signers\"\n"
                + "          \"${git[@]}\" -c user.name='github-actions[bot]' -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \\\n"
                + "            -c user.signingkey=\"$key\" tag -s --cleanup=verbatim -F \"$message\" \"$TAG\" HEAD\n"
                + "          rm -f \"$key\"\n"
                + "          # Only the exit status and ssh-keygen's own line count, never the tag message.\n"
                + "          if \"${git[@]}\" -c gpg.ssh.allowedSignersFile=\"$RUNNER_TEMP/ingot-allowed-signers\" verify-tag --raw \"$TAG\" \\\n"
                + "              > /dev/null 2> \"$RUNNER_TEMP/ingot-verify\" \\\n"
                + "            && grep -q '^Good \"git\" signature for ingot-release with ' \"$RUNNER_TEMP/ingot-verify\"; then\n"
                + "            printf 'signed %s with the key in TRUST.md\\n' \"$TAG\"\n"
                + "          else\n"
                + "            cat \"$RUNNER_TEMP/ingot-verify\"\n"
                + "            printf '%s\\n' '::error::the tag is not signed by the key in TRUST.md, so it is deleted and nothing is pushed'\n"
                + "            \"${git[@]}\" tag -d \"$TAG\"\n"
                + "            exit 1\n"
                + "          fi\n"
                + "      - name: Push the tag\n"
                + "        if: env.HAS_KEY == 'true'\n"
                + "        shell: bash\n"
                + "        env:\n"
                + "          TAG: ${{ needs.build.outputs.tag }}\n"
                + "          TOKEN: ${{ github.token }}\n"
                + "        run: |\n"
                + "          set -euo pipefail\n"
                + "          export PATH=/usr/bin:/bin\n"
                + "          # The token reaches git for this one push, through the environment, and is never stored.\n"
                + "          auth=$(printf 'x-access-token:%s' \"$TOKEN\" | base64 | tr -d '\\n')\n"
                + "          GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=http.https://github.com/.extraheader \\\n"
                + "            GIT_CONFIG_VALUE_0=\"AUTHORIZATION: basic $auth\" \\\n"
                + "            git -c core.hooksPath=/dev/null push origin \"refs/tags/$TAG\"\n";
    }

    String ciWorkflow(Target t, String java, String test, String branch) {
        String name = "Ingot CI" + (t.subdir().isEmpty() ? "" : " (" + t.subdir() + ")");
        return "name: " + quoted(name) + "\n\n"
                + header("a locked build of " + t.path())
                + "#\n"
                + "# `ingot lock --locked` fails when ingot.lock is not what ingot.toml resolves to, and the build\n"
                + "# runs with the lock as it is. Nothing is written, and no secret is used (docs/ci.md).\n"
                + "\n"
                + "on:\n"
                + "  pull_request:\n"
                + "  push:\n"
                + "    branches:\n"
                + "      - " + quoted(branch) + "\n"
                + "\n"
                + "permissions:\n"
                + "  contents: read\n"
                + "\n"
                + "jobs:\n"
                + "  build:\n"
                + "    name: Locked build\n"
                + "    runs-on: ubuntu-latest\n"
                + "    timeout-minutes: 30\n"
                + workingDirectory(t)
                + "    env:\n"
                + ingotEnv()
                + "    steps:\n"
                + "      - name: Checkout\n"
                + "        uses: " + CHECKOUT + "\n"
                + "        with:\n"
                + "          persist-credentials: false\n"
                + setup(java, "      ", "")
                + "      - name: The lock matches the manifests\n"
                + "        run: ingot lock --locked\n"
                + "      - name: Build and test with the lock\n"
                + "        run: " + test + "\n";
    }

    // Trust

    private void trust(Path dir, Target t, List<Init.Change> changes, List<String> report) {
        Key key;
        try {
            key = key(dir);
        } catch (IngotException e) {
            report.add("signing key: " + e.getMessage());
            key = null;
        }
        String name = signer(t.path());
        if (key == null) {
            report.add("TRUST.md: not proposed without a signing key. To sign releases with SSH (one key for this package):");
            report.add("    ssh-keygen -t ed25519 -f ~/.ssh/" + name + "-release -C \"" + name + " release\"");
            report.add("    git config gpg.format ssh");
            report.add("    git config user.signingkey ~/.ssh/" + name + "-release");
            report.add("  then run `ingot init --library` again to write TRUST.md (docs/trust.md)");
            return;
        }
        report.add("signing key: " + (key.ssh() ? key.fingerprint() : "openpgp:" + key.value()) + " (" + key.from() + ")");
        if (!key.ssh()) {
            report.add("    publish its public key next to TRUST.md, for consumers to copy to trust/" + name + ".asc:");
            report.add("    gpg --armor --export " + key.value() + " > " + name + ".asc");
        }
        String file = "TRUST.md";
        Path path = dir.resolve(file);
        if (Files.exists(path)) {
            String text = Detection.read(path);
            report.add("kept: " + file + " exists" + (text.contains(key.value()) ? ""
                    : "; it does not name this key (" + (key.ssh() ? key.fingerprint() : key.value()) + "), check it"));
            return;
        }
        changes.add(new Init.Change(file, null, trustFile(t, name, key), "new: the trust policy consumers copy, bind = \"message\""));
    }

    private String trustFile(Target t, String name, Key key) {
        String signer = key.ssh() ? name + " = { ssh = \"" + key.value() + "\" }"
                : name + " = { openpgp = \"trust/" + name + ".asc\", fingerprint = \"" + key.value() + "\" }";
        return "# Trusting releases of " + t.path() + "\n\n"
                + "Releases of this package are git tags (`" + t.tagPrefix() + "vX.Y.Z`) signed with the key below, and each signed\n"
                + "tag message names the package (`ingot-package: " + t.path() + "`). To have\n"
                + "[Ingot](https://github.com/romulofebasi/ingot) check every tag of it you lock, add this to the root\n"
                + "`ingot.toml` of your project:\n\n"
                + "```toml\n"
                + "[trust]\n"
                + "mode = \"require\"\n\n"
                + "[trust-signers]\n"
                + signer + "\n\n"
                + "[trust-packages]\n"
                + "\"" + t.path() + "\" = { signers = [\"" + name + "\"], bind = \"message\" }\n"
                + "```\n\n"
                + (key.ssh() ? "The key's fingerprint is `" + key.fingerprint() + "`; `ingot lock` records it as\n"
                        + "`signer = \"ssh:" + key.fingerprint() + "\"` with `binding = \"message\"`.\n"
                        : "Save the public key `" + name + ".asc` of this repository as `trust/" + name + ".asc` in your project. Its\n"
                                + "fingerprint is `" + key.value() + "`.\n")
                + "\n"
                + "If your manifest already has these tables, add only the signer and the rule. See\n"
                + "[signed tags and the trust policy](https://github.com/romulofebasi/ingot/blob/main/docs/trust.md).\n";
    }

    /** A signer name for the package: its last segment, lower case, as [trust-signers] accepts it. */
    static String signer(String path) {
        String last = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
        return last.isEmpty() ? "release" : last;
    }

    /**
     * The key consumers trust: {@code --release-key}, else the one git signs tags with
     * ({@code gpg.format}, {@code user.signingkey}). Only a public key file is ever read.
     */
    private Key key(Path dir) {
        if (request.releaseKey() != null) {
            return sshFile(request.releaseKey(), "--release-key").orElseThrow();
        }
        String format = gitOut(dir, "config", "--get", "gpg.format").orElse("openpgp").toLowerCase(Locale.ROOT);
        String value = gitOut(dir, "config", "--get", "user.signingkey").orElse("");
        if (format.equals("x509")) {
            throw new IngotException("gpg.format is x509 (gitsign or S/MIME), which Ingot reports as UNSUPPORTED and require mode"
                    + " refuses (docs/trust.md#sigstore-and-gitsign); sign releases with an SSH or OpenPGP key");
        }
        if (value.isEmpty()) {
            return null;
        }
        if (format.equals("ssh")) {
            String literal = value.startsWith("key::") ? value.substring(5) : value;
            if (SSH_LINE.matcher(literal).matches()) {
                return sshKey(literal, "user.signingkey").orElseThrow();
            }
            Path file = expand(value);
            if (file == null) {
                throw new IngotException("user.signingkey " + value + " is not a key line or a file name");
            }
            Path pub = file.getFileName().toString().endsWith(".pub") ? file : file.resolveSibling(file.getFileName() + ".pub");
            if (!Files.isRegularFile(pub)) {
                throw new IngotException("user.signingkey names " + file + ", and there is no " + pub.getFileName() + " next to it;"
                        + " Ingot reads only public keys. Pass --release-key <file>.pub");
            }
            return sshFile(pub, "user.signingkey, " + pub).orElseThrow();
        }
        String fpr = value.replaceFirst("!$", "").replaceFirst("^0[xX]", "");
        if (FINGERPRINT.matcher(fpr).matches()) {
            return new Key(false, fpr.toUpperCase(Locale.ROOT), null, "user.signingkey");
        }
        throw new IngotException("user.signingkey is " + value + ", not a full OpenPGP fingerprint; run `gpg --fingerprint " + value
                + "` and set user.signingkey to the 40 hex digits it prints, or pass --release-key <file>.pub");
    }

    private Path expand(String value) {
        try {
            if (value.startsWith("~/") && request.userHome() != null) {
                return request.userHome().resolve(value.substring(2));
            }
            Path p = Path.of(value);
            return p.isAbsolute() ? p : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** The SSH public key in {@code file}, which must be a {@code .pub} file: a private key is never read. */
    private static Optional<Key> sshFile(Path file, String from) {
        if (!file.getFileName().toString().endsWith(".pub")) {
            throw new Usage(from + " " + file + " is not a .pub file; Ingot reads only the public half of a key");
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new Usage("cannot read " + from + " " + file + ": " + e.getMessage());
        }
        Optional<Key> key = sshKey(text, from);
        if (key.isEmpty()) {
            throw new Usage(from + " " + file + " does not hold one SSH public key line");
        }
        return key;
    }

    /** The key of an SSH public key line, without its comment, and its SHA-256 fingerprint as ssh-keygen prints it. */
    private static Optional<Key> sshKey(String line, String from) {
        java.util.regex.Matcher m = SSH_LINE.matcher(line.strip());
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            byte[] blob = Base64.getDecoder().decode(m.group(2));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(blob);
            String fpr = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
            return Optional.of(new Key(true, m.group(1) + " " + m.group(2), fpr, from));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // The badge

    private static void badge(Path dir, List<Init.Change> changes, List<String> report) {
        String file = "README.md";
        Path path = dir.resolve(file);
        if (!Files.isRegularFile(path)) {
            report.add("badge: there is no " + file + "; add this line at its top:");
            report.add("    " + BADGE);
            return;
        }
        String before = Detection.read(path);
        if (before.contains("febasi.com.br/badges/ingot/package") || before.contains("[![ingot: package]")) {
            return;
        }
        Optional<String> after = withBadge(before);
        if (after.isEmpty()) {
            report.add("badge: " + file + " is not edited, because its first line is not a \"# \" heading; add this line at its top:");
            report.add("    " + BADGE);
            return;
        }
        changes.add(new Init.Change(file, before, after.get(), "the ingot: package badge"));
    }

    /** {@code text} with the badge under its first heading, at the end of the badge row there, or empty when there is none. */
    static Optional<String> withBadge(String text) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        int heading = 0;
        while (heading < lines.size() && lines.get(heading).isBlank()) {
            heading++;
        }
        if (heading == lines.size() || !lines.get(heading).startsWith("# ")) {
            return Optional.empty();
        }
        int next = heading + 1;
        while (next < lines.size() && lines.get(next).isBlank()) {
            next++;
        }
        if (next < lines.size() && isBadge(lines.get(next))) {
            int end = next;
            while (end + 1 < lines.size() && isBadge(lines.get(end + 1))) {
                end++;
            }
            lines.add(end + 1, BADGE);
        } else {
            lines.add(heading + 1, "");
            lines.add(heading + 2, BADGE);
            if (heading + 3 < lines.size() && !lines.get(heading + 3).isBlank()) {
                lines.add(heading + 3, "");
            }
        }
        return Optional.of(String.join(nl, lines));
    }

    private static boolean isBadge(String line) {
        String s = line.strip();
        return s.startsWith("[![") || s.startsWith("![");
    }

    // git

    /** The stripped output of a git command that succeeded, or empty. */
    private Optional<String> gitOut(Path dir, String... args) {
        try {
            GitRunner.Result r = git.run(dir, List.of(args));
            return r.exitCode() == 0 ? Optional.of(r.out().strip()) : Optional.empty();
        } catch (IngotException e) {
            return Optional.empty();
        }
    }
}
