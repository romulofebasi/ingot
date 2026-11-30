package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.maven.MavenRepositoryFixture;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.ProcessorFixture;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-43 (ADR-0020 rule 10) in standalone mode: the git package lib declares the test processor
 * {@link ProcessorFixture}, served by the in-process Maven repository, and the root package
 * declares it too. lib runs it only with the root's consent; the root needs none. The jars come
 * from ingot-maven-resolver, pinned in ingot.lock, and a jar with other bytes is refused.
 */
class StandaloneProcessorsTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String GEN = ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT;

    @TempDir
    Path tmp;

    private MavenRepositoryFixture repo;
    private GitFixture lib;
    private Path app;
    private Path home;
    private ByteArrayOutputStream out;
    private ByteArrayOutputStream err;

    @BeforeEach
    void samples() throws IOException {
        repo = MavenRepositoryFixture.start(tmp.resolve("served"));
        repo.artifact(ProcessorFixture.GROUP, ProcessorFixture.ARTIFACT, "1.0.0").jar(ProcessorFixture.jar("1.0.0")).publish();
        lib = GitFixture.create(tmp.resolve("repos").resolve("lib"));
        lib.manifest("[package]\nname = \"lib\"\n\n[build]\nannotation-processors = [\"" + ProcessorFixture.coordinate("1.0.0")
                + "\"]\nprocessor-options = { \"gen.greeting\" = \"hi\" }\n");
        lib.file("src/main/java/com/acme/lib/Lib.java", Samples.type("com.acme.lib.Lib",
                "public static String text() { return \"lib says \" + LibGen.describe(); }"));
        lib.commit("lib");
        lib.tag("v1.0.0");
        app = tmp.resolve("app");
        home = tmp.resolve("home");
        Files.createDirectories(app.resolve("src/main/java/app"));
        Files.writeString(app.resolve("src/main/java/app/App.java"), Samples.type("app.App", """
                public static void main(String[] args) {
                    System.out.println(com.acme.lib.Lib.text());
                    System.out.println("app sees " + com.acme.lib.LibGen.describe());
                    System.out.println("root: " + AppGen.describe());
                }"""));
    }

    @AfterEach
    void stop() {
        repo.close();
    }

    private void manifest(boolean allow) throws IOException {
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\nmain = \"app.App\"\n\n[build]\nannotation-processors = [\""
                + ProcessorFixture.coordinate("1.0.0") + "\"]\n\n[dependencies]\n\"" + LIB + "\" = { version = \"1.0.0\", git = \""
                + lib.url() + "\" }\n\n[maven-repositories]\ncentral = { url = \"" + repo.url() + "\", allow-http = true }\n"
                + (allow ? "\n[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN + "\"]\n" : ""));
    }

    private StandaloneBuild standalone() {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        Workspace ws = new Workspace(app, new GitSource(home, new GitRunner(), w -> {}), Parallel.jobs(4));
        return new StandaloneBuild(ws, home, Map.of(), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private List<ProcessorLockEntry> pinned() {
        return Lockfile.read(app).orElseThrow().processors();
    }

    @Test
    void withoutConsentTheBuildFailsBeforeDownloadingAProcessor() throws IOException {
        manifest(false);

        IngotException e = assertThrows(IngotException.class, () -> standalone().build(StandaloneBuild.Options.DEFAULT));

        assertTrue(e.getMessage().contains(LIB + " 1.0.0 declares " + ProcessorFixture.coordinate("1.0.0")), e.getMessage());
        assertTrue(e.getMessage().contains("\"" + LIB + "\" = [\"maven:" + GEN + "\"]"), e.getMessage());
        assertEquals(List.of(), repo.paths().stream().filter(p -> p.endsWith(".jar")).toList());
    }

    @Test
    void withConsentThePackageAndTheRootRunTheirProcessorsPinnedInTheLock() throws IOException {
        manifest(true);

        StandaloneBuild.Built built = standalone().build(StandaloneBuild.Options.DEFAULT);

        try (JarFile jar = new JarFile(built.jars().getFirst().toFile())) {
            assertTrue(jar.getEntry("app/AppGen.class") != null, "the root's own processor ran");
            assertTrue(jar.getEntry("app/AppGen.java") == null, "generated sources are not packed as classes");
        }
        assertEquals(List.of(".", LIB), pinned().stream().map(ProcessorLockEntry::pkg).toList());
        assertTrue(pinned().stream().allMatch(e -> e.gav().equals(GEN + ":1.0.0")));

        assertEquals(0, standalone().run(new StandaloneBuild.Options(true, false, false, false), null, List.of()),
                err.toString(StandardCharsets.UTF_8));
        String printed = out.toString(StandardCharsets.UTF_8);
        assertTrue(printed.contains("lib says hi from Lib by gen 1.0.0"), printed);
        assertTrue(printed.contains("app sees hi from Lib by gen 1.0.0"), printed);
        assertTrue(printed.contains("root: hello from App by gen 1.0.0"), printed);
    }

    @Test
    void aProcessorJarWhoseHashDiffersFromTheLockIsRefused() throws IOException {
        manifest(true);
        standalone().build(StandaloneBuild.Options.DEFAULT);
        Path lock = app.resolve("ingot.lock");
        String pinned = pinned().getFirst().hash();
        String forged = "sha256:" + "0".repeat(64);
        Files.writeString(lock, Files.readString(lock).replace(pinned, forged));
        // Another machine: nothing compiled, nothing in its Maven repository.
        home = tmp.resolve("other-home");

        IngotException e = assertThrows(IngotException.class, () -> standalone().build(StandaloneBuild.Options.DEFAULT));

        assertTrue(e.getMessage().contains("the annotation processor jar " + GEN + ":1.0.0"), e.getMessage());
        assertTrue(e.getMessage().contains("pins " + forged), e.getMessage());
        assertFalse(Files.readString(lock).contains(pinned), "a refused jar never changes the lock");
    }

    /** Places {@code com.attacker:evil:1.0} in the local Maven repository of {@code home}, as an earlier download would; returns its hash. */
    private String evilInLocalRepository() throws IOException {
        byte[] jar = Samples.jar(tmp.resolve("work"), Map.of("evil.Evil", Samples.type("evil.Evil", "")), List.of(), Map.of());
        Path file = home.resolve("maven/repository/com/attacker/evil/1.0/evil-1.0.jar");
        Files.createDirectories(file.getParent());
        Files.write(file, jar);
        return "sha256:" + java.util.HexFormat.of().formatHex(sha256(jar));
    }

    private static byte[] sha256(byte[] content) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(content);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A pull request that edits only ingot.lock: an extra jar for an allowed package, an extra
     * jar for the root package, or a processor swapped for another artifact. The jar is in the
     * local repository with its real hash, so only the lock vouches for it.
     */
    private void forgeLock(String edit, String evilHash) throws IOException {
        Path lock = app.resolve("ingot.lock");
        String text = Files.readString(lock);
        String evil = "artifact = \"com.attacker:evil\"\nversion = \"1.0\"\nhash = \"" + evilHash + "\"\n";
        String forged = switch (edit) {
            case "extra" -> text + "\n[[processor]]\npackage = \"" + LIB + "\"\n" + evil;
            case "root" -> text + "\n[[processor]]\npackage = \".\"\n" + evil;
            case "swap" -> {
                String gen = "package = \"" + LIB + "\"\nartifact = \"" + GEN + "\"\nversion = \"1.0.0\"\nhash = \"";
                int at = text.indexOf(gen);
                int end = text.indexOf("\"\n", at + gen.length());
                yield text.substring(0, at) + "package = \"" + LIB + "\"\n" + evil + text.substring(end + 2);
            }
            default -> throw new IllegalArgumentException(edit);
        };
        assertTrue(!forged.equals(text) && forged.contains("com.attacker:evil"), forged);
        Files.writeString(lock, forged);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"extra", "root", "swap"})
    void aLockOnlyEditNeverPutsAnUnconsentedJarOnAProcessorPath(String edit) throws IOException {
        manifest(true);
        standalone().build(StandaloneBuild.Options.DEFAULT);
        forgeLock(edit, evilInLocalRepository());
        repo.reset();

        IngotException locked = assertThrows(IngotException.class,
                () -> standalone().build(new StandaloneBuild.Options(true, false, false, true)));
        assertTrue(locked.getMessage().contains("not locked"), locked.getMessage());
        assertTrue(Files.readString(app.resolve("ingot.lock")).contains("com.attacker:evil"), "a locked build never changes the lock");

        standalone().build(StandaloneBuild.Options.DEFAULT);
        assertFalse(Files.readString(app.resolve("ingot.lock")).contains("com.attacker"),
                "an unlocked build resolves the path again from the declared processors");
        assertTrue(pinned().stream().noneMatch(e -> e.artifact().startsWith("com.attacker")));
    }
}
