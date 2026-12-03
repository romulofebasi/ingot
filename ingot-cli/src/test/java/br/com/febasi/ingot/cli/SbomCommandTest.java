package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.MavenLockEntry;
import br.com.febasi.ingot.maven.MavenRepositoryFixture;
import br.com.febasi.ingot.maven.MavenResolver;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * ING-49 through {@code Main}: {@code ingot sbom} and {@code ingot licenses} on a project whose
 * lock pins git packages of every kind, a package in a subdirectory, Maven artifacts and an
 * annotation processor resolved from the in-process Maven repository. Documents are validated
 * against the official CycloneDX 1.6 and SPDX 2.3 schemas (src/test/resources/sbom-schemas).
 */
class SbomCommandTest {
    private static final String MONEY = "github.com/acme/money-java";
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String SERVLET = "example.com/acme/servlet";
    private static final String METRICS = "example.com/acme/metrics";
    private static final String LIB = "example.com/acme/mono/lib";
    private static final String TESTKIT = "example.com/acme/testkit";
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    static Path tmp;

    private static Path app;
    private static Path home;
    private static Lockfile lock;
    private static MavenRepositoryFixture repo;
    private static GitFixture decimal;

    private record Run(int code, String out, String err) {}

    private static Run run(Path dir, Map<String, String> extra, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Map<String, String> env = new HashMap<>();
        env.put("INGOT_HOME", home.toString());
        // Never the developer's own caches.
        env.put("INGOT_MAVEN_REPO", tmp.resolve("no-m2").toString());
        env.put("GRADLE_USER_HOME", tmp.resolve("no-gradle").toString());
        env.putAll(extra);
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8), env,
                dir, new GitRunner()).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static Run run(String... args) {
        return run(app, Map.of(), args);
    }

    private static GitFixture release(String dir, String name, String license, String tag, String... deps) {
        GitFixture f = GitFixture.create(tmp.resolve(dir));
        f.manifest(GitFixture.packageManifest(name, deps).replace("[package]\n", "[package]\nlicense = \"" + license + "\"\n"));
        f.commit(name);
        f.tag(tag);
        return f;
    }

    @BeforeAll
    static void project() throws Exception {
        home = tmp.resolve("home");
        repo = MavenRepositoryFixture.start(tmp.resolve("repo"));
        repo.artifact("com.example", "api", "1.0").license("The Apache Software License, Version 2.0",
                "https://www.apache.org/licenses/LICENSE-2.0.txt").dependsOn("com.example", "util", "2.0").publish();
        repo.artifact("com.example", "parent", "3").packaging("pom").license("MIT License", null).publish();
        repo.artifact("com.example", "util", "2.0").parent("com.example", "parent", "3").publish();
        repo.artifact("com.example", "servlet-api", "1.0").license("Apache-2.0", null).publish();
        repo.artifact("com.example", "odd", "1.0").license("Some Custom License", null).publish();
        repo.artifact("com.example.tools", "gen", "1.0").license("Eclipse Public License - v 2.0", null).publish();

        decimal = release("decimal", "decimal", "MIT", "v0.9.1");
        GitFixture servlet = release("servlet", "servlet", "GPL-2.0-only WITH Classpath-exception-2.0", "v4.0.0");
        GitFixture metrics = release("metrics", "metrics", "LGPL-2.1-or-later", "v2.0.0");
        GitFixture testkit = release("testkit", "testkit", "Apache 2", "v1.0.0");
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        mono.file("lib/ingot.toml", "[package]\nname = \"lib\"\nlicense = \"LicenseRef-Acme-Internal\"\n");
        mono.commit("lib");
        mono.tag("lib/v1.2.0");
        release("money", "money-java", "Apache-2.0", "v1.4.2",
                "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }",
                "\"" + SERVLET + "\" = { version = \"4.0.0\", git = \"" + servlet.url() + "\", kind = \"compile-only\" }",
                "\"" + METRICS + "\" = { version = \"2.0.0\", git = \"" + metrics.url() + "\", optional = true }",
                "\"maven:com.example:odd\" = { version = \"1.0\", kind = \"runtime-only\" }");

        app = tmp.resolve("billing");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ingot.toml"), """
                [package]
                name = "billing"
                license = "Apache-2.0"

                [dependencies]
                "%s" = { version = "1.4.2", git = "%s" }
                "%s" = { version = "1.2.0", path = "lib", git = "%s", kind = "runtime-only" }
                "maven:com.example:api" = "1.0"
                "maven:com.example:servlet-api" = { version = "1.0", kind = "compile-only" }

                [dev-dependencies]
                "%s" = { version = "1.0.0", git = "%s" }

                [maven-repositories]
                fixture = { url = "%s", allow-http = true }

                [build]
                annotation-processors = ["maven:com.example.tools:gen:1.0"]
                """.formatted(MONEY, tmp.resolve("money").toUri(), LIB, mono.url(), TESTKIT, testkit.url(), repo.url()));
        Run locked = run("lock");
        assertEquals(0, locked.code(), locked.err());
        // Standalone mode pins the Maven artifacts and the processor path, as `ingot build` does.
        Workspace ws = new Workspace(app, new GitSource(home, new GitRunner(), w -> { }));
        Resolution res = ws.lock(true, false).resolution();
        MavenResolver resolver = new MavenResolver(home, Map.of());
        resolver.lock(app, res, MavenResolver.Options.DEFAULT);
        resolver.processorPath(app, ws.manifest(), MavenResolver.ROOT, ws.manifest().build().processors(), MavenResolver.Options.DEFAULT);
        lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of("com.example:api", "com.example:odd", "com.example:servlet-api", "com.example:util"),
                lock.maven().artifacts().stream().map(MavenLockEntry::artifact).toList());
        assertEquals(1, lock.processors().size());
    }

    @AfterAll
    static void stop() {
        repo.close();
    }

    private static final SchemaRegistryConfig FORMAT_ASSERTIONS =
            SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build();

    private static Schema cycloneDxSchema() {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7, b -> b
                .schemaIdResolvers(m -> m.mapPrefix("http://cyclonedx.org/schema/", "classpath:sbom-schemas/cyclonedx/"))
                .schemaRegistryConfig(FORMAT_ASSERTIONS));
        return registry.getSchema(SchemaLocation.of("http://cyclonedx.org/schema/bom-1.6.schema.json"));
    }

    private static Schema spdxSchema() {
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7, b -> b.schemaRegistryConfig(FORMAT_ASSERTIONS))
                .getSchema(SchemaLocation.of("classpath:sbom-schemas/spdx/spdx-2.3.schema.json"));
    }

    private static JsonNode cycloneDx(String... extra) throws Exception {
        List<String> args = new java.util.ArrayList<>(List.of("sbom"));
        args.addAll(List.of(extra));
        Run r = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), args.toArray(String[]::new));
        assertEquals(0, r.code(), r.err());
        return JSON.readTree(r.out());
    }

    private static JsonNode component(JsonNode bom, String purl) {
        for (JsonNode c : bom.get("components")) {
            if (c.get("purl").asString().equals(purl)) {
                return c;
            }
        }
        throw new AssertionError("no component " + purl + " in " + bom.get("components"));
    }

    private static String property(JsonNode component, String name) {
        for (JsonNode p : component.get("properties")) {
            if (p.get("name").asString().equals(name)) {
                return p.get("value").asString();
            }
        }
        return null;
    }

    private static LockEntry entry(String path) {
        return lock.find(path).orElseThrow();
    }

    private static String vcs(LockEntry e) {
        return URLEncoder.encode("git+" + e.source() + "@" + e.commit(), StandardCharsets.UTF_8).replace("+", "%20")
                .replace("%3A", ":");
    }

    private static String moneyPurl() {
        return "pkg:github/acme/money-java@1.4.2";
    }

    private static String decimalPurl() {
        return "pkg:generic/example.com/acme/decimal@0.9.1?vcs_url=" + vcs(entry(DECIMAL));
    }

    private static String libPurl() {
        return "pkg:generic/example.com/acme/mono@1.2.0?vcs_url=" + vcs(entry(LIB)) + "#lib";
    }

    @Test
    void cycloneDxValidatesAgainstTheOfficialSchema() throws Exception {
        JsonNode bom = cycloneDx();
        assertEquals(List.of(), cycloneDxSchema().validate(bom));
        assertEquals("1.6", bom.get("specVersion").asString());
        assertEquals("billing", bom.get("metadata").get("component").get("name").asString());
        assertEquals("Apache-2.0", bom.get("metadata").get("component").get("licenses").get(0).get("expression").asString());
        // The validator is not vacuous: a broken document fails.
        ((ObjectNode) bom).put("bomFormat", "SPDX");
        assertFalse(cycloneDxSchema().validate(bom).isEmpty());
    }

    @Test
    void gitPackagesArePurlsWithCommitAndContentHash() throws Exception {
        JsonNode bom = cycloneDx();
        JsonNode money = component(bom, moneyPurl());
        LockEntry m = entry(MONEY);
        assertEquals(m.hash().substring("sha256:".length()), money.get("hashes").get(0).get("content").asString());
        assertEquals("SHA-256", money.get("hashes").get(0).get("alg").asString());
        assertEquals(m.commit(), property(money, "ingot:commit"));
        assertEquals(m.hash(), property(money, "ingot:content-hash"));
        assertEquals("v1.4.2", property(money, "ingot:tag"));
        assertEquals(m.source(), money.get("externalReferences").get(0).get("url").asString());

        // Another host: a generic purl whose vcs_url names the source and the commit.
        JsonNode dec = component(bom, decimalPurl());
        assertEquals(entry(DECIMAL).hash().substring("sha256:".length()), dec.get("hashes").get(0).get("content").asString());
        assertEquals("MIT", dec.get("licenses").get(0).get("expression").asString());

        // A package in a subdirectory: the repository's purl with the subdirectory as subpath.
        JsonNode lib = component(bom, libPurl());
        assertEquals("lib", property(lib, "ingot:subdir"));
        assertEquals("lib/v1.2.0", property(lib, "ingot:tag"));
        assertEquals("LicenseRef-Acme-Internal", lib.get("licenses").get(0).get("expression").asString());
    }

    @Test
    void mavenArtifactsCarryTheirLockedSha256AndPomLicenses() throws Exception {
        JsonNode bom = cycloneDx();
        JsonNode api = component(bom, "pkg:maven/com.example/api@1.0");
        assertEquals(lock.maven().find("com.example:api").orElseThrow().hash().substring("sha256:".length()),
                api.get("hashes").get(0).get("content").asString());
        assertEquals("com.example", api.get("group").asString());
        assertEquals("Apache-2.0", api.get("licenses").get(0).get("expression").asString());
        assertEquals("pom", property(api, "ingot:license-source"));
        // util has no <licenses>: its parent's apply, as in Maven.
        assertEquals("MIT", component(bom, "pkg:maven/com.example/util@2.0").get("licenses").get(0).get("expression").asString());
        JsonNode odd = component(bom, "pkg:maven/com.example/odd@1.0");
        assertEquals("Some Custom License", odd.get("licenses").get(0).get("license").get("name").asString());
        assertEquals("unknown", property(odd, "ingot:license-status"));
    }

    @Test
    void kindsBecomeScopesAndTheGraphIsComplete() throws Exception {
        JsonNode bom = cycloneDx();
        Map<String, String> scopes = new HashMap<>();
        bom.get("components").forEach(c -> scopes.put(c.get("purl").asString(), c.get("scope").asString()));
        assertEquals("required", scopes.get(moneyPurl()));
        assertEquals("required", scopes.get(decimalPurl()), "inherited through a compile edge");
        assertEquals("required", scopes.get(libPurl()), "runtime-only: the root runs with it");
        assertEquals("excluded", scopes.get(component(bom, purlOf(bom, SERVLET)).get("purl").asString()), "compile-only");
        assertEquals("optional", scopes.get(purlOf(bom, METRICS)), "optional edge of a dependency");
        assertEquals("excluded", scopes.get(purlOf(bom, TESTKIT)), "dev-dependency");
        assertEquals("required", scopes.get("pkg:maven/com.example/odd@1.0"), "runtime-only Maven artifact");
        assertEquals("excluded", scopes.get("pkg:maven/com.example/servlet-api@1.0"), "compile-only: Maven provided");
        assertEquals("excluded", scopes.get("pkg:maven/com.example.tools/gen@1.0"), "annotation processor");
        assertEquals(".", property(component(bom, "pkg:maven/com.example.tools/gen@1.0"), "ingot:processor-of"));

        Map<String, Set<String>> deps = new HashMap<>();
        bom.get("dependencies").forEach(d -> {
            Set<String> on = new HashSet<>();
            d.get("dependsOn").forEach(x -> on.add(x.asString()));
            deps.put(d.get("ref").asString(), on);
        });
        assertEquals(Set.of(moneyPurl(), libPurl(), purlOf(bom, TESTKIT), "pkg:maven/com.example/api@1.0",
                "pkg:maven/com.example/servlet-api@1.0", "pkg:maven/com.example.tools/gen@1.0"), deps.get("ingot:root"));
        assertEquals(Set.of(decimalPurl(), purlOf(bom, SERVLET), purlOf(bom, METRICS), "pkg:maven/com.example/odd@1.0"),
                deps.get(moneyPurl()));
        assertEquals(Set.of("pkg:maven/com.example/util@2.0"), deps.get("pkg:maven/com.example/api@1.0"));
        assertEquals(bom.get("components").size() + 1, deps.size(), "every component has an entry");
    }

    private static String purlOf(JsonNode bom, String path) {
        for (JsonNode c : bom.get("components")) {
            if (c.get("name").asString().equals(path)) {
                return c.get("purl").asString();
            }
        }
        throw new AssertionError("no component named " + path);
    }

    @Test
    void spdxValidatesAndMapsKindsToRelationships() throws Exception {
        Run r = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom", "--format", "spdx");
        assertEquals(0, r.code(), r.err());
        JsonNode doc = JSON.readTree(r.out());
        assertEquals(List.of(), spdxSchema().validate(doc));
        assertEquals("SPDX-2.3", doc.get("spdxVersion").asString());
        assertEquals("2023-11-14T22:13:20Z", doc.get("creationInfo").get("created").asString());
        Map<String, String> ids = new HashMap<>();
        Map<String, JsonNode> byPurl = new HashMap<>();
        for (JsonNode p : doc.get("packages")) {
            if (p.has("externalRefs")) {
                ids.put(p.get("externalRefs").get(0).get("referenceLocator").asString(), p.get("SPDXID").asString());
                byPurl.put(p.get("externalRefs").get(0).get("referenceLocator").asString(), p);
            } else {
                ids.put("root", p.get("SPDXID").asString());
            }
        }
        Set<List<String>> rels = new HashSet<>();
        doc.get("relationships").forEach(x -> rels.add(List.of(x.get("spdxElementId").asString(), x.get("relationshipType").asString(),
                x.get("relatedSpdxElement").asString())));
        JsonNode bom = cycloneDx();
        String root = ids.get("root");
        String money = ids.get(moneyPurl());
        assertTrue(rels.contains(List.of("SPDXRef-DOCUMENT", "DESCRIBES", root)), rels.toString());
        assertTrue(rels.contains(List.of(root, "DEPENDS_ON", money)));
        assertTrue(rels.contains(List.of(money, "DEPENDS_ON", ids.get(decimalPurl()))));
        assertTrue(rels.contains(List.of(ids.get(purlOf(bom, SERVLET)), "PROVIDED_DEPENDENCY_OF", money)));
        assertTrue(rels.contains(List.of(ids.get(purlOf(bom, METRICS)), "OPTIONAL_DEPENDENCY_OF", money)));
        assertTrue(rels.contains(List.of(ids.get(libPurl()), "RUNTIME_DEPENDENCY_OF", root)));
        assertTrue(rels.contains(List.of(ids.get(purlOf(bom, TESTKIT)), "TEST_DEPENDENCY_OF", root)));
        assertTrue(rels.contains(List.of(ids.get("pkg:maven/com.example.tools/gen@1.0"), "BUILD_TOOL_OF", root)));
        assertTrue(rels.contains(List.of(ids.get("pkg:maven/com.example/api@1.0"), "DEPENDS_ON", ids.get("pkg:maven/com.example/util@2.0"))));

        LockEntry m = entry(MONEY);
        JsonNode moneyPackage = byPurl.get(moneyPurl());
        assertEquals("git+" + m.source() + "@" + m.commit(), moneyPackage.get("downloadLocation").asString());
        assertEquals(m.hash().substring("sha256:".length()), moneyPackage.get("checksums").get(0).get("checksumValue").asString());
        assertEquals("Apache-2.0", moneyPackage.get("licenseDeclared").asString());
        // A license that is not SPDX becomes a LicenseRef defined in the document.
        String odd = byPurl.get("pkg:maven/com.example/odd@1.0").get("licenseDeclared").asString();
        assertTrue(odd.startsWith("LicenseRef-Some-Custom-License-"), odd);
        Set<String> defined = new HashSet<>();
        doc.get("hasExtractedLicensingInfos").forEach(x -> defined.add(x.get("licenseId").asString()));
        assertTrue(defined.contains(odd));
        assertTrue(defined.contains("LicenseRef-Acme-Internal"));
    }

    @Test
    void theSameLockAndTimestampGiveTheSameBytes() throws Exception {
        Run a = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom");
        Run b = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom");
        assertEquals(a.out(), b.out());
        Run c = run(app, Map.of(), "sbom", "--timestamp", "2026-12-01T00:00:00Z");
        JsonNode first = JSON.readTree(a.out());
        JsonNode other = JSON.readTree(c.out());
        assertEquals("2023-11-14T22:13:20Z", first.get("metadata").get("timestamp").asString());
        assertEquals("2026-12-01T00:00:00Z", other.get("metadata").get("timestamp").asString());
        assertNotEquals(first.get("serialNumber").asString(), other.get("serialNumber").asString());
        Run s1 = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom", "--format", "spdx");
        Run s2 = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom", "--format", "spdx");
        assertEquals(s1.out(), s2.out());
    }

    @Test
    void outputWritesAFile() throws Exception {
        Run r = run(app, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom", "--output", "sbom.cdx.json");
        assertEquals(0, r.code(), r.err());
        assertTrue(r.out().startsWith("wrote sbom.cdx.json (CycloneDX 1.6, 11 components)"), r.out());
        assertEquals(List.of(), cycloneDxSchema().validate(JSON.readTree(Files.readString(app.resolve("sbom.cdx.json")))));
        Files.delete(app.resolve("sbom.cdx.json"));
    }

    @Test
    void licensesPrintsATableWithUnknownsFlagged() {
        Run r = run("licenses");
        assertEquals(0, r.code(), r.err());
        List<String> lines = r.out().lines().toList();
        assertTrue(lines.getFirst().matches("PACKAGE\\s+VERSION\\s+SCOPE\\s+LICENSE\\s+SOURCE"), r.out());
        assertTrue(r.out().contains(MONEY), r.out());
        assertTrue(lines.stream().anyMatch(l -> l.matches(TESTKIT.replace(".", "\\.") + "\\s+1\\.0\\.0\\s+excluded\\s+unknown: \"Apache 2\"\\s+manifest")),
                r.out());
        assertTrue(lines.stream().anyMatch(l -> l.matches("maven:com\\.example:util\\s+2\\.0\\s+required\\s+MIT\\s+pom")), r.out());
        assertEquals("11 packages: 9 with an SPDX license, 2 unknown, 0 without a license", lines.getLast());
    }

    @Test
    void licensesJsonFollowsItsSchema() throws Exception {
        Run r = run("licenses", "--json");
        assertEquals(0, r.code(), r.err());
        JsonNode doc = JSON.readTree(r.out());
        Path schema = Path.of(System.getProperty("ingot.schemas"), "ingot.licenses-1.schema.json");
        assertEquals(List.of(), SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(Files.readString(schema)).validate(doc));
        assertEquals("ingot.licenses/1", doc.get("schema").asString());
        JsonNode first = doc.get("packages").get(0);
        assertEquals(DECIMAL, first.get("package").asString());
        assertEquals("MIT", first.get("license").asString());
        assertTrue(first.get("verified").asBoolean(), "read from the manifest at the locked commit");
        for (JsonNode p : doc.get("packages")) {
            if (p.get("source").asString().equals("pom")) {
                assertFalse(p.get("verified").asBoolean(), "a POM from a local cache is not covered by the lock: " + p);
            }
        }
        assertFalse(doc.has("policy"));
    }

    private static Path policy(String name, String text) throws Exception {
        Path file = tmp.resolve(name);
        Files.writeString(file, text);
        return file;
    }

    private static final String ALLOW = """
            allow = ["Apache-2.0", "MIT", "EPL-2.0", "GPL-2.0-only WITH Classpath-exception-2.0", "LicenseRef-Acme-Internal"]
            deny = ["LGPL-2.1-or-later"]
            """;

    @Test
    void aDeniedLicenseFailsThePolicyNamingThePackageAndTheLicense() throws Exception {
        Path file = policy("deny.toml", ALLOW);
        Run r = run("licenses", "--policy", file.toString());
        assertEquals(SbomCommand.VIOLATION, r.code(), r.out() + r.err());
        assertTrue(r.out().contains("violation: " + METRICS + " 2.0.0: LGPL-2.1-or-later is denied\n"), r.out());
        // Unknown licenses fail too unless the policy says unknown = "allow".
        assertTrue(r.out().contains("violation: " + TESTKIT + " 1.0.0: license not recognized: unknown: \"Apache 2\"\n"), r.out());
        assertTrue(r.out().contains("violation: maven:com.example:odd 1.0: license not recognized"), r.out());
        assertTrue(r.out().contains("license policy: 3 violations"), r.out());
        assertFalse(r.out().contains("violation: " + MONEY), r.out());
    }

    @Test
    void exceptionsWithAReasonPassAndStaleOnesWarn() throws Exception {
        Path file = policy("excepted.toml", ALLOW + """

                [[exception]]
                package = "%s"
                reason = "Only used by the metrics adapter, approved in LEGAL-7"

                [[exception]]
                package = "%s"
                version = "1.0.0"
                reason = "Test only"

                [[exception]]
                package = "maven:com.example:odd"
                version = "1.0"
                reason = "Custom license reviewed in LEGAL-9"

                [[exception]]
                package = "maven:com.example:gone"
                reason = "Removed last year"
                """.formatted(METRICS, TESTKIT));
        Run r = run("licenses", "--policy", file.toString());
        assertEquals(0, r.code(), r.out() + r.err());
        assertTrue(r.out().contains("excepted: " + METRICS + " 2.0.0: Only used by the metrics adapter, approved in LEGAL-7"), r.out());
        assertTrue(r.out().contains("license policy: no violations"), r.out());
        assertEquals("warning: the license policy has an exception for maven:com.example:gone that matches no package\n", r.err());
    }

    @Test
    void anAllowListRejectsWhatItDoesNotName() throws Exception {
        Path file = policy("strict.toml", """
                allow = ["Apache-2.0"]
                unknown = "allow"
                """);
        Run r = run("licenses", "--policy", file.toString(), "--json");
        assertEquals(SbomCommand.VIOLATION, r.code(), r.out() + r.err());
        JsonNode doc = JSON.readTree(r.out());
        Map<String, String> outcomes = new HashMap<>();
        doc.get("packages").forEach(p -> outcomes.put(p.get("package").asString(), p.get("policy").get("outcome").asString()));
        assertEquals("allowed", outcomes.get(MONEY));
        assertEquals("not-allowed", outcomes.get(DECIMAL));
        assertEquals("allowed", outcomes.get(TESTKIT), "unknown = \"allow\"");
        assertEquals(6, doc.get("policy").get("violations").asInt(), r.out());
    }

    @Test
    void skipScopesLeavesBuildAndTestComponentsUnchecked() throws Exception {
        Path file = policy("skip.toml", """
                allow = ["Apache-2.0", "MIT", "GPL-2.0-only WITH Classpath-exception-2.0", "LicenseRef-Acme-Internal"]
                deny = ["LGPL-2.1-or-later"]
                skip-scopes = ["excluded"]
                """);
        Run r = run("licenses", "--policy", file.toString());
        assertEquals(SbomCommand.VIOLATION, r.code(), r.out() + r.err());
        // testkit (dev) and gen (processor) are excluded: skipped, not violations; EPL-2.0 is not even allowed.
        assertTrue(r.out().lines().anyMatch(l -> l.startsWith(TESTKIT) && l.endsWith("skipped")), r.out());
        assertTrue(r.out().lines().anyMatch(l -> l.startsWith("maven:com.example.tools:gen") && l.endsWith("skipped")), r.out());
        assertTrue(r.out().contains("violation: " + METRICS + " 2.0.0: LGPL-2.1-or-later is denied"), r.out());
        assertTrue(r.out().contains("license policy: 2 violations"), r.out());
    }

    @Test
    void aBrokenPolicyIsAnErrorNotAPass() throws Exception {
        Run noReason = run("licenses", "--policy", policy("bad.toml", "[[exception]]\npackage = \"x\"\n").toString());
        assertEquals(Main.FAILED, noReason.code());
        assertTrue(noReason.err().contains("[[exception]] for x needs a reason"), noReason.err());
        Run typo = run("licenses", "--policy", policy("typo.toml", "allow = [\"Apache 2\"]\n").toString());
        assertEquals(Main.FAILED, typo.code());
        assertTrue(typo.err().contains("\"Apache 2\" in allow is not an SPDX license identifier"), typo.err());
    }

    @Test
    void nothingIsReadFromTheNetworkByDefault() {
        Run r = run(app, Map.of("INGOT_HOME", tmp.resolve("empty-home").toString()), "sbom");
        assertEquals(Main.FAILED, r.code());
        assertTrue(r.err().contains("run `ingot fetch`, or pass --refresh"), r.err());
        Run usage = run("sbom", "--format", "xml");
        assertEquals(Main.USAGE, usage.code());
    }

    @Test
    void bridgeModeListsDeclaredArtifactsWithoutHashes() throws Exception {
        Path bridge = tmp.resolve("bridge");
        Files.createDirectories(bridge);
        Files.writeString(bridge.resolve("ingot.toml"), """
                [package]
                name = "bridge"

                [dependencies]
                "%s" = { version = "0.9.1", git = "%s" }
                "maven:com.example:api" = "1.0"
                "maven:com.example:absent" = "[1.0,2.0)"
                """.formatted(DECIMAL, decimal.url()));
        assertEquals(0, run(bridge, Map.of(), "lock").code());
        Run r = run(bridge, Map.of("SOURCE_DATE_EPOCH", "1700000000"), "sbom");
        assertEquals(0, r.code(), r.err());
        JsonNode bom = JSON.readTree(r.out());
        assertEquals(List.of(), cycloneDxSchema().validate(bom));
        JsonNode api = component(bom, "pkg:maven/com.example/api@1.0");
        assertFalse(api.has("hashes"), "the build tool resolves it; the lock has no hash");
        assertEquals("maven-declared", property(api, "ingot:kind"));
        assertEquals("Apache-2.0", api.get("licenses").get(0).get("expression").asString(), "its POM is in a local repository");
        JsonNode absent = component(bom, "pkg:maven/com.example/absent@%5B1.0%2C2.0%29");
        assertEquals("none", property(absent, "ingot:license-status"));

        // A manifest edit after the lock: the lock no longer describes the project.
        Files.writeString(bridge.resolve("ingot.toml"), Files.readString(bridge.resolve("ingot.toml"))
                .replace("\"maven:com.example:api\"", "\"" + SERVLET + "\" = { version = \"4.0.0\", git = \"" + tmp.resolve("servlet").toUri()
                        + "\" }\n\"maven:com.example:api\""));
        Run stale = run(bridge, Map.of(), "sbom");
        assertEquals(Main.FAILED, stale.code());
        assertTrue(stale.err().contains("ingot.lock is out of date"), stale.err());
    }
}
