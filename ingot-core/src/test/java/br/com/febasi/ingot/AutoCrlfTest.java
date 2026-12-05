package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-65 (ADR-0028, line endings): {@code core.autocrlf} never changes hashed content. Trees are
 * read from git objects, so line endings are what the commit holds, whatever the configuration of
 * the repository Ingot reads from. Shown with {@code core.autocrlf=true} and {@code core.eol=crlf}
 * in the package's repository, a {@code .gitattributes} that asks for CRLF, and the same settings
 * written into Ingot's own mirror before a second home materializes the tree from it.
 */
class AutoCrlfTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String CRLF_CONFIG = "[core]\n\tautocrlf = true\n\teol = crlf\n";

    @TempDir
    Path tmp;

    @Test
    void autocrlfNeverChangesTheHashOrTheBytesOfATree() throws Exception {
        GitFixture lib = GitFixture.create(tmp.resolve("repos").resolve("lib"));
        lib.git("config", "core.autocrlf", "true");
        lib.git("config", "core.eol", "crlf");
        String manifest = GitFixture.packageManifest("lib");
        String attributes = "* text=auto\n*.txt text eol=crlf\n";
        lib.manifest(manifest);
        lib.file(".gitattributes", attributes);
        lib.file("src/main/resources/data.txt", "one\ntwo\n");
        lib.commit("first");
        lib.tag("v1.0.0");
        String expected = new ContentHash()
                .add(".gitattributes", bytes(attributes))
                .add("ingot.toml", bytes(manifest))
                .add("src/main/resources/data.txt", bytes("one\ntwo\n"))
                .value();

        Path app = Files.createDirectories(tmp.resolve("app"));
        Files.writeString(app.resolve("ingot.toml"), GitFixture.packageManifest("app",
                "\"" + LIB + "\" = { version = \"1.0.0\", git = \"" + lib.url() + "\" }"));

        Workspace.LockResult first = lock(app, tmp.resolve("home"));
        assertEquals(expected, first.lockfile().find(LIB).orElseThrow().hash());
        assertLf(first.sources().get(LIB).directory());

        // A second home whose mirror is configured to convert, as a user's git configuration could.
        Path second = tmp.resolve("home2");
        copy(tmp.resolve("home").resolve("git"), second.resolve("git"));
        int configured = 0;
        try (Stream<Path> walk = Files.walk(second.resolve("git"))) {
            for (Path config : walk.filter(p -> p.getFileName().toString().equals("config") && Files.isRegularFile(p)).toList()) {
                Files.writeString(config, CRLF_CONFIG, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
                configured++;
            }
        }
        assertFalse(configured == 0, "the mirror has a configuration");
        Files.delete(app.resolve("ingot.lock"));
        Workspace.LockResult again = lock(app, second);
        assertEquals(expected, again.lockfile().find(LIB).orElseThrow().hash());
        assertLf(again.sources().get(LIB).directory());
    }

    private static Workspace.LockResult lock(Path app, Path home) {
        return new Workspace(app, new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(2)).lock(false, true);
    }

    private static void assertLf(Path tree) throws Exception {
        assertArrayEquals(bytes("one\ntwo\n"), Files.readAllBytes(tree.resolve("src/main/resources/data.txt")));
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static void copy(Path from, Path to) throws Exception {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        }
    }
}
