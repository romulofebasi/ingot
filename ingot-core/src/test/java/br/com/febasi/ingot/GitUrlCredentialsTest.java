package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

/**
 * A credential in a git URL is refused wherever the URL comes from, and never reaches git, a
 * file, an output stream or an exception message (ING-73). The token is a synthetic value.
 */
class GitUrlCredentialsTest {
    private static final String TOKEN = "ingot-synthetic-token-0000";
    private static final String LIB = "example.com/acme/lib";
    private static final String CREDENTIAL_URL = "https://user:" + TOKEN + "@example.com/acme/lib.git";

    @TempDir
    Path tmp;

    private CountingGit git;
    private GitFixture lib;
    private Path app;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        git = CountingGit.create(tmp.resolve("bin"));
        lib = GitFixture.create(tmp.resolve("lib"));
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.commit("lib");
        lib.tag("v1.0.0");
        app = tmp.resolve("app");
        Files.createDirectories(app);
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), warnings::add));
    }

    private void writeApp(String url) throws Exception {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n\"" + LIB
                + "\" = { version = \"1.0.0\", git = \"" + url + "\" }\n");
    }

    /** Runs {@code call}, which must fail, and proves the token appears nowhere it could leak. */
    private void assertRefusedSilently(Executable call) throws Exception {
        PrintStream out = System.out;
        PrintStream err = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8);
        Throwable e;
        try {
            System.setOut(sink);
            System.setErr(sink);
            e = assertThrows(RuntimeException.class, call);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            assertFalse(String.valueOf(t.getMessage()).contains(TOKEN), "exception: " + t.getMessage());
            assertFalse(t.toString().contains(TOKEN), "exception: " + t);
        }
        assertTrue(e.getMessage().contains("credentials"), e.getMessage());
        assertFalse(captured.toString(StandardCharsets.UTF_8).contains(TOKEN), "output");
        assertFalse(String.join("\n", warnings).contains(TOKEN), "warnings");
        assertFalse(Files.readString(tmp.resolve("bin/git-args.log")).contains(TOKEN), "git was invoked with the token");
        assertNoFileContains(app);
        assertNoFileContains(tmp.resolve("home"));
    }

    private static void assertNoFileContains(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.filter(Files::isRegularFile)
                    .filter(f -> !List.of("ingot.toml", "ingot.lock").contains(f.getFileName().toString())).toList()) {
                assertFalse(new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1).contains(TOKEN), f.toString());
            }
        }
    }

    @Test
    void aCredentialInTheRootManifestIsRefused() throws Exception {
        writeApp(CREDENTIAL_URL);
        assertRefusedSilently(() -> workspace().lock(false, true));
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void aCredentialInADependencyManifestIsRefused() throws Exception {
        GitFixture parent = GitFixture.create(tmp.resolve("parent"));
        parent.manifest(GitFixture.packageManifest("parent", "\"example.com/acme/other\" = { version = \"1.0.0\", git = \""
                + CREDENTIAL_URL.replace("lib.git", "other.git") + "\" }"));
        parent.commit("parent");
        parent.tag("v1.0.0");
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n"
                + "\"example.com/acme/parent\" = { version = \"1.0.0\", git = \"" + parent.url() + "\" }\n");
        assertRefusedSilently(() -> workspace().lock(false, true));
    }

    @Test
    void aCredentialInTheLockIsRefused() throws Exception {
        writeApp(lib.url());
        workspace().lock(false, true);
        Path lock = app.resolve("ingot.lock");
        Files.writeString(lock, Files.readString(lock).replace("source = \"" + lib.url() + "\"", "source = \"" + CREDENTIAL_URL + "\""));
        git.reset();
        try {
            assertRefusedSilently(() -> workspace().fetch());
        } finally {
            Files.delete(lock); // holds the synthetic token only because this test wrote it
        }
    }

    @Test
    void theSourceRefusesACredentialFromAnyCaller() throws Exception {
        GitSource source = new GitSource(tmp.resolve("home"), git.runner(), warnings::add);
        for (String url : List.of(CREDENTIAL_URL, "git://" + TOKEN + "@example.com/acme/lib.git",
                "ssh://git:" + TOKEN + "@example.com/acme/lib.git")) {
            PackageRef ref = new PackageRef(LIB, url);
            assertRefusedSilently(() -> source.versions(ref));
            assertRefusedSilently(() -> source.hostVersions(ref));
        }
        assertEquals(List.of(), git.networkCalls());
    }

    @Test
    void gitStderrAndArgumentsAreRedactedInFailures() {
        // A URL that git echoes in its error; GitRunner itself does not check URLs.
        IngotException e = assertThrows(IngotException.class,
                () -> new GitRunner().check(lib.directory(), List.of("show", CREDENTIAL_URL)));
        assertFalse(e.getMessage().contains(TOKEN), e.getMessage());
        assertTrue(e.getMessage().contains("https://<redacted>@example.com/acme/lib.git"), e.getMessage());
    }

    @Test
    void aCredentialInGitStderrNeverReachesTheSourceFailureOrWarnings() throws Exception {
        // A git whose configuration rewrote the URL to one with a credential and echoes it.
        Path fake = tmp.resolve("fake-git");
        Files.writeString(fake, "#!/bin/sh\necho \"fatal: unable to access '" + CREDENTIAL_URL + "': The requested URL returned error: 403\" >&2\n"
                + "exit 128\n");
        assertTrue(fake.toFile().setExecutable(true));
        GitSource source = new GitSource(tmp.resolve("home"), Shell.runner(fake), warnings::add);
        IngotException e = assertThrows(IngotException.class,
                () -> source.versions(new PackageRef(LIB, "ssh://git@example.com/acme/lib.git")));
        assertFalse(e.getMessage().contains(TOKEN), e.getMessage());
        assertTrue(e.getMessage().contains("<redacted>"), e.getMessage());
        assertFalse(String.join("\n", warnings).contains(TOKEN), "warnings");
    }

    @Test
    void sshUserFormsStillResolve() throws Exception {
        // The user's git configuration maps the SSH URLs to the local fixture, as url.insteadOf would.
        Path wrapper = tmp.resolve("ssh-git");
        String target = lib.url();
        Files.writeString(wrapper, "#!/bin/sh\nexec git -c 'url." + target + ".insteadOf=ssh://git@example.com/acme/lib.git'"
                + " -c 'url." + target + ".insteadOf=git@example.com:acme/lib.git' \"$@\"\n");
        assertTrue(wrapper.toFile().setExecutable(true));
        GitSource source = new GitSource(tmp.resolve("home"), Shell.runner(wrapper), warnings::add);
        for (String url : List.of("ssh://git@example.com/acme/lib.git", "git@example.com:acme/lib.git")) {
            assertEquals("1.0.0", source.versions(new PackageRef(LIB, url)).getFirst().version().toString(), url);
        }
    }
}
