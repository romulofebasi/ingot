package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitSourceTest {
    @TempDir
    Path tmp;

    private final List<String> warnings = new ArrayList<>();

    private GitSource source() {
        return new GitSource(tmp.resolve("home"), new GitRunner(), warnings::add);
    }

    private GitFixture money() {
        GitFixture repo = GitFixture.create(tmp.resolve("money"));
        repo.manifest(GitFixture.packageManifest("money"));
        repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money {}\n");
        repo.commit("first");
        repo.tag("v1.0.0").tag("not-a-version").tag("1.1.0");
        repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money { int cents; }\n");
        repo.commit("second");
        repo.annotatedTag("v1.2.0");
        return repo;
    }

    @Test
    void listsSemverTagsAscendingAndPeelsAnnotatedTags() {
        GitFixture repo = money();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        List<TaggedVersion> versions = source().versions(ref);
        assertEquals(List.of("1.0.0", "1.2.0"), versions.stream().map(v -> v.version().toString()).toList());
        assertEquals(repo.git("rev-parse", "HEAD").strip(), versions.get(1).commit(), "annotated tag must resolve to its commit");
    }

    @Test
    void theOfflineViewReadsCachedCommitsWithoutContactingTheRemote() {
        GitFixture repo = money();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        GitSource s = new GitSource(tmp.resolve("home"), git.runner(), warnings::add);
        String commit = repo.git("rev-parse", "HEAD").strip();
        assertFalse(s.cached(ref, commit), "nothing is cached yet");
        IngotException missing = assertThrows(IngotException.class, () -> s.offline().orElseThrow().manifest(ref, commit));
        assertTrue(missing.getMessage().contains("is not in the cache"), missing.getMessage());
        assertEquals(List.of(), git.networkCalls());

        String online = s.materialize(ref, "1.2.0", commit).hash();
        assertTrue(s.cached(ref, commit));
        assertFalse(s.cached(ref, "0".repeat(40)), "an unknown commit is not cached");

        git.reset();
        GitSource fresh = new GitSource(tmp.resolve("home"), git.runner(), warnings::add);
        assertEquals("money", fresh.offline().orElseThrow().manifest(ref, commit).pkg().name());
        assertEquals(online, fresh.offline().orElseThrow().materialize(ref, "1.2.0", commit).hash());
        assertEquals(List.of("1.0.0", "1.2.0"),
                fresh.offline().orElseThrow().versions(ref).stream().map(v -> v.version().toString()).toList());
        assertEquals(List.of(), git.networkCalls(), "calls: " + git.calls());
    }

    @Test
    void readsTheManifestAtACommit() {
        GitFixture repo = money();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        GitSource s = source();
        String commit = s.versions(ref).get(0).commit();
        assertEquals("money", s.manifest(ref, commit).pkg().name());
    }

    @Test
    void aRepositoryWithoutManifestIsNotAPackage() {
        GitFixture repo = GitFixture.create(tmp.resolve("plain"));
        repo.file("README.md", "x");
        String commit = repo.commit("only readme");
        repo.tag("v1.0.0");
        PackageRef ref = new PackageRef("example.com/acme/plain", repo.url());
        IngotException e = assertThrows(IngotException.class, () -> source().manifest(ref, commit));
        assertEquals("example.com/acme/plain is not an Ingot package: there is no ingot.toml at commit " + commit.substring(0, 12),
                e.getMessage());
    }

    @Test
    void materializesAReadOnlyTreeWhoseHashMatchesTheFilesOnDisk() throws Exception {
        GitFixture repo = money();
        repo.executable("bin/run.sh", "#!/bin/sh\necho hi\n");
        String commit = repo.commit("script");
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        Materialized m = source().materialize(ref, "1.3.0", commit);

        assertEquals(tmp.resolve("home/src/example.com/acme/money@1.3.0-" + commit.substring(0, 12)), m.directory());
        assertEquals(ContentHash.ofDirectory(m.directory()), m.hash());
        Path money = m.directory().resolve("src/main/java/com/acme/Money.java");
        assertTrue(Files.readString(money).contains("int cents"));
        if (!Shell.WINDOWS) {
            // Windows has no POSIX modes: tree files are neither read-only nor executable there (docs/store.md#windows).
            assertFalse(Files.isWritable(money), "materialized sources are read-only");
            assertTrue(Files.isExecutable(m.directory().resolve("bin/run.sh")));
        }
        assertFalse(Files.exists(m.directory().resolve(".git")));
    }

    @Test
    void aTamperedCacheEntryIsRejected() throws Exception {
        GitFixture repo = money();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        GitSource s = source();
        String commit = s.versions(ref).get(0).commit();
        Materialized m = s.materialize(ref, "1.0.0", commit);
        Path file = m.directory().resolve("ingot.toml");
        file.toFile().setWritable(true);
        Files.writeString(file, "[package]\nname = \"evil\"\n");

        IngotException e = assertThrows(IngotException.class, () -> source().materialize(ref, "1.0.0", commit));
        assertTrue(e.getMessage().startsWith("the cached sources in " + m.directory() + " do not match commit"), e.getMessage());
    }

    @Test
    void sameCommitGivesTheSameHashThroughADifferentMirror() {
        GitFixture repo = money();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        String commit = source().versions(ref).stream().reduce((a, b) -> b).orElseThrow().commit();
        String first = source().materialize(ref, "1.2.0", commit).hash();
        String other = new GitSource(tmp.resolve("other-home"), new GitRunner(), warnings::add).materialize(ref, "1.2.0", commit).hash();
        assertEquals(first, other);
    }

    @Test
    void unreachableRepositoryWithoutMirrorFails() {
        PackageRef ref = new PackageRef("example.com/acme/gone", tmp.resolve("gone").toUri().toString());
        IngotException e = assertThrows(IngotException.class, () -> source().versions(ref));
        assertTrue(e.getMessage().startsWith("cannot list the tags of example.com/acme/gone (" + ref.url() + "): "), e.getMessage());
    }

    @Test
    void unreachableRepositoryFallsBackToTheMirrorWithAWarning() throws Exception {
        GitFixture repo = money();
        PackageRef ref = new PackageRef("example.com/acme/money", repo.url());
        GitSource first = source();
        first.manifest(ref, first.versions(ref).get(0).commit()); // populates the mirror

        Files.move(repo.directory(), tmp.resolve("moved-away"));
        List<TaggedVersion> offline = source().versions(ref);
        assertEquals(List.of("1.0.0", "1.2.0"), offline.stream().map(v -> v.version().toString()).toList());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).startsWith("cannot reach " + repo.url()), warnings.get(0));
    }

    @Test
    void authenticationFailuresExplainHowToConfigureCredentials() {
        // A fake git that fails the way an HTTPS remote without credentials does.
        Path fake = tmp.resolve("fake-git");
        try {
            Files.writeString(fake, "#!/bin/sh\necho 'fatal: could not read Username for https://example.com: terminal prompts disabled' >&2\nexit 128\n");
            fake.toFile().setExecutable(true);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        GitSource s = new GitSource(tmp.resolve("home"), Shell.runner(fake), warnings::add);
        PackageRef ref = new PackageRef("example.com/acme/private", "https://example.com/acme/private.git");
        IngotException e = assertThrows(IngotException.class, () -> s.versions(ref));
        assertEquals("cannot list the tags of example.com/acme/private (https://example.com/acme/private.git): "
                + "fatal: could not read Username for https://example.com: terminal prompts disabled\n"
                + "Ingot uses your git credentials. Check that `git ls-remote https://example.com/acme/private.git` works in a terminal.\n"
                + "For GitHub over HTTPS run `gh auth setup-git`; for SSH, see docs/manifest.md (url.insteadOf).", e.getMessage());
    }
}
