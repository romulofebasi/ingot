package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A git URL that git would read as an option never reaches git (ING-71), whether it comes from
 * the root manifest, a dependency's manifest, the lock or a caller of the source. The payload is
 * harmless: an option that would make git run {@code touch} on a marker file in the test's
 * temporary directory. The marker must never exist.
 */
class GitUrlSafetyTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String EVIL = "example.com/acme/evil";

    @TempDir
    Path tmp;

    private Path marker;
    private String optionLike;
    private CountingGit git;
    private GitFixture lib;
    private Path app;

    @BeforeEach
    void setUp() throws Exception {
        marker = tmp.resolve("marker");
        // The form a shell of Git for Windows reads, and no backslash for the TOML strings it goes into.
        optionLike = "--upload-pack=touch " + Shell.path(marker);
        git = CountingGit.create(tmp.resolve("bin"));
        lib = GitFixture.create(tmp.resolve("lib"));
        app = tmp.resolve("app");
        Files.createDirectories(app);
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}));
    }

    private void writeApp(String deps) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n" + deps + "\n");
    }

    private void assertGitNeverSaw(String value) throws Exception {
        assertFalse(Files.exists(marker), "git ran the option-like URL");
        String args = Files.readString(tmp.resolve("bin/git-args.log"), StandardCharsets.UTF_8);
        assertFalse(args.contains(value), "git was invoked with " + value + ": " + args);
    }

    @Test
    void anOptionLikeGitValueInTheRootManifestNeverReachesGit() throws Exception {
        writeApp("\"" + EVIL + "\" = { version = \"1.0.0\", git = \"" + optionLike + "\" }");
        RuntimeException e = assertThrows(RuntimeException.class, () -> workspace().lock(false, true));
        assertGitNeverSaw(optionLike);
        assertTrue(e.getMessage().contains("git must be"), e.getMessage());
    }

    @Test
    void anOptionLikeGitValueInADependencyManifestNeverReachesGit() throws Exception {
        lib.manifest(GitFixture.packageManifest("lib", "\"" + EVIL + "\" = { version = \"1.0.0\", git = \"" + optionLike + "\" }"));
        lib.commit("lib");
        lib.tag("v1.0.0");
        writeApp("\"" + LIB + "\" = { version = \"1.0.0\", git = \"" + lib.url() + "\" }");
        RuntimeException e = assertThrows(RuntimeException.class, () -> workspace().lock(false, true));
        assertGitNeverSaw(optionLike);
        assertTrue(e.getMessage().contains("git must be"), e.getMessage());
    }

    @Test
    void aLockWhoseSourceIsOptionLikeIsRefused() throws Exception {
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.commit("lib");
        lib.tag("v1.0.0");
        writeApp("\"" + LIB + "\" = { version = \"1.0.0\", git = \"" + lib.url() + "\" }");
        workspace().lock(false, true);
        Path lock = app.resolve("ingot.lock");
        Files.writeString(lock, Files.readString(lock).replace("source = \"" + lib.url() + "\"", "source = \"" + optionLike + "\""));
        git.reset();
        RuntimeException e = assertThrows(RuntimeException.class, () -> workspace().fetch());
        assertGitNeverSaw(optionLike);
        assertTrue(e.getMessage().contains("source must be"), e.getMessage());
    }

    @Test
    void theSourceRefusesAnOptionLikeUrlFromAnyCaller() throws Exception {
        GitSource source = new GitSource(tmp.resolve("home"), git.runner(), w -> {});
        for (String url : List.of(optionLike, "ext::sh -c touch% " + Shell.path(marker), "-oProxyCommand=x@example.com:a.git")) {
            PackageRef ref = new PackageRef(EVIL, url);
            IngotException e = assertThrows(IngotException.class, () -> source.versions(ref), url);
            assertTrue(e.getMessage().contains("refusing the git URL"), e.getMessage());
            assertThrows(IngotException.class, () -> source.hostVersions(ref), url);
            assertGitNeverSaw(url);
        }
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void everyDocumentedLocalFormStillResolves() throws Exception {
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.commit("lib");
        lib.tag("v1.0.0");
        GitSource source = new GitSource(tmp.resolve("home"), git.runner(), w -> {});
        for (String url : List.of(lib.url(), lib.directory().toAbsolutePath().toString())) {
            assertEquals("1.0.0", source.versions(new PackageRef(LIB, url)).getFirst().version().toString(), url);
        }
    }
}
