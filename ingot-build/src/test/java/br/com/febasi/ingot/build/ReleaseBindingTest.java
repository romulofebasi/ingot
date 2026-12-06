package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.SigningKeys;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-60: {@code ingot release --sign} writes {@code ingot-package: <path>} into the signed tag
 * message when it knows the package path, so consumers with {@code bind = "message"} rules accept
 * the tag.
 */
class ReleaseBindingTest {
    @TempDir
    Path tmp;

    private SigningKeys keys;
    private SigningKeys.SshKey key;

    private record Run(int code, String out, String err) {}

    @BeforeEach
    void keys() {
        assumeTrue(SigningKeys.sshAvailable(), "ssh-keygen is not installed");
        keys = SigningKeys.in(tmp.resolve("keys"));
        key = keys.ssh("release");
    }

    @AfterEach
    void close() {
        if (keys != null) {
            keys.close();
        }
    }

    private GitFixture repo(String name) {
        GitFixture r = GitFixture.create(tmp.resolve(name));
        r.git("config", "user.name", "Ingot Test");
        r.git("config", "user.email", "test@example.invalid");
        r.git("config", "gpg.format", "ssh");
        r.git("config", "user.signingkey", key.privateKey().toString());
        r.file(".gitignore", "build/\n");
        return r;
    }

    private Run run(Path dir, String... args) {
        Path home = tmp.resolve("home");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        GitRunner git = new GitRunner();
        ReleaseCommand command = new ReleaseCommand(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), Map.of(), home, dir,
                d -> new Workspace(d, new GitSource(home, git, w -> {}), Parallel.jobs(2)), git);
        int code = command.applyAsInt(List.of(args));
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static String message(GitFixture repo, String tag) {
        return repo.git("tag", "-l", "--format=%(contents)", tag);
    }

    @Test
    void aWorkspaceMemberNamesItsPackagePath() {
        GitFixture mono = repo("mono");
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\nmembers = [\"ledger\"]\n");
        mono.file("ledger/ingot.toml", GitFixture.packageManifest("ledger"));
        mono.commit("ledger");

        Run r = run(mono.directory(), "release", "--member", "ledger", "--yes", "--sign");

        assertEquals(0, r.code(), r.err());
        String text = message(mono, "ledger/v0.1.0");
        assertTrue(text.contains("\ningot-package: example.com/acme/mono/ledger\n"), text);
        assertTrue(text.contains("-----BEGIN SSH SIGNATURE-----"), text);
        assertTrue(text.indexOf("ingot-package:") < text.indexOf("-----BEGIN SSH SIGNATURE-----"), "the line is signed");
    }

    @Test
    void aSinglePackageNamesThePathGivenWithPackage() {
        GitFixture lib = repo("lib");
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.file("src/main/java/lib/Lib.java", "package lib;\n\npublic class Lib {}\n");
        // A commit is built with the lock it holds, and the second release builds the first.
        new Workspace(lib.directory(), new GitSource(tmp.resolve("home"), new GitRunner(), w -> {}), Parallel.jobs(2)).lock(false, true);
        lib.commit("lib");

        Run unnamed = run(lib.directory(), "release", "--yes", "--sign");
        assertEquals(0, unnamed.code(), unnamed.err());
        assertFalse(message(lib, "v0.1.0").contains("ingot-package:"));
        assertTrue(unnamed.err().contains("--package"), "says how to name it: " + unnamed.err());

        lib.file("NOTES.md", "next\n");
        lib.commit("next");
        Run named = run(lib.directory(), "release", "patch", "--yes", "--sign", "--package", "example.com/acme/lib");
        assertEquals(0, named.code(), named.err());
        assertTrue(message(lib, "v0.1.1").contains("\ningot-package: example.com/acme/lib\n"), message(lib, "v0.1.1"));
    }

    @Test
    void packageIsCheckedAndNeedsSign() {
        GitFixture mono = repo("mono");
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\nmembers = [\"ledger\"]\n");
        mono.file("ledger/ingot.toml", GitFixture.packageManifest("ledger"));
        mono.commit("ledger");

        assertEquals(2, run(mono.directory(), "release", "--member", "ledger", "--yes", "--package", "example.com/acme/mono/ledger").code(),
                "only a signed tag carries the line");
        assertEquals(2, run(mono.directory(), "release", "--member", "ledger", "--yes", "--sign", "--package", "acme").code());
        assertEquals(2, run(mono.directory(), "release", "--member", "ledger", "--yes", "--sign", "--package",
                "example.com/acme/other").code(), "a member's path ends with its directory");
        assertEquals(2, run(mono.directory(), "release", "--member", "ledger", "--yes", "--sign", "--package",
                "example.com/acme/mono2/ledger").code(), "the workspace already names the repository");
        assertTrue(mono.git("tag", "-l").isBlank());
    }
}
