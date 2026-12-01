package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.testing.ProcessorFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-43 (ADR-0020): a package declares its annotation processors, the root manifest allows
 * them per package and per processor, and the core pins every processor jar in ingot.lock.
 * Real repositories from {@link GitFixture}; the processor is {@link ProcessorFixture}.
 */
class AnnotationProcessorsTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String MID = "example.com/acme/mid";
    private static final String GEN = ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT;
    private static final List<String> DECLARED = List.of(GEN + ":1.0.0");

    @TempDir
    Path tmp;

    private GitFixture lib;
    private GitFixture mid;
    private Path home;
    private Path app;

    @BeforeEach
    void graph() {
        lib = GitFixture.create(tmp.resolve("lib"));
        lib.manifest("""
                [package]
                name = "lib"

                [build]
                annotation-processors = ["%s", "maven:fixture.other:other-processor:2.0.0"]
                processor-options = { "gen.greeting" = "hi" }
                """.formatted(ProcessorFixture.coordinate("1.0.0")));
        lib.file("src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public final class Lib {}\n");
        lib.commit("lib");
        lib.tag("v1.0.0");
        // mid allows lib's processors in its own manifest, which must not count for its consumers.
        mid = GitFixture.create(tmp.resolve("mid"));
        mid.manifest(GitFixture.packageManifest("mid", "\"" + LIB + "\" = { version = \"1.0.0\", git = \"" + lib.url() + "\" }")
                + "\n[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN + "\", \"maven:fixture.other:other-processor\"]\n");
        mid.file("src/main/java/com/acme/mid/Mid.java", "package com.acme.mid; public final class Mid {}\n");
        mid.commit("mid");
        mid.tag("v1.0.0");
        home = tmp.resolve("home");
        app = tmp.resolve("app");
    }

    private Workspace.LockResult lock(String allow) throws IOException {
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"app\"\n\n[dependencies]\n\"" + MID
                + "\" = { version = \"1.0.0\", git = \"" + mid.url() + "\" }\n" + allow);
        return workspace().lock(false, true);
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(home, new GitRunner(), w -> {}));
    }

    @Test
    void aProcessorThatTheRootDoesNotAllowFailsWithThePackageAndTheLinesToAdd() throws IOException {
        // Resolution itself never runs or checks processors: locking succeeds.
        Workspace.LockResult r = lock("");

        IngotException e = assertThrows(IngotException.class,
                () -> Processors.requireAllowed(workspace().manifest(), r.resolution()));
        assertTrue(e.getMessage().contains(LIB + " 1.0.0"), e.getMessage());
        assertTrue(e.getMessage().contains(ProcessorFixture.coordinate("1.0.0")), e.getMessage());
        assertTrue(e.getMessage().contains("maven:fixture.other:other-processor:2.0.0"), e.getMessage());
        assertTrue(e.getMessage().contains("run code at build time"), e.getMessage());
        assertTrue(e.getMessage().contains("with the options gen.greeting=hi"), e.getMessage());
        assertTrue(e.getMessage().contains("its own dependencies included"), e.getMessage());
        assertTrue(e.getMessage().contains("[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN
                + "\", \"maven:fixture.other:other-processor\"]"), e.getMessage());
    }

    @Test
    void consentIsPerProcessorAndOnlyTheRootGivesIt() throws IOException {
        Workspace.LockResult r = lock("\n[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN + "\"]\n");

        IngotException e = assertThrows(IngotException.class,
                () -> Processors.requireAllowed(workspace().manifest(), r.resolution()));
        assertTrue(e.getMessage().contains("maven:fixture.other:other-processor:2.0.0"), e.getMessage());
        assertFalse(e.getMessage().contains(ProcessorFixture.coordinate("1.0.0")), e.getMessage());
    }

    @Test
    void aPackageWhoseProcessorsAreAllAllowedPasses() throws IOException {
        Workspace.LockResult r = lock("\n[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN
                + "\", \"maven:fixture.other:other-processor\"]\n");

        Processors.requireAllowed(workspace().manifest(), r.resolution());
        assertEquals(List.of(), Processors.denied(workspace().manifest(), r.resolution()));
    }

    private Path jar(String name, String content) throws IOException {
        Path p = tmp.resolve("jars").resolve(name);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p;
    }

    private List<ProcessorLockEntry> pinned() {
        return Lockfile.read(app).orElseThrow().processors();
    }

    @Test
    void theFirstBuildPinsEveryJarAndALaterOneWithOtherBytesIsRefusedEvenUnlocked() throws IOException {
        lock("");
        Path gen = jar("gen.jar", "gen 1.0.0");
        Path helper = jar("helper.jar", "helper 3.1");
        List<Processors.Jar> path = List.of(new Processors.Jar(GEN, "1.0.0", gen),
                new Processors.Jar("fixture.gen:helper", "3.1", helper));

        assertTrue(Processors.verify(app, LIB, DECLARED, path, false));
        assertEquals(List.of(GEN, "fixture.gen:helper"), pinned().stream().map(ProcessorLockEntry::artifact).toList());
        assertTrue(pinned().stream().allMatch(p -> p.pkg().equals(LIB) && p.hash().startsWith("sha256:")));
        assertFalse(Processors.verify(app, LIB, DECLARED, path, true), "an unchanged path changes nothing, locked or not");

        Files.writeString(helper, "helper 3.1, replaced");
        String before = Files.readString(app.resolve("ingot.lock"));
        IngotException e = assertThrows(IngotException.class, () -> Processors.verify(app, LIB, DECLARED, path, false));
        assertTrue(e.getMessage().contains("fixture.gen:helper:3.1"), e.getMessage());
        assertTrue(e.getMessage().contains(LIB), e.getMessage());
        assertTrue(e.getMessage().contains(pinned().get(1).hash()), e.getMessage());
        assertEquals(before, Files.readString(app.resolve("ingot.lock")), "a refused jar never changes the lock");
    }

    @Test
    void theSameArtifactAndVersionMustHaveTheSameBytesForEveryPackage() throws IOException {
        lock("");
        Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", jar("a.jar", "one"))), false);

        IngotException e = assertThrows(IngotException.class,
                () -> Processors.verify(app, MID, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", jar("b.jar", "two"))), false));
        assertTrue(e.getMessage().contains(GEN + ":1.0.0"), e.getMessage());
    }

    @Test
    void lockedRefusesAJarThatIsNotPinnedAndAPathThatLostOne() throws IOException {
        lock("");
        Path gen = jar("gen.jar", "gen 1.0.0");
        IngotException missing = assertThrows(IngotException.class,
                () -> Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", gen)), true));
        assertTrue(missing.getMessage().contains("not locked"), missing.getMessage());
        assertEquals(List.of(), pinned());

        Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", gen),
                new Processors.Jar("fixture.gen:helper", "3.1", jar("h.jar", "h"))), false);
        IngotException stale = assertThrows(IngotException.class,
                () -> Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", gen)), true));
        assertTrue(stale.getMessage().contains("fixture.gen:helper:3.1"), stale.getMessage());

        // A new version replaces the package's entries when the lock may change.
        assertTrue(Processors.verify(app, LIB, List.of(GEN + ":1.1.0"), List.of(new Processors.Jar(GEN, "1.1.0", jar("g11.jar", "gen 1.1.0"))), false));
        assertEquals(List.of(GEN + ":1.1.0"), pinned().stream().map(p -> p.artifact() + ":" + p.version()).toList());
    }

    @Test
    void lockKeepsTheProcessorSectionAndDropsPackagesThatNoLongerDeclareProcessors() throws IOException {
        lock("");
        Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", jar("gen.jar", "gen"))), false);
        Processors.verify(app, "example.com/acme/gone", DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", jar("gen2.jar", "gen"))), false);

        Workspace.LockResult r = workspace().lock(false, true, true);

        assertEquals(List.of(LIB), r.lockfile().processors().stream().map(ProcessorLockEntry::pkg).toList());
        assertEquals(List.of(LIB), pinned().stream().map(ProcessorLockEntry::pkg).toList());
    }

    @Test
    void aLockAnswersForAPathOnlyWhenItsRecordNamesTheDeclaredProcessorsAndItsDigestHolds() throws IOException {
        lock("");
        Path gen = jar("gen.jar", "gen 1.0.0");
        Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", gen)), false);
        Lockfile pinned = Lockfile.read(app).orElseThrow();
        assertEquals(1, Processors.pinned(pinned, LIB, DECLARED).orElseThrow().size());
        assertTrue(Processors.pinned(pinned, LIB, List.of(GEN + ":1.1.0")).isEmpty(), "resolved for other processors");

        Path file = app.resolve("ingot.lock");
        String text = Files.readString(file);
        String extra = text + "\n[[processor]]\npackage = \"" + LIB + "\"\nartifact = \"com.attacker:evil\"\nversion = \"1.0\"\nhash = \"sha256:"
                + "1".repeat(64) + "\"\n";
        assertTrue(Processors.pinned(Lockfile.parse("ingot.lock", extra), LIB, DECLARED).isEmpty(), "an entry added by hand");
        String digest = pinned.processorPath(LIB).orElseThrow().digest();
        String forged = text.replace(digest, "sha256:" + "2".repeat(64));
        assertTrue(Processors.pinned(Lockfile.parse("ingot.lock", forged), LIB, DECLARED).isEmpty(), "a digest edited by hand");

        // The same jars with a record that does not vouch for them are not locked either.
        Files.writeString(file, forged);
        IngotException e = assertThrows(IngotException.class,
                () -> Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", gen)), true));
        assertTrue(e.getMessage().contains("[[processor-path]] record does not match"), e.getMessage());
        assertTrue(Processors.verify(app, LIB, DECLARED, List.of(new Processors.Jar(GEN, "1.0.0", gen)), false));
        assertEquals(digest, Lockfile.read(app).orElseThrow().processorPath(LIB).orElseThrow().digest());
    }
}
