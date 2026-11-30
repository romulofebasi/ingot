package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.freshness.Freshness;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-21 (ADR-0016): packages in repository subdirectories. One monorepo holds a package at
 * its root (tags {@code v1.0.0}) and packages in {@code lib} and {@code app} (tags
 * {@code lib/v1.2.0}, {@code app/v0.3.0}); each resolves at its own version from its own
 * tags, and each tree is only its subdirectory.
 */
class SubdirectoryPackagesTest {
    private static final String MONO = "example.com/acme/mono";
    private static final String LIB = MONO + "/lib";
    private static final String APP = MONO + "/app";

    @TempDir
    Path tmp;

    private GitFixture mono;
    private Path app;
    private CountingGit git;
    private String first;
    private String second;
    private String libHashAtSecond;

    @BeforeEach
    void monorepo() {
        mono = GitFixture.create(tmp.resolve("repos").resolve("mono"));
        mono.manifest(GitFixture.packageManifest("mono"));
        mono.file("src/main/java/com/acme/Root.java", "package com.acme; public class Root {}\n");
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib"));
        mono.file("lib/src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public class Lib {}\n");
        mono.file("app/ingot.toml", GitFixture.packageManifest("app", requirement(LIB, "1.2.0", "lib")));
        mono.file("app/src/main/java/com/acme/app/App.java", "package com.acme.app; public class App {}\n");
        first = mono.commit("first");
        mono.tag("v1.0.0").tag("lib/v1.2.0").tag("app/v0.3.0");

        mono.file("lib/src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public class Lib { int two; }\n");
        second = mono.commit("lib 1.3.0");
        mono.annotatedTag("lib/v1.3.0");
        libHashAtSecond = ContentHash.ofDirectory(mono.directory().resolve("lib"));

        mono.file("src/main/java/com/acme/Root.java", "package com.acme; public class Root { int two; }\n");
        mono.commit("root 1.1.0");
        mono.tag("v1.1.0");

        app = tmp.resolve("consumer");
        git = CountingGit.create(tmp.resolve("git"));
    }

    private String requirement(String path, String version, String subdir) {
        return "\"" + path + "\" = { version = \"" + version + "\", git = \"" + mono.url() + "\""
                + (subdir == null ? "" : ", path = \"" + subdir + "\"") + " }";
    }

    private void consumer(String... lines) throws Exception {
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), GitFixture.packageManifest("consumer", lines));
    }

    private Workspace workspace() {
        return new Workspace(app, new GitSource(tmp.resolve("home"), git.runner(), w -> {}), Parallel.jobs(4));
    }

    @Test
    void twoPackagesFromOneRepositoryResolveAtIndependentVersions() throws Exception {
        consumer(requirement(MONO, "1.0.0", null), requirement(LIB, "1.3.0", "lib"));
        Workspace.LockResult r = workspace().lock(false, true);

        Lockfile lock = Lockfile.read(app).orElseThrow();
        LockEntry root = lock.find(MONO).orElseThrow();
        assertEquals("1.0.0", root.version());
        assertEquals("v1.0.0", root.tag());
        assertEquals(first, root.commit());
        assertEquals("", root.subdir());

        LockEntry lib = lock.find(LIB).orElseThrow();
        assertEquals("1.3.0", lib.version());
        assertEquals("lib/v1.3.0", lib.tag());
        assertEquals(second, lib.commit(), "the annotated prefixed tag is peeled to its commit");
        assertEquals("lib", lib.subdir());
        assertEquals(mono.url(), lib.source());

        String text = Files.readString(app.resolve("ingot.lock"));
        assertTrue(text.contains("source = \"" + mono.url() + "\"\nsubdir = \"lib\"\ntag = \"lib/v1.3.0\"\n"), text);
        assertEquals(1, text.split("subdir = ").length - 1, "only the subdirectory package has a subdir field");

        Materialized tree = r.sources().get(LIB);
        assertEquals(libHashAtSecond, lib.hash(), "the hash covers the subdirectory only, with paths relative to it");
        assertEquals(lib.hash(), ContentHash.ofDirectory(tree.directory()));
        assertTrue(Files.isRegularFile(tree.directory().resolve("ingot.toml")));
        assertTrue(Files.isRegularFile(tree.directory().resolve("src/main/java/com/acme/lib/Lib.java")));
        assertFalse(Files.exists(tree.directory().resolve("src/main/java/com/acme/Root.java")), "no file outside lib");
        assertFalse(Files.exists(tree.directory().resolve("lib")));
        assertTrue(Files.isRegularFile(r.sources().get(MONO).directory().resolve("lib/ingot.toml")),
                "the root package keeps its whole tree");
        assertEquals("lib", r.resolution().find(LIB).orElseThrow().manifest().pkg().name());
    }

    @Test
    void packagesOfOneRepositoryShareOneMirrorAndOneHostRead() throws Exception {
        consumer(requirement(MONO, "1.0.0", null), requirement(LIB, "1.3.0", "lib"), requirement(APP, "0.3.0", "app"));
        workspace().lock(false, true);
        assertEquals(List.of("fetch"), git.networkCalls(mono.url()), "one fetch creates the mirror and lists every tag");
        try (var mirrors = Files.list(tmp.resolve("home").resolve("git"))) {
            assertEquals(1, mirrors.filter(p -> p.getFileName().toString().endsWith(".git")).count());
        }

        git.reset();
        workspace().lock(false, true, true);
        assertEquals(List.of("ls-remote"), git.networkCalls(mono.url()), "--refresh lists the repository once for all three");
    }

    @Test
    void eachPackageSeesOnlyTheTagsWithItsPrefix() throws Exception {
        consumer(requirement(LIB, "1.1.0", "lib"));
        IngotException lib = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(lib.getMessage().contains("requires " + LIB + " 1.1.0, but tag lib/v1.1.0 does not exist; available: 1.2.0, 1.3.0"),
                lib.getMessage());

        consumer(requirement(MONO, "1.3.0", null));
        IngotException root = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(root.getMessage().contains("requires " + MONO + " 1.3.0, but tag v1.3.0 does not exist; available: 1.0.0, 1.1.0"),
                root.getMessage());

        consumer(requirement(MONO + "/src", "1.0.0", "src"));
        IngotException none = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(none.getMessage().contains("it has no version tags (src/vMAJOR.MINOR.PATCH)"), none.getMessage());
    }

    @Test
    void aPackageInASubdirectoryRequiresItsSiblingByItsOwnPrefix() throws Exception {
        consumer(requirement(APP, "0.3.0", "app"));
        workspace().lock(false, true);
        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(APP, LIB), lock.entries().stream().map(LockEntry::path).toList());
        assertEquals("app/v0.3.0", lock.find(APP).orElseThrow().tag());
        assertEquals(List.of(LIB), lock.find(APP).orElseThrow().dependencies());
        assertEquals("lib/v1.2.0", lock.find(LIB).orElseThrow().tag());
        assertEquals(first, lock.find(LIB).orElseThrow().commit());
    }

    @Test
    void theSamePathCannotBeReadFromTwoSubdirectories() throws Exception {
        consumer(requirement(APP, "0.3.0", "app"), "\"" + LIB + "\" = { version = \"1.0.0\", git = \"" + mono.url() + "\" }");
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().contains("reads " + LIB + " from the subdirectory lib of " + mono.url()
                + ", but it is also read from the repository root"), e.getMessage());
    }

    @Test
    void aSymbolicLinkLeavingTheSubdirectoryIsRefused() throws Exception {
        Files.writeString(mono.directory().resolve("secret.txt"), "outside\n");
        Files.createSymbolicLink(mono.directory().resolve("lib/inside"), Path.of("src/main/java"));
        mono.commit("inside link");
        mono.tag("lib/v1.4.0");
        Files.createSymbolicLink(mono.directory().resolve("lib/src/escape"), Path.of("../../secret.txt"));
        mono.commit("escaping link");
        mono.tag("lib/v1.5.0");

        consumer(requirement(LIB, "1.4.0", "lib"));
        assertEquals("1.4.0", workspace().lock(false, true).lockfile().find(LIB).orElseThrow().version(),
                "a link that stays inside the subdirectory is fine");

        consumer(requirement(LIB, "1.5.0", "lib"));
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().contains("contains the symbolic link src/escape -> ../../secret.txt, which points outside the package (the package is the subdirectory lib)"), e.getMessage());
    }

    @Test
    void aMissingSubdirectoryIsNotAPackage() throws Exception {
        mono.tag("docs/v1.0.0");
        consumer(requirement(MONO + "/docs", "1.0.0", "docs"));
        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true));
        assertTrue(e.getMessage().contains(MONO + "/docs is not an Ingot package: there is no docs/ingot.toml"), e.getMessage());
    }

    @Test
    void theFastPathAndSettledPackagesWorkForSubdirectories() throws Exception {
        consumer(requirement(MONO, "1.0.0", null), requirement(LIB, "1.3.0", "lib"));
        workspace().lock(false, true);

        git.reset();
        assertTrue(workspace().lock(true, false).offline());
        assertEquals(List.of(), git.networkCalls(), "an unchanged manifest reads no host");

        consumer(requirement(MONO, "1.0.0", null), requirement(LIB, "1.2.0", "lib"));
        git.reset();
        Workspace.LockResult lowered = workspace().lock(false, true);
        assertEquals(List.of(), git.networkCalls(), "a lowered requirement is answered from the mirror's lib/ tags");
        LockEntry lib = lowered.lockfile().find(LIB).orElseThrow();
        assertEquals("1.2.0", lib.version());
        assertEquals("lib/v1.2.0", lib.tag());
        assertEquals(first, lib.commit());
    }

    @Test
    void aMovedPrefixedTagIsReportedOnRefresh() throws Exception {
        consumer(requirement(LIB, "1.3.0", "lib"));
        workspace().lock(false, true);
        mono.file("lib/src/main/java/com/acme/lib/Lib.java", "package com.acme.lib; public class Lib { /* backdoor */ }\n");
        String after = mono.commit("sneaky");
        mono.git("tag", "-f", "-a", "lib/v1.3.0", "-m", "moved");

        IngotException e = assertThrows(IngotException.class, () -> workspace().lock(false, true, true));
        assertTrue(e.getMessage().startsWith("tag lib/v1.3.0 of " + LIB + " moved: ingot.lock has commit " + second
                + ", the repository now has " + after + "."), e.getMessage());
    }

    @Test
    void outdatedAndUpdateReadTheTagsOfEachPrefix() throws Exception {
        consumer(requirement(MONO, "1.0.0", null), "\"" + LIB + "\" = { tag = \"lib/v1.2.0\", git = \"" + mono.url()
                + "\", path = \"lib\" }");
        workspace().lock(false, true);

        Map<String, Freshness.Report> reports = new java.util.HashMap<>();
        workspace().outdated().forEach(r -> reports.put(r.path(), r));
        assertEquals("lib/v1.3.0", reports.get(LIB).compatible().tag());
        assertEquals("v1.1.0", reports.get(MONO).compatible().tag());
        assertNull(reports.get(LIB).drift());

        Workspace.UpdateResult u = workspace().update(LIB, null);
        assertEquals("1.3.0", u.to().toString());
        assertTrue(Files.readString(app.resolve("ingot.toml")).contains("tag = \"lib/v1.3.0\""),
                "the tag form keeps the prefix");
        assertEquals(second, Lockfile.read(app).orElseThrow().find(LIB).orElseThrow().commit());
        assertEquals("1.0.0", Lockfile.read(app).orElseThrow().find(MONO).orElseThrow().version(), "the root package is untouched");
    }

    @Test
    void theModelNamesTheSubdirectory() throws Exception {
        consumer(requirement(MONO, "1.0.0", null), requirement(LIB, "1.3.0", "lib"));
        Map<String, Object> model = workspace().model(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> packages = (List<Map<String, Object>>) model.get("packages");
        assertEquals("lib", packages.stream().filter(p -> p.get("path").equals(LIB)).findFirst().orElseThrow().get("subdir"));
        assertFalse(packages.stream().filter(p -> p.get("path").equals(MONO)).findFirst().orElseThrow().containsKey("subdir"));
        assertFalse(model.containsKey("members"));
        ModelSchemaCheck.assertValid(model);
    }

    @Test
    void vendoringKeepsTheRootAndTheSubdirectoryPackageApart() throws Exception {
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), "[package]\nname = \"consumer\"\ntransport = \"vendor\"\n\n[dependencies]\n"
                + requirement(MONO, "1.0.0", null) + "\n" + requirement(LIB, "1.3.0", "lib") + "\n");
        Workspace.VendorResult v = workspace().vendor("ingot test");
        assertEquals(2, v.packages());
        Path vendored = app.resolve(Workspace.VENDOR_DIRECTORY);
        assertTrue(Files.isRegularFile(vendored.resolve(MONO + "@1.0.0/src/main/java/com/acme/Root.java")));
        assertTrue(Files.isRegularFile(vendored.resolve(LIB + "@1.3.0/src/main/java/com/acme/lib/Lib.java")));
        assertEquals(2, workspace().verifyVendored().size());
    }
}
