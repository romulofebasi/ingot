package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.bundle.ExportPolicy;
import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-82: a trusted worker exports a pull request's {@code ingot.lock} before it merges, under
 * an export policy that is checked before any git process starts.
 */
class PreMergeExportTest {
    private static final String MONEY = "example.com/acme/money";
    private static final String DECIMAL = "example.com/acme/decimal";
    /** The host the lock names; the worker's git configuration maps it to the fixtures. */
    private static final String HOST = "https://git.example.com/acme/";

    private static final String POLICY = """
            packages = "base"

            [[allow]]
            host = "git.example.com"
            prefix = "acme/"
            """;

    @TempDir
    Path tmp;

    private CountingGit git;
    private Path worker;
    private Lockfile base;

    @BeforeEach
    void repositories() throws Exception {
        GitFixture money = GitFixture.create(tmp.resolve("repos/money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.commit("money");
        money.tag("v1.4.0");
        money.file("README.md", "1.5\n");
        money.commit("money 1.5");
        money.tag("v1.5.0");
        GitFixture decimal = GitFixture.create(tmp.resolve("repos/decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.commit("decimal");
        decimal.tag("v0.9.1");
        git = CountingGit.create(tmp.resolve("bin"), List.of("url." + tmp.resolve("repos").toUri() + ".insteadOf=" + HOST));

        worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        manifest(worker, "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + HOST + "money\" }");
        workspace().lock(false, true);
        base = Lockfile.read(worker).orElseThrow();
    }

    private static void manifest(Path dir, String... dependencies) throws IOException {
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n" + String.join("\n", dependencies) + "\n");
    }

    private Workspace workspace() {
        return new Workspace(worker, new GitSource(tmp.resolve("worker-home"), git.runner(), w -> {}), Parallel.jobs(2));
    }

    /** The pull request's lock, written by a developer with other dependencies, then given to the worker as data. */
    private void pullRequestLock(String... dependencies) throws IOException {
        Path dev = tmp.resolve("developer");
        Files.createDirectories(dev);
        manifest(dev, dependencies);
        new Workspace(dev, new GitSource(tmp.resolve("developer-home"), git.runner(), w -> {}), Parallel.jobs(2)).lock(false, true);
        Files.copy(dev.resolve("ingot.lock"), worker.resolve("ingot.lock"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        git.reset();
    }

    private int export(Path bundle, String policy, Set<String> allowNew) {
        ExportPolicy p = ExportPolicy.parse("policy.toml", policy);
        return workspace().export(bundle, "ingot test", lock -> p.enforce(lock, Optional.of(base), allowNew), true);
    }

    @Test
    void aTagThatDoesNotNameTheLockedCommitOnItsHostIsRefusedBeforeAnyFetch() throws Exception {
        pullRequestLock("\"" + MONEY + "\" = { version = \"1.5.0\", git = \"" + HOST + "money\" }");
        // The pull request claims 1.5.0 but pins the tree of 1.4.0, consistently with its hash.
        Lockfile pr = Lockfile.read(worker).orElseThrow();
        String forged = Files.readString(worker.resolve("ingot.lock"))
                .replace(pr.entries().getFirst().commit(), base.entries().getFirst().commit())
                .replace(pr.entries().getFirst().hash(), base.entries().getFirst().hash());
        Files.writeString(worker.resolve("ingot.lock"), forged);
        Path bundle = tmp.resolve("bundle");
        IngotException e = assertThrows(IngotException.class, () -> export(bundle, POLICY, Set.of()));
        assertTrue(e.getMessage().contains(MONEY) && e.getMessage().contains("rule tag"), e.getMessage());
        assertFalse(git.calls().contains("fetch"), git.calls().toString());
        assertFalse(Files.exists(bundle));
    }

    @Test
    void aRaisedVersionUnderThePolicyIsExported() throws Exception {
        pullRequestLock("\"" + MONEY + "\" = { version = \"1.5.0\", git = \"" + HOST + "money\" }");
        Path bundle = tmp.resolve("bundle");
        assertEquals(1, export(bundle, POLICY, Set.of()));
        Provenance p = Provenance.parse("test", Files.readString(bundle.resolve(Provenance.FILE_NAME)));
        assertEquals("1.5.0", p.packages().getFirst().version());
        assertEquals("1.5\n", Files.readString(bundle.resolve(MONEY + "@1.5.0/README.md")));
    }

    @Test
    void aRepositoryOutsideThePolicyIsRefusedBeforeAnyGitProcess() throws Exception {
        pullRequestLock("\"" + MONEY + "\" = { version = \"1.5.0\", git = \"" + HOST + "money\" }");
        String otherPrefix = POLICY.replace("prefix = \"acme/\"", "prefix = \"platform/\"");
        Path bundle = tmp.resolve("bundle");
        IngotException e = assertThrows(IngotException.class, () -> export(bundle, otherPrefix, Set.of()));
        assertTrue(e.getMessage().contains(MONEY) && e.getMessage().contains("rule prefix"), e.getMessage());
        assertEquals(List.of(), git.calls(), "no git process for a refused lock");
        assertFalse(Files.exists(bundle));
    }

    @Test
    void aNewPackageIsRefusedInBaseModeBeforeAnyGitProcess() throws Exception {
        pullRequestLock("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + HOST + "money\" }",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + HOST + "decimal\" }");
        Path bundle = tmp.resolve("bundle");
        IngotException e = assertThrows(IngotException.class, () -> export(bundle, POLICY, Set.of()));
        assertTrue(e.getMessage().contains(DECIMAL) && e.getMessage().contains("rule new-package"), e.getMessage());
        assertEquals(List.of(), git.calls(), "no git process for a refused lock");
        assertFalse(Files.exists(bundle));

        assertEquals(2, export(bundle, POLICY, Set.of(DECIMAL)), "a maintainer allows the new package explicitly");
    }
}
