package br.com.febasi.ingot.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.MavenLock;
import br.com.febasi.ingot.lock.MavenLockEntry;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.PackageRef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-34: standalone resolution of {@code maven:} coordinates against an in-process Maven
 * repository. Every test resolves real POMs over HTTP on the loopback; none reaches the network.
 */
class MavenResolverTest {
    private static final String G = "com.example";
    private static final String COMMIT = "a".repeat(40);

    @TempDir
    Path tmp;

    private MavenRepositoryFixture repo;
    private Path home;
    private Lockfile lock = new Lockfile(List.of());

    @BeforeEach
    void start() throws IOException {
        repo = MavenRepositoryFixture.start(tmp.resolve("served"));
        home = tmp.resolve("home");
    }

    @AfterEach
    void stop() {
        repo.close();
    }

    // Graph builders -----------------------------------------------------------------------

    /** {@code central} points at the fixture, so nothing ever asks Maven Central. */
    private String repositories() {
        return "\n[maven-repositories]\ncentral = { url = \"" + repo.url() + "\", allow-http = true }\n";
    }

    private Manifest root(String dependencies, String devDependencies) {
        return ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n\n[dependencies]\n" + dependencies
                + "\n[dev-dependencies]\n" + devDependencies + repositories());
    }

    private Manifest root(String dependencies) {
        return root(dependencies, "");
    }

    private static ResolvedPackage pkg(String path, String dependencies, String... provides) {
        StringBuilder p = new StringBuilder();
        for (String c : provides) {
            p.append(p.isEmpty() ? "" : ", ").append('"').append(c).append('"');
        }
        Manifest m = ManifestParser.parse(path + "@1.0.0", "[package]\nname = \"" + path.substring(path.lastIndexOf('/') + 1)
                + "\"\nprovides = [" + p + "]\n\n[dependencies]\n" + dependencies);
        return new ResolvedPackage(new PackageRef(path, "https://" + path + ".git"), "1.0.0", "v1.0.0", COMMIT, m, List.of());
    }

    private static Resolution resolution(Manifest root, ResolvedPackage... packages) {
        return new Resolution(root, List.of(packages));
    }

    private static String dep(String artifact, String version) {
        return "\"maven:" + G + ":" + artifact + "\" = \"" + version + "\"\n";
    }

    private MavenResolver resolver(Map<String, String> env) {
        return new MavenResolver(home, env);
    }

    /** Resolves against the lock of the previous call, as consecutive commands would. */
    private MavenResolution resolve(Resolution r, MavenResolver.Options options) {
        MavenResolution result = resolver(Map.of()).resolve(r, lock, options);
        lock = result.lockfile();
        return result;
    }

    private MavenResolution resolve(Resolution r) {
        return resolve(r, MavenResolver.Options.DEFAULT);
    }

    private static List<String> names(List<Path> files) {
        return files.stream().map(f -> f.getFileName().toString()).toList();
    }

    private static String sha256(Path file) throws IOException {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Path cached(String artifact, String version) {
        return home.resolve("maven/repository/com/example").resolve(artifact).resolve(version).resolve(artifact + "-" + version + ".jar");
    }

    // POM semantics ------------------------------------------------------------------------

    @Test
    void scopesAndOptionalDependenciesGiveTheClassPathsMavenComputes() throws Exception {
        repo.artifact(G, "a", "1.0")
                .dependsOn(G, "b", "1.0")
                .dependsOn(G, "r", "1.0", "runtime", false)
                .dependsOn(G, "t", "1.0", "test", false)
                .dependsOn(G, "p", "1.0", "provided", false)
                .dependsOn(G, "o", "1.0", null, true)
                .publish();
        repo.artifact(G, "b", "1.0").dependsOn(G, "c", "1.0").publish();
        for (String a : List.of("c", "r", "t", "p", "o", "kit")) {
            repo.artifact(G, a, "1.0").publish();
        }

        MavenResolution r = resolve(resolution(root(dep("a", "1.0"), dep("kit", "1.0"))));

        assertEquals(List.of("a-1.0.jar", "b-1.0.jar", "c-1.0.jar"), names(r.classpath(MavenScope.COMPILE)));
        assertEquals(List.of("a-1.0.jar", "b-1.0.jar", "c-1.0.jar", "r-1.0.jar"), names(r.classpath(MavenScope.RUNTIME)));
        assertEquals(List.of("a-1.0.jar", "b-1.0.jar", "c-1.0.jar", "r-1.0.jar", "kit-1.0.jar"), names(r.classpath(MavenScope.TEST)));
        assertTrue(r.changed());

        MavenLock section = r.lockfile().maven();
        assertTrue(section.inputs().matches("sha256:[0-9a-f]{64}"), section.inputs());
        assertEquals(List.of("com.example:a", "com.example:b", "com.example:c", "com.example:kit", "com.example:r"),
                section.artifacts().stream().map(MavenLockEntry::artifact).toList());
        MavenLockEntry a = section.find("com.example:a").orElseThrow();
        assertEquals(new MavenLockEntry("com.example:a", "1.0", "compile", sha256(cached("a", "1.0")),
                List.of("com.example:b", "com.example:r")), a);
        assertEquals("runtime", section.find("com.example:r").orElseThrow().scope());
        assertEquals("test", section.find("com.example:kit").orElseThrow().scope());
        for (Path f : r.classpath(MavenScope.TEST)) {
            assertTrue(f.startsWith(home.resolve("maven/repository")), f.toString());
        }
    }

    @Test
    void parentsAndImportedBomsManageVersions() {
        repo.artifact(G, "parent", "1.0").packaging("pom").property("x.version", "2.0").manage(G, "x", "${x.version}").publish();
        repo.artifact(G, "bom", "1.0").packaging("pom").manage(G, "y", "3.0").publish();
        repo.artifact(G, "a", "1.0").parent(G, "parent", "1.0").importBom(G, "bom", "1.0")
                .dependsOn(G, "x", null).dependsOn(G, "y", null).publish();
        repo.artifact(G, "x", "2.0").publish();
        repo.artifact(G, "y", "3.0").publish();

        assertEquals(List.of("a-1.0.jar", "x-2.0.jar", "y-3.0.jar"),
                names(resolve(resolution(root(dep("a", "1.0")))).classpath(MavenScope.COMPILE)));
    }

    @Test
    void anExclusionInAPomCutsTheExcludedSubtree() {
        repo.artifact(G, "a", "1.0").dependsOn(G, "b", "1.0", null, false, G + ":c").publish();
        repo.artifact(G, "b", "1.0").dependsOn(G, "c", "1.0").dependsOn(G, "d", "1.0").publish();
        repo.artifact(G, "c", "1.0").dependsOn(G, "e", "1.0").publish();
        repo.artifact(G, "d", "1.0").publish();
        repo.artifact(G, "e", "1.0").publish();

        assertEquals(List.of("a-1.0.jar", "b-1.0.jar", "d-1.0.jar"),
                names(resolve(resolution(root(dep("a", "1.0")))).classpath(MavenScope.RUNTIME)));
    }

    @Test
    void transitiveVersionRangesResolveFromMetadataAndAreLocked() {
        repo.artifact(G, "a", "1.0").dependsOn(G, "b", "[1.0,2.0)").publish();
        for (String v : List.of("1.0", "1.5", "2.0")) {
            repo.artifact(G, "b", v).publish();
        }
        repo.metadata(G, "b", "1.0", "1.5", "2.0");

        MavenResolution r = resolve(resolution(root(dep("a", "1.0"))));
        assertEquals(List.of("a-1.0.jar", "b-1.5.jar"), names(r.classpath(MavenScope.COMPILE)));
        assertEquals("1.5", r.lockfile().maven().find("com.example:b").orElseThrow().version());

        // A newer release inside the range does not change a locked build.
        repo.artifact(G, "b", "1.9").publish();
        repo.metadata(G, "b", "1.0", "1.5", "1.9", "2.0");
        assertEquals(List.of("a-1.0.jar", "b-1.5.jar"), names(resolve(resolution(root(dep("a", "1.0")))).classpath(MavenScope.COMPILE)));
    }

    @Test
    void aRangeOrASnapshotInAManifestIsRefused() {
        IngotException range = assertThrows(IngotException.class, () -> resolve(resolution(root(dep("a", "[1.0,2.0)")))));
        assertEquals("maven:com.example:a = \"[1.0,2.0)\" in ingot.toml is a version range; standalone mode needs an exact version,"
                + " so that every package that requests the artifact can be compared (docs/maven-artifacts.md#versions)", range.getMessage());
        IngotException snapshot = assertThrows(IngotException.class,
                () -> resolve(resolution(root(""), pkg("example.com/acme/lib", dep("a", "1.0-SNAPSHOT")))));
        assertEquals("maven:com.example:a = \"1.0-SNAPSHOT\" in example.com/acme/lib@1.0.0 is a snapshot; standalone mode resolves"
                + " released versions only, because a snapshot changes under the same version (docs/maven-artifacts.md#versions)",
                snapshot.getMessage());
        assertEquals(0, repo.requests());
    }

    // Mediation -----------------------------------------------------------------------------

    @Test
    void withinTheMavenGraphTheNearestVersionWins() {
        repo.artifact(G, "a", "1.0").dependsOn(G, "c", "1.0").publish();
        repo.artifact(G, "b", "1.0").dependsOn(G, "d", "1.0").publish();
        repo.artifact(G, "d", "1.0").dependsOn(G, "c", "2.0").publish();
        repo.artifact(G, "c", "1.0").publish();
        repo.artifact(G, "c", "2.0").publish();

        assertEquals(List.of("a-1.0.jar", "c-1.0.jar", "b-1.0.jar", "d-1.0.jar"),
                names(resolve(resolution(root(dep("a", "1.0") + dep("b", "1.0")))).classpath(MavenScope.COMPILE)));
    }

    @Test
    void aVersionDeclaredInAManifestWinsOverTransitiveVersions() {
        repo.artifact(G, "a", "1.0").dependsOn(G, "c", "3.0").publish();
        repo.artifact(G, "c", "3.0").publish();
        repo.artifact(G, "c", "2.0").publish();

        assertEquals(List.of("a-1.0.jar", "c-2.0.jar"),
                names(resolve(resolution(root(""), pkg("example.com/acme/lib", dep("a", "1.0") + dep("c", "2.0"))))
                        .classpath(MavenScope.COMPILE)));
    }

    @Test
    void gitPackagesRequestingOneArtifactGetTheHighestRequestedVersion() {
        for (String v : List.of("1.2", "1.10", "1.1")) {
            repo.artifact(G, "x", v).publish();
        }
        // 1.10 is above 1.2 in Maven's version order, though not as text.
        Resolution first = resolution(root(dep("x", "1.1")), pkg("example.com/acme/one", dep("x", "1.2")),
                pkg("example.com/acme/two", dep("x", "1.10")));
        Resolution swapped = resolution(root(dep("x", "1.1")), pkg("example.com/acme/one", dep("x", "1.10")),
                pkg("example.com/acme/two", dep("x", "1.2")));

        assertEquals(List.of("x-1.10.jar"), names(resolve(first).classpath(MavenScope.COMPILE)));
        assertEquals(List.of("x-1.10.jar"), names(resolve(swapped).classpath(MavenScope.COMPILE)));
    }

    @Test
    void aTestRequestAndAMainRequestOfOneArtifactPutItOnTheCompileClassPath() {
        repo.artifact(G, "x", "1.0").publish();
        repo.artifact(G, "x", "1.1").publish();

        MavenResolution r = resolve(resolution(root("", dep("x", "1.1")), pkg("example.com/acme/lib", dep("x", "1.0"))));
        assertEquals(List.of("x-1.1.jar"), names(r.classpath(MavenScope.COMPILE)));
        assertEquals("compile", r.lockfile().maven().find("com.example:x").orElseThrow().scope());
    }

    // Dependency kinds (ADR-0017) ------------------------------------------------------------

    private static String dep(String artifact, String version, String extra) {
        return "\"maven:" + G + ":" + artifact + "\" = { version = \"" + version + "\", " + extra + " }\n";
    }

    @Test
    void compileOnlyIsOnTheCompileAndTestClassPathsAndRuntimeOnlyOnTheRuntimeAndTestOnes() {
        repo.artifact(G, "api", "1.0").dependsOn(G, "api-base", "1.0").publish();
        repo.artifact(G, "api-base", "1.0").publish();
        repo.artifact(G, "driver", "1.0").dependsOn(G, "driver-core", "1.0").publish();
        repo.artifact(G, "driver-core", "1.0").publish();
        repo.artifact(G, "lib", "1.0").publish();

        MavenResolution r = resolve(resolution(root(dep("api", "1.0", "kind = \"compile-only\"")
                + dep("driver", "1.0", "kind = \"runtime-only\"") + dep("lib", "1.0"))));

        assertEquals(List.of("api-1.0.jar", "api-base-1.0.jar", "lib-1.0.jar"), names(r.classpath(MavenScope.COMPILE)));
        assertEquals(List.of("driver-1.0.jar", "driver-core-1.0.jar", "lib-1.0.jar"), names(r.classpath(MavenScope.RUNTIME)));
        assertEquals(List.of("api-1.0.jar", "api-base-1.0.jar", "driver-1.0.jar", "driver-core-1.0.jar", "lib-1.0.jar"),
                names(r.classpath(MavenScope.TEST)));
        assertEquals("provided", r.lockfile().maven().find("com.example:api-base").orElseThrow().scope());
        assertEquals("runtime", r.lockfile().maven().find("com.example:driver-core").orElseThrow().scope());
    }

    @Test
    void acrossPackagesTheWidestUseWinsAndEveryKindTakesPartInVersionSelection() {
        for (String a : List.of("x", "plugin", "z")) {
            repo.artifact(G, a, "1.0").publish();
            repo.artifact(G, a, "2.0").publish();
        }
        // x: one package compiles with it only, another runs with it only, so the build needs both.
        // plugin: optional in a package, which its consumers, the root included, do not run with.
        // z: the root needs 1.0 to compile; a compile-only edge asks 2.0 and still raises it.
        MavenResolution r = resolve(resolution(root(dep("z", "1.0")),
                pkg("example.com/acme/one", dep("x", "1.0", "kind = \"compile-only\"") + dep("plugin", "2.0", "optional = true")),
                pkg("example.com/acme/two", dep("x", "2.0", "kind = \"runtime-only\"") + dep("z", "2.0", "kind = \"compile-only\""))));

        assertEquals(List.of("z-2.0.jar", "x-2.0.jar", "plugin-2.0.jar"), names(r.classpath(MavenScope.COMPILE)));
        assertEquals(List.of("z-2.0.jar", "x-2.0.jar"), names(r.classpath(MavenScope.RUNTIME)));
        assertEquals("compile", r.lockfile().maven().find("com.example:x").orElseThrow().scope());
        assertEquals("provided", r.lockfile().maven().find("com.example:plugin").orElseThrow().scope());
        assertEquals("compile", r.lockfile().maven().find("com.example:z").orElseThrow().scope());
    }

    // provides ------------------------------------------------------------------------------

    @Test
    void aProvidedCoordinateIsReplacedEverywhereIncludingTransitively() {
        repo.artifact(G, "a", "1.0").dependsOn(G, "money", "1.0").dependsOn(G, "b", "1.0").publish();
        repo.artifact(G, "b", "1.0").dependsOn(G, "money", "1.1").publish();
        repo.artifact(G, "money", "1.0").dependsOn(G, "decimal", "1.0").publish();
        repo.artifact(G, "money", "1.1").dependsOn(G, "decimal", "1.0").publish();
        repo.artifact(G, "decimal", "1.0").publish();

        ResolvedPackage fork = pkg("example.com/acme/money-java", "", "maven:" + G + ":money");
        MavenResolution r = resolve(resolution(root(dep("a", "1.0") + dep("money", "1.0")), fork,
                pkg("example.com/acme/lib", dep("money", "1.1"))));

        assertEquals(List.of("a-1.0.jar", "b-1.0.jar"), names(r.classpath(MavenScope.TEST)));
        assertTrue(r.lockfile().maven().find("com.example:money").isEmpty());
        assertTrue(repo.paths().stream().noneMatch(p -> p.contains("/money/")), "never even downloaded: " + repo.paths());
    }

    // Repository failures and credentials ---------------------------------------------------

    @Test
    void aChecksumMismatchFailsTheResolution() {
        repo.artifact(G, "a", "1.0").publish();
        repo.corrupt(G, "a", "1.0");

        IngotException e = assertThrows(IngotException.class, () -> resolve(resolution(root(dep("a", "1.0")))));
        assertTrue(e.getMessage().startsWith("cannot resolve the Maven artifacts of ingot.toml:"), e.getMessage());
        assertTrue(e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("checksum"), e.getMessage());
        assertFalse(Files.exists(cached("a", "1.0")), "a file that failed its checksum is not kept");
    }

    @Test
    void aRepositoryThatNeedsCredentialsReadsThemFromTheEnvironment() {
        repo.artifact(G, "a", "1.0").publish();
        repo.requireCredentials("ci", "s3cret");
        Resolution r = resolution(root(dep("a", "1.0")));

        IngotException e = assertThrows(IngotException.class, () -> resolver(Map.of()).resolve(r, lock, MavenResolver.Options.DEFAULT));
        assertTrue(e.getMessage().contains("401"), e.getMessage());
        assertTrue(e.getMessage().contains("INGOT_MAVEN_CENTRAL_USERNAME"), "explains where credentials come from: " + e.getMessage());

        MavenResolution ok = resolver(Map.of("INGOT_MAVEN_CENTRAL_USERNAME", "ci", "INGOT_MAVEN_CENTRAL_PASSWORD", "s3cret"))
                .resolve(r, lock, MavenResolver.Options.DEFAULT);
        assertEquals(List.of("a-1.0.jar"), names(ok.classpath(MavenScope.COMPILE)));
        assertFalse(ok.lockfile().render().contains("s3cret"));
    }

    @Test
    void credentialsCanComeFromAPrivateFileInTheIngotHome() throws Exception {
        repo.artifact(G, "a", "1.0").publish();
        repo.requireCredentials("ci", "s3cret");
        Path file = home.resolve("maven/credentials.toml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "[central]\nusername = \"ci\"\npassword = \"s3cret\"\n");
        Resolution r = resolution(root(dep("a", "1.0")));

        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        IngotException e = assertThrows(IngotException.class, () -> resolver(Map.of()).resolve(r, lock, MavenResolver.Options.DEFAULT));
        assertEquals(file + " can be read by other users; it holds credentials, so make it private: chmod 600 " + file, e.getMessage());
        assertEquals(0, repo.requests());

        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        assertEquals(List.of("a-1.0.jar"),
                names(resolver(Map.of()).resolve(r, lock, MavenResolver.Options.DEFAULT).classpath(MavenScope.COMPILE)));
    }

    @Test
    void credentialsAreNeverSentOverPlainHttpToAnotherHost() {
        Manifest m = ManifestParser.parse("ingot.toml", "[package]\nname = \"app\"\n\n[dependencies]\n" + dep("a", "1.0")
                + "\n[maven-repositories]\ncentral = { url = \"" + repo.url() + "\", allow-http = true }\n"
                + "corp = { url = \"http://maven.example.invalid/releases\", allow-http = true }\n");
        IngotException e = assertThrows(IngotException.class, () -> resolver(Map.of("INGOT_MAVEN_CORP_USERNAME", "ci",
                "INGOT_MAVEN_CORP_PASSWORD", "s3cret")).resolve(resolution(m), lock, MavenResolver.Options.DEFAULT));
        assertEquals("maven repository \"corp\" uses plain http to maven.example.invalid and has credentials; credentials are sent over"
                + " http only to a loopback address. Use https.", e.getMessage());
        assertEquals(0, repo.requests());
    }

    // The lock --------------------------------------------------------------------------------

    @Test
    void aLockedBuildMakesNoRequestAndWorksOffline() {
        repo.artifact(G, "a", "1.0").dependsOn(G, "b", "1.0").publish();
        repo.artifact(G, "b", "1.0").publish();
        Resolution r = resolution(root(dep("a", "1.0")));
        List<Path> online = resolve(r).classpath(MavenScope.RUNTIME);
        repo.reset();
        repo.close();

        MavenResolution offline = resolve(r, new MavenResolver.Options(true, true, false, false));
        assertTrue(offline.fromLock());
        assertFalse(offline.changed());
        assertEquals(online, offline.classpath(MavenScope.RUNTIME));
        assertEquals(0, repo.requests());
    }

    @Test
    void aMissingJarIsDownloadedAgainAndCheckedAgainstTheLock() throws Exception {
        repo.artifact(G, "a", "1.0").publish();
        Resolution r = resolution(root(dep("a", "1.0")));
        resolve(r);
        Files.delete(cached("a", "1.0"));
        repo.reset();

        assertEquals(List.of("a-1.0.jar"), names(resolve(r).classpath(MavenScope.COMPILE)));
        assertTrue(repo.requests() > 0);

        // The repository now serves other bytes under the locked version.
        repo.republish(G, "a", "1.0", "rebuilt");
        Files.delete(cached("a", "1.0"));
        IngotException e = assertThrows(IngotException.class, () -> resolve(r));
        assertTrue(e.getMessage().startsWith("com.example:a 1.0 does not match ingot.lock: the lock has sha256:"), e.getMessage());
        assertFalse(Files.exists(cached("a", "1.0")), "the file that failed is not kept");

        repo.close();
        IngotException offline = assertThrows(IngotException.class, () -> resolve(r, new MavenResolver.Options(false, true, false, false)));
        assertTrue(offline.getMessage().contains("com.example:a 1.0 is not in " + home.resolve("maven/repository")), offline.getMessage());
    }

    @Test
    void aCachedJarChangedInPlaceIsNoticedAndReplaced() throws Exception {
        repo.artifact(G, "a", "1.0").publish();
        Resolution r = resolution(root(dep("a", "1.0")));
        String hash = resolve(r).lockfile().maven().find("com.example:a").orElseThrow().hash();
        Path jar = cached("a", "1.0");
        jar.toFile().setWritable(true);
        Files.writeString(jar, "tampered and longer than the original");

        MavenResolution again = resolve(r);
        assertEquals(hash, sha256(jar), "replaced by the locked bytes");
        assertEquals(List.of(jar), again.classpath(MavenScope.COMPILE));
    }

    @Test
    void anEditOfTheSameSizeIsCaughtByVerify() throws Exception {
        repo.artifact(G, "a", "1.0").publish();
        Resolution r = resolution(root(dep("a", "1.0")));
        String hash = resolve(r).lockfile().maven().find("com.example:a").orElseThrow().hash();
        Path jar = cached("a", "1.0");
        byte[] bytes = Files.readAllBytes(jar);
        Arrays.fill(bytes, (byte) 'x');
        java.nio.file.attribute.FileTime time = Files.getLastModifiedTime(jar);
        jar.toFile().setWritable(true);
        Files.write(jar, bytes);
        Files.setLastModifiedTime(jar, time);
        jar.toFile().setWritable(false);

        resolve(r, new MavenResolver.Options(false, false, false, true));
        assertEquals(hash, sha256(jar));
    }

    @Test
    void lockedFailsWhenTheMavenRequestsChanged() {
        repo.artifact(G, "a", "1.0").publish();
        repo.artifact(G, "b", "1.0").publish();
        resolve(resolution(root(dep("a", "1.0"))));

        IngotException e = assertThrows(IngotException.class,
                () -> resolve(resolution(root(dep("a", "1.0") + dep("b", "1.0"))), new MavenResolver.Options(true, false, false, false)));
        assertEquals("ingot.lock is out of date: Maven resolution adds com.example:b 1.0. Run the standalone resolution without"
                + " --locked and commit the result.", e.getMessage());
    }

    @Test
    void aRepublishedArtifactFailsAFreshResolutionAgainstTheLock() throws Exception {
        repo.artifact(G, "a", "1.0").publish();
        repo.artifact(G, "b", "1.0").publish();
        resolve(resolution(root(dep("a", "1.0"))));
        repo.republish(G, "a", "1.0", "rebuilt");
        Files.delete(cached("a", "1.0"));

        // A new request changes the inputs, so the graph is resolved again; a stays at 1.0.
        IngotException e = assertThrows(IngotException.class, () -> resolve(resolution(root(dep("a", "1.0") + dep("b", "1.0")))));
        assertTrue(e.getMessage().startsWith("com.example:a 1.0 does not match ingot.lock: the lock has sha256:"), e.getMessage());
    }

    @Test
    void withoutMavenDependenciesNothingIsResolvedOrWritten() {
        LockEntry git = new LockEntry("example.com/acme/lib", "1.0.0", "https://example.com/acme/lib.git", "v1.0.0", COMMIT,
                "sha256:" + "1".repeat(64), List.of());
        lock = new Lockfile(List.of(git), "sha256:" + "2".repeat(64));
        MavenResolution r = resolve(resolution(root("")));
        assertFalse(r.changed());
        assertEquals(MavenLock.EMPTY, r.lockfile().maven());
        assertEquals(List.of(), r.classpath(MavenScope.TEST));
        assertFalse(Files.exists(home.resolve("maven")));
    }

    @Test
    void lockWritesTheMavenSectionAndKeepsTheGitEntries() throws Exception {
        repo.artifact(G, "a", "1.0").publish();
        Path dir = tmp.resolve("project");
        Files.createDirectories(dir);
        LockEntry git = new LockEntry("example.com/acme/lib", "1.0.0", "https://example.com/acme/lib.git", "v1.0.0", COMMIT,
                "sha256:" + "1".repeat(64), List.of());
        Files.writeString(dir.resolve("ingot.lock"), new Lockfile(List.of(git), "sha256:" + "2".repeat(64)).render());
        Resolution r = resolution(root(dep("a", "1.0")));

        MavenResolution written = resolver(Map.of()).lock(dir, r, MavenResolver.Options.DEFAULT);
        assertTrue(written.changed());
        Lockfile onDisk = Lockfile.read(dir).orElseThrow();
        assertEquals(List.of(git), onDisk.entries());
        assertEquals("sha256:" + "2".repeat(64), onDisk.inputs());
        assertEquals(written.lockfile().maven(), onDisk.maven());
        String text = Files.readString(dir.resolve("ingot.lock"), StandardCharsets.UTF_8);

        MavenResolution again = resolver(Map.of()).lock(dir, r, MavenResolver.Options.DEFAULT);
        assertFalse(again.changed());
        assertTrue(again.fromLock());
        assertEquals(text, Files.readString(dir.resolve("ingot.lock"), StandardCharsets.UTF_8));
    }
}
