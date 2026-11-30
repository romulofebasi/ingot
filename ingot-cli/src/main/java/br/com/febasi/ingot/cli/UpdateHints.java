package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.freshness.Freshness;

import br.com.febasi.ingot.freshness.FreshnessRecords;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The one-line update hint after a command (docs/freshness.md, ADR-0015). It reads only
 * {@code ingot.toml}, {@code ingot.lock} and the freshness records, never a git host, and it
 * prints nothing unless a person is at a terminal, no CI is detected,
 * {@value #DISABLE} is not set and no hint was shown for the project in the last
 * {@link #INTERVAL}. The cheap checks come first, so a command that shows no hint pays for
 * an environment lookup and at most one small file read.
 */
final class UpdateHints {
    /** Set to any value but {@code 0} or {@code false} to turn the hints off. */
    static final String DISABLE = "INGOT_NO_UPDATE_HINTS";

    /** At most one hint per project in this interval. */
    static final Duration INTERVAL = Duration.ofHours(24);

    /** Variables that CI services set; any of them, set to anything but {@code false} or {@code 0}, means CI. */
    static final List<String> CI = List.of("CI", "CONTINUOUS_INTEGRATION", "BUILD_NUMBER", "RUN_ID", "GITHUB_ACTIONS", "GITLAB_CI",
            "BUILDKITE", "CIRCLECI", "TRAVIS", "TF_BUILD", "JENKINS_URL", "TEAMCITY_VERSION", "BITBUCKET_BUILD_NUMBER",
            "CODEBUILD_BUILD_ID", "DRONE", "APPVEYOR", "SEMAPHORE", "WOODPECKER");

    private final PrintStream err;
    private final Map<String, String> env;
    private final Path home;
    private final boolean terminal;
    private final Clock clock;

    UpdateHints(PrintStream err, Map<String, String> env, Path home, boolean terminal, Clock clock) {
        this.err = err;
        this.env = env;
        this.home = home;
        this.terminal = terminal;
        this.clock = clock;
    }

    /** Prints the hint for the project in {@code dir} when one is due. Never throws and never contacts a host. */
    void after(Path dir) {
        if (!terminal || set(env.get(DISABLE)) || inCi()) {
            return;
        }
        Instant now = clock.instant();
        try {
            Optional<Instant> last = lastShown(dir);
            if (last.isPresent() && last.get().plus(INTERVAL).isAfter(now)) {
                return;
            }
            Optional<Lockfile> lock = lock(dir);
            if (lock.isEmpty()) {
                return;
            }
            Freshness.Summary s = Freshness.summary(lock.get(), direct(manifest(dir)), new FreshnessRecords(home), now);
            Optional<String> line = message(s);
            if (line.isPresent()) {
                err.println(line.get());
                shown(dir, now);
            }
        } catch (RuntimeException e) {
            // A hint is never worth a failed command.
        }
    }

    /** The hint line for {@code s}, or empty when there is nothing to say. */
    static Optional<String> message(Freshness.Summary s) {
        List<String> parts = new ArrayList<>();
        if (s.moved() > 0) {
            parts.add(s.moved() + (s.moved() == 1 ? " locked tag" : " locked tags") + " moved on the host");
        }
        if (s.compatible() > 0) {
            parts.add(s.compatible() + (s.compatible() == 1 ? " update" : " updates") + " available");
        }
        if (s.major() > 0) {
            parts.add(s.major() + (s.major() == 1 ? " new major version" : " new major versions"));
        }
        if (parts.isEmpty() && s.unchecked() > 0) {
            parts.add(s.unchecked() + (s.unchecked() == 1 ? " package was" : " packages were") + " not checked against "
                    + (s.unchecked() == 1 ? "its host" : "their hosts") + " for " + Freshness.STALE_AFTER.toDays() + " days");
        }
        if (parts.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("ingot: " + String.join(", ", parts) + "; run `ingot outdated`");
    }

    static boolean set(String value) {
        return value != null && !value.isBlank() && !value.equals("0") && !value.equalsIgnoreCase("false");
    }

    boolean inCi() {
        return CI.stream().anyMatch(v -> set(env.get(v)));
    }

    /** The file that holds when the last hint for {@code dir} was shown. */
    Path stamp(Path dir) {
        return home.resolve(FreshnessRecords.DIRECTORY).resolve("hinted").resolve(key(dir));
    }

    private static String key(Path dir) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(dir.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d).substring(0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    Optional<Instant> lastShown(Path dir) {
        try {
            return Optional.of(Instant.ofEpochMilli(Long.parseLong(Files.readString(stamp(dir), StandardCharsets.UTF_8).strip())));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    void shown(Path dir, Instant at) {
        Path file = stamp(dir);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
            Files.writeString(tmp, Long.toString(at.toEpochMilli()), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            // Without a stamp the hint may show again sooner; never a reason to fail the command.
        }
    }

    static Set<String> direct(Manifest m) {
        Set<String> out = new HashSet<>();
        for (GitDependency d : m.gitDependencies()) {
            out.add(d.path());
        }
        for (GitDependency d : m.gitDevDependencies()) {
            out.add(d.path());
        }
        return out;
    }

    static Optional<Lockfile> lock(Path dir) {
        return Lockfile.read(dir);
    }

    /** What the lock was resolved from: the manifest, with a workspace's members' requirements (ADR-0016). */
    static Manifest manifest(Path dir) {
        Manifest root = ManifestParser.read(dir);
        return Workspace.resolutionRoot(root, Workspace.members(root, dir));
    }
}
