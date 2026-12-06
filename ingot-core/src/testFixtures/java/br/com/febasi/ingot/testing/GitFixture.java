package br.com.febasi.ingot.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A real git repository in a temporary directory, for tests that exercise Ingot against
 * git itself. Nothing touches the network; repositories are fetched through file:// URLs.
 */
public final class GitFixture {
    private final Path dir;
    /** Files committed as executable ({@code 100755}) whatever the file system records. */
    private final Set<String> executables = new LinkedHashSet<>();

    private GitFixture(Path dir) {
        this.dir = dir;
    }

    /** Creates an empty repository with a {@code main} branch in {@code dir}. */
    public static GitFixture create(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        GitFixture f = new GitFixture(dir);
        f.git("init", "--quiet", "-b", "main");
        return f;
    }

    public Path directory() {
        return dir;
    }

    /** The URL a manifest uses in {@code git = "..."}. */
    public String url() {
        return dir.toUri().toString();
    }

    public GitFixture file(String path, String content) {
        Path p = dir.resolve(path);
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    /**
     * Writes {@code path} and commits it as executable from now on: with its executable bit on
     * POSIX systems, and through the index where the file system has none (Windows).
     */
    public GitFixture executable(String path, String content) {
        file(path, content);
        if (!dir.resolve(path).toFile().setExecutable(true)) {
            throw new IllegalStateException("cannot make " + path + " executable");
        }
        executables.add(path);
        return this;
    }

    public GitFixture manifest(String toml) {
        return file("ingot.toml", toml);
    }

    /** Stages everything and commits; returns the full commit id. */
    public String commit(String message) {
        git("add", "-A");
        for (String path : executables) {
            git("update-index", "--chmod=+x", "--", path);
        }
        git("commit", "--quiet", "--allow-empty", "-m", message);
        return git("rev-parse", "HEAD").strip();
    }

    public GitFixture tag(String name) {
        git("tag", name);
        return this;
    }

    public GitFixture annotatedTag(String name) {
        git("tag", "-a", name, "-m", "release " + name);
        return this;
    }

    /** Points an existing tag at HEAD, as a careless or malicious maintainer would. */
    public GitFixture moveTag(String name) {
        git("tag", "-f", name);
        return this;
    }

    public String git(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "user.name=Ingot Test", "-c", "user.email=test@example.invalid",
                "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false", "-c", "init.defaultBranch=main"));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        try {
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) {
                throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + out);
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@link #packageManifest} for a package a test compiles in process: it declares
     * {@code java = "17"}, the release of the bridges' floor (ADR-0031), so the test runs on every
     * JDK the core supports, whatever the default release of a package without {@code java} is.
     */
    public static String compiledManifest(String name, String... dependencyLines) {
        return packageManifest(name, dependencyLines).replaceFirst("\n\n", "\njava = \"17\"\n\n");
    }

    /** A minimal package manifest with the given dependency lines under [dependencies]. */
    public static String packageManifest(String name, String... dependencyLines) {
        StringBuilder sb = new StringBuilder("[package]\nname = \"").append(name).append("\"\n\n[dependencies]\n");
        for (String line : dependencyLines) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }
}
