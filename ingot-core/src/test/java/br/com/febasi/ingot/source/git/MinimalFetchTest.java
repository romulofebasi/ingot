package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.Shell;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-29: a repository is asked as few times as possible, and a mirror receives the tagged
 * snapshots Ingot reads, never the history between them.
 */
class MinimalFetchTest {
    @TempDir
    Path tmp;

    private final List<String> warnings = new ArrayList<>();
    private GitFixture repo;
    private PackageRef ref;
    private String v100;
    private String between;
    private String v110;

    /** v1.0.0, three untagged commits, then v1.1.0 (annotated). */
    @BeforeEach
    void repository() {
        repo = GitFixture.create(tmp.resolve("money"));
        repo.manifest(GitFixture.packageManifest("money"));
        repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money {}\n");
        v100 = repo.commit("first");
        repo.tag("v1.0.0");
        for (int i = 0; i < 3; i++) {
            repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money { int v" + i + "; }\n");
            between = repo.commit("work " + i);
        }
        repo.file("NOTES.md", "release\n");
        v110 = repo.commit("release");
        repo.annotatedTag("v1.1.0");
        ref = new PackageRef("example.com/acme/money", repo.url());
    }

    private GitSource source(GitRunner git) {
        return new GitSource(tmp.resolve("home"), git, warnings::add);
    }

    private boolean inMirror(GitSource s, String commit) {
        return new GitRunner().run(s.mirror(ref), List.of("cat-file", "-e", commit + "^{commit}")).exitCode() == 0;
    }

    private static List<String> names(List<TaggedVersion> versions) {
        return versions.stream().map(v -> v.version().toString()).toList();
    }

    /** A git that speaks protocol v0, whose servers refuse a commit that no ref advertises. */
    private GitRunner protocolV0() {
        Path script = tmp.resolve("v0-git");
        try {
            Files.writeString(script, "#!/bin/sh\nexec git -c protocol.version=0 \"$@\"\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        assertTrue(script.toFile().setExecutable(true));
        return Shell.runner(script);
    }

    @Test
    void aColdRepositoryIsAskedOnceForItsTagsAndItsObjects() {
        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        GitSource s = source(git.runner());
        assertEquals(List.of("1.0.0", "1.1.0"), names(s.versions(ref)));
        assertEquals(v110, s.versions(ref).stream().reduce((a, b) -> b).orElseThrow().commit(), "the annotated tag is peeled to its commit");
        assertEquals("money", s.manifest(ref, v100).pkg().name());
        s.materialize(ref, "1.1.0", v110);
        assertEquals(List.of("fetch"), git.networkCalls(), "calls: " + git.calls());
    }

    @Test
    void aNewMirrorHoldsTheTaggedSnapshotsWithoutTheHistoryBetweenThem() {
        GitSource s = source(new GitRunner());
        s.versions(ref);
        s.materialize(ref, "1.1.0", v110);
        assertTrue(inMirror(s, v100));
        assertTrue(inMirror(s, v110));
        assertFalse(inMirror(s, between), "an untagged commit between releases is never downloaded");

        GitSource offline = (GitSource) source(new GitRunner()).offline().orElseThrow();
        assertEquals(List.of("1.0.0", "1.1.0"), names(offline.versions(ref)), "the mirror keeps every tag for the offline fallback");
    }

    @Test
    void aWarmMirrorFetchesOnlyTheNewTaggedCommit() {
        GitSource first = source(new GitRunner());
        first.manifest(ref, first.versions(ref).get(0).commit());
        repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money { long cents; }\n");
        String unreleased = repo.commit("unreleased");
        repo.file("NOTES.md", "1.2.0\n");
        String v120 = repo.commit("1.2.0");
        repo.tag("v1.2.0");

        CountingGit git = CountingGit.create(tmp.resolve("bin"));
        GitSource s = source(git.runner());
        assertEquals(v120, s.versions(ref).stream().reduce((a, b) -> b).orElseThrow().commit());
        assertEquals("money", s.manifest(ref, v120).pkg().name());
        s.materialize(ref, "1.2.0", v120);
        assertEquals(List.of("ls-remote", "fetch"), git.networkCalls(), "calls: " + git.calls());
        assertFalse(inMirror(s, unreleased), "only the tagged commit is fetched");

        GitSource offline = (GitSource) source(new GitRunner()).offline().orElseThrow();
        assertEquals(List.of("1.0.0", "1.1.0", "1.2.0"), names(offline.versions(ref)), "the new tag is kept for the offline fallback");
    }

    @Test
    void overProtocolV0ATaggedCommitIsStillFetchedAloneBecauseItsTagAdvertisesIt() {
        GitSource first = source(new GitRunner());
        first.manifest(ref, first.versions(ref).get(0).commit());
        repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money { long cents; }\n");
        String unreleased = repo.commit("unreleased");
        String v120 = repo.commit("1.2.0");
        repo.annotatedTag("v1.2.0");

        GitSource s = source(protocolV0());
        assertEquals(v120, s.versions(ref).stream().reduce((a, b) -> b).orElseThrow().commit());
        assertEquals("money", s.manifest(ref, v120).pkg().name());
        assertFalse(inMirror(s, unreleased), "the tag is fetched without its history");
        assertEquals(List.of(), warnings);
    }

    @Test
    void aRevisionOnABranchOfTheRepositoryResolves() {
        GitSource s = source(new GitRunner());
        assertEquals(between, s.revision(ref, between));
        assertEquals("money", s.manifest(ref, between).pkg().name());
    }

    @Test
    void aCachedRevisionIsCheckedAgainstTheBranchesOfTheHostBeforeItIsRefused() {
        // A shallow mirror holds the commit but not the branch history that reaches it.
        GitSource first = source(new GitRunner());
        first.versions(ref);
        new GitRunner().check(first.mirror(ref), List.of("fetch", "--quiet", "--depth=1", "--no-write-fetch-head", repo.url(),
                "+" + between + ":refs/ingot/commits/" + between));
        assertEquals(between, source(new GitRunner()).revision(ref, between));
    }

    @Test
    void aRevisionTheHostServesButNoBranchOrTagReachesIsRefused() {
        // GitHub serves any commit of any fork through the parent repository when it is asked
        // by id. A host that allows any id in a want reproduces that: the commit exists on the
        // host, but no ref of this repository reaches it.
        repo.git("checkout", "--quiet", "-b", "fork");
        repo.file("src/main/java/com/acme/Money.java", "package com.acme; public class Money { /* backdoor */ }\n");
        String foreign = repo.commit("only in a fork");
        repo.git("checkout", "--quiet", "main");
        repo.git("branch", "--quiet", "-D", "fork");
        repo.git("config", "uploadpack.allowAnySHA1InWant", "true");

        IngotException served = assertThrows(IngotException.class, () -> source(new GitRunner()).revision(ref, foreign));
        assertEquals("commit " + foreign + " of example.com/acme/money was not found in " + repo.url()
                + " (it must be reachable from a branch or tag)", served.getMessage(), "a rev is never fetched by its id");

        // The same commit already in the mirror, fetched by id under a ref of Ingot's own (as a
        // development build did) or planted, is refused too: only branches and tags count.
        GitSource s = source(new GitRunner());
        new GitRunner().check(s.mirror(ref), List.of("fetch", "--quiet", "--no-write-fetch-head", repo.url(),
                "+" + foreign + ":refs/ingot/commits/" + foreign));
        assertTrue(inMirror(s, foreign));
        IngotException cached = assertThrows(IngotException.class, () -> s.revision(ref, foreign));
        assertEquals("commit " + foreign + " of example.com/acme/money is not reachable from any branch or tag of " + repo.url()
                + ". A rev must be part of the repository's own history; a commit only a fork or the host's shared object"
                + " storage serves is refused.", cached.getMessage());
    }

    @Test
    void aRevisionStillResolvesOnAHostThatRefusesUnadvertisedCommits() {
        GitSource s = source(protocolV0());
        assertEquals(between, s.revision(ref, between));
        assertEquals("money", s.manifest(ref, between).pkg().name());
    }

    @Test
    void aRepositoryWithoutTagsCanBePinnedByRevision() {
        GitFixture untagged = GitFixture.create(tmp.resolve("untagged"));
        untagged.manifest(GitFixture.packageManifest("untagged"));
        String commit = untagged.commit("only");
        PackageRef pinned = new PackageRef("example.com/acme/untagged", untagged.url());
        GitSource s = source(new GitRunner());
        assertEquals(commit, s.revision(pinned, commit));
        assertEquals("untagged", s.manifest(pinned, commit).pkg().name());
        assertEquals(List.of(), source(new GitRunner()).versions(pinned));
    }

    @Test
    void anUnknownRevisionIsReportedAsNotFound() {
        String unknown = "0123456789".repeat(4);
        IngotException e = assertThrows(IngotException.class, () -> source(new GitRunner()).revision(ref, unknown));
        assertEquals("commit " + unknown + " of example.com/acme/money was not found in " + repo.url()
                + " (it must be reachable from a branch or tag)", e.getMessage());
    }

    @Test
    void aMirrorWrittenByAnEarlierVersionKeepsWorking() {
        // Ingot 0.2 mirrors are complete: every branch and tag with its whole history.
        GitSource s = source(new GitRunner());
        Path mirror = s.mirror(ref);
        GitRunner git = new GitRunner();
        git.check(null, List.of("init", "--bare", "--quiet", mirror.toString()));
        git.check(mirror, List.of("fetch", "--quiet", "--force", "--no-write-fetch-head", repo.url(), "+refs/tags/*:refs/tags/*",
                "+refs/heads/*:refs/heads/*"));
        repo.file("NOTES.md", "1.2.0\n");
        String v120 = repo.commit("1.2.0");
        repo.tag("v1.2.0");

        assertEquals(List.of("1.0.0", "1.1.0", "1.2.0"), names(s.versions(ref)));
        String upgraded = s.materialize(ref, "1.2.0", v120).hash();
        String old = s.materialize(ref, "1.0.0", v100).hash();
        assertTrue(inMirror(s, between), "the history an old mirror already holds stays readable");

        GitSource fresh = new GitSource(tmp.resolve("fresh-home"), new GitRunner(), warnings::add);
        assertEquals(upgraded, fresh.materialize(ref, "1.2.0", v120).hash(), "the content hash does not depend on the mirror's shape");
        assertEquals(old, fresh.materialize(ref, "1.0.0", v100).hash());
        assertEquals(List.of(), warnings);
    }
}
