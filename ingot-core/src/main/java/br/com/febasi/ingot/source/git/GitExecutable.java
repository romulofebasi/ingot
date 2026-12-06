package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.parallel.Threads;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.OwnerOnly;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Chooses the git executable {@link GitRunner} starts (ING-57, docs/security.md#the-git-binary).
 * By default it is {@code git} from {@code PATH}, as ADR-0005 states. One case differs: on macOS,
 * when the git on {@code PATH} is the system shim {@code /usr/bin/git}, which runs {@code xcrun}
 * on every call (about 10 ms), Ingot runs the git the shim would run, found once per process with
 * {@code /usr/bin/xcrun --find git}, but only when that file is a regular executable inside the
 * active developer directory ({@code xcode-select -p}) or the Command Line Tools, that root
 * belongs to root or the current user, and the file and every directory up to that root belong to
 * root or the owner of that root and are not writable by group or others. Any doubt keeps the git
 * on {@code PATH}. {@code INGOT_GIT} overrides the choice: an absolute path (a {@code .exe} on
 * Windows), or {@code path} to keep the git on {@code PATH}.
 */
final class GitExecutable {
    /** The environment variable that overrides the choice. */
    static final String ENV = "INGOT_GIT";
    /** The value of {@link #ENV} that keeps the git on {@code PATH}. */
    static final String PATH_KEYWORD = "path";
    /** What {@link GitRunner} starts when the git on {@code PATH} is kept. */
    static final String ON_PATH = "git";

    private static final System.Logger LOG = System.getLogger(GitExecutable.class.getName());
    private static final Set<PosixFilePermission> WRITABLE_BY_OTHERS =
            Set.of(PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE);
    private static final int MAX_OUTPUT = 4096;

    /**
     * The machine the choice is made on; tests replace it.
     *
     * @param shim the system shim, {@code /usr/bin/git}
     * @param xcrun the tool that finds the shim's git, {@code /usr/bin/xcrun}
     * @param xcodeSelect the tool that prints the active developer directory, {@code /usr/bin/xcode-select}
     * @param commandLineTools {@code /Library/Developer/CommandLineTools}
     * @param owner the name of the owner of a file, not following links
     * @param user the user Ingot runs as
     * @param timeout how long {@code xcrun} and {@code xcode-select} may take
     */
    record Host(String os, Map<String, String> env, Path shim, Path xcrun, Path xcodeSelect, Path commandLineTools,
            Function<Path, String> owner, String user, Duration timeout) {
        static Host system() {
            return new Host(System.getProperty("os.name", ""), System.getenv(), Path.of("/usr/bin/git"),
                    Path.of("/usr/bin/xcrun"), Path.of("/usr/bin/xcode-select"),
                    Path.of("/Library/Developer/CommandLineTools"), GitExecutable::ownerName,
                    System.getProperty("user.name", ""), Duration.ofSeconds(5));
        }
    }

    /** The executable to start and why it was chosen. */
    record Choice(String executable, String reason) {}

    private record Cached(List<String> key, Choice choice, String error) {}

    /** Where {@code xcode-select -s} records the active developer directory. */
    private static final Path XCODE_SELECT_LINK = Path.of("/var/db/xcode_select_link");

    /** The choice of this process. */
    static final Cache SYSTEM = new Cache(Host::system, GitExecutable::systemKey);

    private GitExecutable() {}

    /**
     * A choice made once and made again when its key changes, or when the chosen executable
     * cannot be started (a long-lived Gradle daemon outlives an Xcode update).
     */
    static final class Cache {
        private final Supplier<Host> host;
        private final Supplier<List<String>> key;
        // Not a monitor: xcrun runs under it, and before Java 24 a virtual thread blocked under a monitor pins its carrier.
        private final ReentrantLock lock = new ReentrantLock();
        private volatile Cached cached;

        Cache(Supplier<Host> host, Supplier<List<String>> key) {
            this.host = host;
            this.key = key;
        }

        /**
         * The executable to start.
         *
         * @throws IngotException when {@code INGOT_GIT} names a git Ingot does not trust
         */
        String get() {
            return choice().executable();
        }

        /**
         * The executable to start and why it was chosen.
         *
         * @throws IngotException when {@code INGOT_GIT} names a git Ingot does not trust
         */
        Choice choice() {
            List<String> k = key.get();
            Cached c = cached;
            if (c == null || !c.key().equals(k)) {
                lock.lock();
                try {
                    c = cached;
                    if (c == null || !c.key().equals(k)) {
                        c = compute(k);
                        cached = c;
                    }
                } finally {
                    lock.unlock();
                }
            }
            if (c.error() != null) {
                throw new IngotException(c.error());
            }
            return c.choice();
        }

        /**
         * {@code executable}, a choice of this cache, could not be started: chooses once more, and
         * keeps the git on {@code PATH} when the new choice is the same file. Returns what to start
         * instead, or {@code null} when there is nothing else to try.
         */
        String failed(String executable) {
            if (executable.equals(ON_PATH)) {
                return null;
            }
            lock.lock();
            try {
                Cached c = cached;
                if (c == null || c.choice() == null) {
                    return null;
                }
                if (!c.choice().executable().equals(executable)) {
                    // Another thread chose again already.
                    return c.choice().executable();
                }
                Cached again = compute(c.key());
                if (again.choice() != null && again.choice().executable().equals(executable)) {
                    again = new Cached(c.key(), new Choice(ON_PATH, executable + " could not be started"), null);
                }
                cached = again;
                LOG.log(System.Logger.Level.DEBUG, () -> "ingot: " + executable + " could not be started; chose again");
                return again.choice() == null ? null : again.choice().executable();
            } finally {
                lock.unlock();
            }
        }

        private Cached compute(List<String> k) {
            try {
                return new Cached(k, choose(host.get()), null);
            } catch (IngotException e) {
                return new Cached(k, null, e.getMessage());
            }
        }
    }

    /**
     * The values a choice of this process depends on: {@code INGOT_GIT}, {@code PATH},
     * {@code DEVELOPER_DIR} (a Gradle daemon runs builds with different environments) and the
     * developer directory {@code xcode-select -s} chose.
     */
    private static List<String> systemKey() {
        Map<String, String> env = System.getenv();
        String selected = null;
        try {
            selected = Files.readSymbolicLink(XCODE_SELECT_LINK).toString();
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            // Not macOS, or nothing selected: the environment is the whole key.
        }
        return Arrays.asList(env.get(ENV), env.get("PATH"), env.get("DEVELOPER_DIR"), selected);
    }

    /** The executable for this process ({@link #SYSTEM}). */
    static String system() {
        return SYSTEM.get();
    }

    /** Chooses the executable on {@code host}. */
    static Choice choose(Host host) {
        String override = host.env().get(ENV);
        Choice choice;
        if (override != null && !override.isEmpty()) {
            choice = override.equals(PATH_KEYWORD)
                    ? new Choice(ON_PATH, ENV + "=" + PATH_KEYWORD)
                    : new Choice(overridden(host, override), ENV);
        } else {
            choice = automatic(host);
        }
        LOG.log(System.Logger.Level.DEBUG, () -> "ingot: git executable " + choice.executable() + " (" + choice.reason() + ")");
        return choice;
    }

    private static Choice automatic(Host host) {
        if (!host.os().toLowerCase(Locale.ROOT).startsWith("mac")) {
            return new Choice(ON_PATH, "not macOS");
        }
        Path onPath = firstOnPath(host.env().get("PATH"));
        Path shim = realPath(host.shim());
        if (onPath == null || !onPath.equals(shim)) {
            return new Choice(ON_PATH, "the git on PATH is not the shim " + host.shim());
        }
        Optional<String> found = firstLine(host.xcrun(), List.of("--find", "git"), host.timeout());
        if (found.isEmpty()) {
            return new Choice(ON_PATH, "xcrun --find git gave no answer");
        }
        Optional<String> developer = firstLine(host.xcodeSelect(), List.of("-p"), host.timeout());
        List<Path> roots = new ArrayList<>();
        developer.map(GitExecutable::absolute).map(GitExecutable::realPath).ifPresent(roots::add);
        Path tools = realPath(host.commandLineTools());
        if (tools != null) {
            roots.add(tools);
        }
        Path candidate = absolute(found.get());
        if (candidate == null) {
            return new Choice(ON_PATH, "xcrun gave a relative path " + found.get());
        }
        Path real = realPath(candidate);
        if (real == null || !Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(real)) {
            return new Choice(ON_PATH, candidate + " is not an executable file");
        }
        for (Path root : roots) {
            if (real.startsWith(root) && !real.equals(root)) {
                String rootOwner = host.owner().apply(root);
                if (rootOwner == null || !owners(host.user()).contains(rootOwner)) {
                    // Several admins can write /Applications; one could install an Xcode of their own.
                    return new Choice(ON_PATH, root + " belongs to " + rootOwner + ", neither root nor " + host.user());
                }
                String refusal = untrusted(host, real, root, owners(rootOwner));
                return refusal == null
                        ? new Choice(real.toString(), "the git the shim runs")
                        : new Choice(ON_PATH, refusal);
            }
        }
        return new Choice(ON_PATH, real + " is outside the developer directory " + roots);
    }

    private static String overridden(Host host, String value) {
        Path given = absolute(value);
        if (given == null) {
            throw refused(value, "it is not an absolute path");
        }
        Path real = realPath(given);
        if (windows(host.os()) && (real == null || !real.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe"))) {
            // Git's arguments carry URLs from manifests; a .cmd or .bat would pass them through cmd.exe.
            throw refused(value, "on Windows it must be a .exe file");
        }
        if (real == null || !Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(real)) {
            throw refused(value, "it is not an executable file");
        }
        String refusal = untrusted(host, real, real.getParent(), owners(host.user()));
        if (refusal != null) {
            throw refused(value, refusal);
        }
        return real.toString();
    }

    private static boolean windows(String os) {
        return os.toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /** Root and {@code also}, when it names someone. */
    private static Set<String> owners(String also) {
        return also == null || also.isEmpty() || also.equals("root") ? Set.of("root") : Set.of("root", also);
    }

    private static IngotException refused(String value, String why) {
        return new IngotException(ENV + "=" + value + " is not used: " + why + ". Set " + ENV
                + " to the absolute path of a git executable that only you or root can change, or to "
                + PATH_KEYWORD + " to run the git on PATH (docs/security.md#the-git-binary).");
    }

    /**
     * Why {@code file} and every directory from its parent up to {@code root} are not trusted, or
     * {@code null}: each must belong to one of {@code owners} and not be writable by group or others.
     * Without POSIX permissions (Windows) each must belong to the user, an administrator, LocalSystem
     * or TrustedInstaller, and its ACL must let no one else change it ({@link OwnerOnly#aclProblem});
     * on a file system with neither, nothing is checked.
     */
    private static String untrusted(Host host, Path file, Path root, Set<String> owners) {
        for (Path p = file; p != null; p = p.getParent()) {
            Set<PosixFilePermission> permissions;
            try {
                permissions = Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS);
            } catch (UnsupportedOperationException e) {
                String problem = OwnerOnly.aclProblem(p, true);
                if (problem != null || p.equals(root)) {
                    return problem;
                }
                continue;
            } catch (IOException e) {
                return "cannot read the permissions of " + p;
            }
            if (permissions.stream().anyMatch(WRITABLE_BY_OTHERS::contains)) {
                return p + " is writable by group or others";
            }
            String owner = host.owner().apply(p);
            if (owner == null || !owners.contains(owner)) {
                return p + " belongs to " + owner + ", not to " + owners;
            }
            if (p.equals(root)) {
                return null;
            }
        }
        return file + " is not inside " + root;
    }

    /**
     * The real path of the first executable {@code git} on {@code path}, or {@code null} when
     * there is none or a relative entry comes first (it would be resolved against the directory
     * git runs in, which changes from call to call).
     */
    static Path firstOnPath(String path) {
        if (path == null) {
            return null;
        }
        for (String entry : path.split(java.io.File.pathSeparator, -1)) {
            Path dir = absolute(entry);
            if (dir == null) {
                return null;
            }
            Path git = dir.resolve(ON_PATH);
            if (Files.isRegularFile(git) && Files.isExecutable(git)) {
                return realPath(git);
            }
        }
        return null;
    }

    /**
     * The first line {@code tool} prints, or empty when it fails, prints nothing or runs longer
     * than {@code timeout}. Arguments are fixed strings; nothing secret is passed.
     */
    private static Optional<String> firstLine(Path tool, List<String> args, Duration timeout) {
        List<String> command = new ArrayList<>();
        command.add(tool.toString());
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            return Optional.empty();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread reader = Threads.start(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] buffer = new byte[512];
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    if (out.size() < MAX_OUTPUT) {
                        out.write(buffer, 0, Math.min(n, MAX_OUTPUT - out.size()));
                    }
                }
            } catch (IOException ignored) {
                // The process ended or was killed; what was read is all there is.
            }
        });
        try {
            if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                return Optional.empty();
            }
            reader.join(Math.max(1, timeout.toMillis())); // join(Duration) is Java 19; at least 1 ms, since 0 waits forever
        } catch (InterruptedException e) {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
        if (p.exitValue() != 0) {
            return Optional.empty();
        }
        String text = out.toString(StandardCharsets.UTF_8);
        int end = text.indexOf('\n');
        String line = (end < 0 ? text : text.substring(0, end)).strip();
        return line.isEmpty() ? Optional.empty() : Optional.of(line);
    }

    private static Path absolute(String value) {
        try {
            Path p = Path.of(value);
            return value.isEmpty() || !p.isAbsolute() ? null : p.normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static Path realPath(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static String ownerName(Path p) {
        try {
            return Files.getOwner(p, LinkOption.NOFOLLOW_LINKS).getName();
        } catch (IOException | UnsupportedOperationException e) {
            return null;
        }
    }
}
