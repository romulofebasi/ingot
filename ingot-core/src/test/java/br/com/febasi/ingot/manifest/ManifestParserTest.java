package br.com.febasi.ingot.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ManifestParserTest {
    static final String COMMIT = "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a";

    static final String MINIMAL_MANIFEST = "[package]\nname = \"app\"\n";

    /** Uses every key ManifestParser accepts; also validated against the JSON Schema. */
    static final String FULL_MANIFEST = """
            [package]
            name = "billing"
            module = "com.acme.billing"
            java = "21"
            description = "Billing."
            license = "Apache-2.0"
            main = "com.acme.billing.Main"
            provides = ["maven:com.acme:billing"]

            [dependencies]
            "github.com/acme/money-java" = "1.4.0"
            "github.com/acme/sdk" = { tag = "v2.1.0", git = "git@github.com:acme/sdk.git" }
            "github.com/acme/wip" = { rev = "%s" }
            "maven:com.fasterxml.jackson.core:jackson-databind" = "2.18.2"

            [dev-dependencies]
            "maven:org.junit.jupiter:junit-jupiter" = { version = "5.11.4" }
            """.formatted(COMMIT);

    @Test
    void transportIsGitUnlessTheRootOptsIn() {
        assertEquals(PackageInfo.GIT, ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST).pkg().transport());
        assertEquals(PackageInfo.VENDOR,
                ManifestParser.parse("ingot.toml", "[package]\nname = \"x\"\ntransport = \"vendor\"\n").pkg().transport());
        br.com.febasi.ingot.toml.TomlException e = org.junit.jupiter.api.Assertions.assertThrows(br.com.febasi.ingot.toml.TomlException.class,
                () -> ManifestParser.parse("ingot.toml", "[package]\nname = \"x\"\ntransport = \"ftp\"\n"));
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("transport must be"), e.getMessage());
    }

    @Test
    void aGitValueGitWouldReadAsAnOptionOrAHelperIsRefused() {
        for (String git : List.of("--upload-pack=x", "ext::sh", "fd::7", "-oProxyCommand=x@h:a", "git@-h:a", "a b", "")) {
            TomlException e = assertThrows(TomlException.class, () -> ManifestParser.parse("ingot.toml",
                    "[package]\nname = \"x\"\n[dependencies]\n\"github.com/a/b\" = { version = \"1.0.0\", git = \"" + git + "\" }\n"), git);
            org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().startsWith("ingot.toml:4:"), e.getMessage());
            org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("git must be an https://, ssh://, git:// or file:// URL"),
                    e.getMessage());
        }
        Manifest ok = ManifestParser.parse("ingot.toml",
                "[package]\nname = \"x\"\n[dependencies]\n\"github.com/a/b\" = { version = \"1.0.0\", git = \"git@github.com:a/b.git\" }\n");
        assertEquals("git@github.com:a/b.git", ((GitDependency) ok.dependencies().getFirst()).git());
    }

    @Test
    void mainIsAQualifiedClassName() {
        assertNull(ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST).pkg().main());
        TomlException e = assertThrows(TomlException.class,
                () -> ManifestParser.parse("ingot.toml", "[package]\nname = \"x\"\nmain = \"Main\"\n"));
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("main must be a fully qualified class name"), e.getMessage());
        assertThrows(TomlException.class, () -> ManifestParser.parse("ingot.toml", "[package]\nname = \"x\"\nmain = \"com.acme.\"\n"));
    }

    @Test
    void parsesAFullManifest() {
        Manifest m = ManifestParser.parse("ingot.toml", FULL_MANIFEST);
        assertEquals(new PackageInfo("billing", "com.acme.billing", "21", "Billing.", "Apache-2.0", List.of("com.acme:billing"),
                PackageInfo.GIT, "com.acme.billing.Main"), m.pkg());
        assertEquals(List.of(
                new GitDependency("github.com/acme/money-java", new Requirement.Minimum(Version.parse("1.4.0")), null),
                new GitDependency("github.com/acme/sdk", new Requirement.Minimum(Version.parse("2.1.0")), "git@github.com:acme/sdk.git"),
                new GitDependency("github.com/acme/wip", new Requirement.Revision(COMMIT), null)), m.gitDependencies());
        assertEquals(List.of(new MavenDependency("com.fasterxml.jackson.core", "jackson-databind", "2.18.2")), m.mavenDependencies());
        assertEquals(List.of(new MavenDependency("org.junit.jupiter", "junit-jupiter", "5.11.4")), m.mavenDevDependencies());
        assertEquals("https://github.com/acme/money-java.git", m.gitDependencies().getFirst().url());
    }

    @Test
    void readsAPackageInARepositorySubdirectory() {
        Manifest m = ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST + """
                [dependencies]
                "github.com/acme/mono/libs/money" = { version = "1.2.0", path = "libs/money" }
                "github.com/acme/mono/app" = { tag = "app/v0.3.0", path = "app", git = "git@github.com:acme/mono.git" }
                "github.com/acme/mono" = "2.0.0"
                """);
        GitDependency money = m.gitDependencies().get(0);
        assertEquals("libs/money", money.subdir());
        assertEquals("github.com/acme/mono", money.repository());
        assertEquals("https://github.com/acme/mono.git", money.url(), "the default URL is the repository's, not the package path's");
        GitDependency app = m.gitDependencies().get(1);
        assertEquals(new Requirement.Minimum(Version.parse("0.3.0")), app.requirement(), "the tag carries the subdirectory prefix");
        assertEquals("git@github.com:acme/mono.git", app.url());
        GitDependency root = m.gitDependencies().get(2);
        assertEquals("", root.subdir());
        assertEquals("https://github.com/acme/mono.git", root.url(), "the root package shares the repository URL");
    }

    @Test
    void readsAWorkspace() {
        Manifest m = ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST + """
                [workspace]
                repository = "github.com/acme/mono"
                members = ["lib", "tools/cli"]
                """);
        assertEquals(new WorkspaceInfo("github.com/acme/mono", List.of("lib", "tools/cli")), m.workspace());
        assertEquals("github.com/acme/mono/tools/cli", m.workspace().memberPath("tools/cli"));
        assertNull(ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST).workspace());
    }

    @Test
    void readsDependencyKindsForPackagesAndMavenArtifacts() {
        Manifest m = ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST + """
                [dependencies]
                "github.com/acme/api" = { version = "4.0.0", kind = "compile-only" }
                "github.com/acme/binding" = { version = "1.0.0", kind = "runtime-only" }
                "github.com/acme/plugin" = { version = "2.0.0", optional = true }
                "github.com/acme/plain" = { version = "1.0.0", kind = "compile", optional = false }
                "github.com/acme/short" = "1.0.0"
                "maven:jakarta.servlet:jakarta.servlet-api" = { version = "6.1.0", kind = "compile-only" }
                "maven:org.slf4j:slf4j-simple" = { version = "2.0.16", kind = "runtime-only" }
                "maven:com.acme:integration" = { version = "1.0", optional = true }
                "maven:com.acme:plain" = "1.0"
                """);
        assertEquals(List.of(DependencyKind.COMPILE_ONLY, DependencyKind.RUNTIME_ONLY, DependencyKind.OPTIONAL,
                DependencyKind.COMPILE, DependencyKind.COMPILE), m.gitDependencies().stream().map(GitDependency::kind).toList());
        assertEquals(List.of(DependencyKind.COMPILE_ONLY, DependencyKind.RUNTIME_ONLY, DependencyKind.OPTIONAL,
                DependencyKind.COMPILE), m.mavenDependencies().stream().map(MavenDependency::kind).toList());
        assertEquals(new GitDependency("github.com/acme/short", new Requirement.Minimum(Version.parse("1.0.0")), null),
                m.gitDependencies().get(4), "a dependency without kind is compile, as before kinds existed");
    }

    @Test
    void defaultsJavaAndOptionalFields() {

        Manifest m = ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST);
        assertEquals(PackageInfo.DEFAULT_JAVA, m.pkg().java());
        assertNull(m.pkg().module());
        assertEquals(List.of(), m.dependencies());
    }

    @Test
    void readsMavenRepositoriesInDeclarationOrder() {
        Manifest m = ManifestParser.parse("ingot.toml", """
                [package]
                name = "app"

                [maven-repositories]
                central = "https://nexus.example.com/repository/maven-central/"
                corp = { url = "http://127.0.0.1:8081/releases", allow-http = true, groups = ["com.acme", "org.acme.tools"] }
                """);
        assertEquals(List.of(
                new MavenRepository("central", "https://nexus.example.com/repository/maven-central/", false),
                new MavenRepository("corp", "http://127.0.0.1:8081/releases", true, List.of("com.acme", "org.acme.tools"))), m.mavenRepositories());
        assertEquals(List.of(), ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST).mavenRepositories());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
            missing package   | [dependencies]                                     | ingot.toml:1:1: missing [package] table
            missing name      | [package]\\njava = "25"                            | ingot.toml:1:1: [package] needs a name, for example name = "money-java"
            unknown top key   | name = "x"                                         | ingot.toml:1:1: unknown key "name" (expected [package], [dependencies], [dev-dependencies], [workspace], [maven-repositories], [build], [allow-processors], [trust], [trust-signers], [trust-packages] or [prebuilt])
            unknown pkg key   | [package]\\nname = "x"\\nversoin = "1"          | ingot.toml:3:1: unknown key "versoin" in [package] (expected one of description, java, license, main, module, name, provides, transport)
            bad name          | [package]\\nname = "Money"                         | ingot.toml:2:8: name must be lowercase letters, digits and '-', starting with a letter
            bad java          | [package]\\nname = "x"\\njava = "25.0"             | ingot.toml:3:8: java must be a release number such as "25"
            module dash       | [package]\\nname = "x"\\nmodule = "com.acme-money"  | ingot.toml:3:10: module must be a Java module name such as com.acme.money
            module keyword    | [package]\\nname = "x"\\nmodule = "com.acme.class"  | ingot.toml:3:10: module must be a Java module name such as com.acme.money
            module underscore | [package]\\nname = "x"\\nmodule = "com._.money"     | ingot.toml:3:10: module must be a Java module name such as com.acme.money
            array as dep      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = ["1"] | ingot.toml:4:20: expected a string, an inline table or a version, found an array
            v prefix          | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = "v1.0.0" | ingot.toml:4:20: write the version without the v ("1.0.0"), or use { tag = "v1.0.0" }
            not semver        | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = "^1.0" | ingot.toml:4:20: "^1.0" is not a semantic version (expected MAJOR.MINOR.PATCH, for example 1.4.0)
            short path        | [package]\\nname = "x"\\n[dependencies]\\n"acme/b" = "1.0.0" | ingot.toml:4:1: "acme/b": a package path needs a host and at least two segments, for example github.com/acme/money-java
            maven no prefix   | [package]\\nname = "x"\\n[dependencies]\\n"org.slf4j:slf4j-api" = "2.0.0" | ingot.toml:4:1: "org.slf4j:slf4j-api": a package path needs a host and at least two segments, for example github.com/acme/money-java (Maven coordinates start with "maven:")
            two forms         | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", tag = "v1.0.0" } | ingot.toml:4:20: "github.com/a/b" needs exactly one of version, tag or rev
            short rev         | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { rev = "a91f3c0" } | ingot.toml:4:28: rev must be a full lowercase commit id (40 or 64 hex digits)
            unknown dep key   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { branch = "main" } | ingot.toml:4:22: unknown key "branch" for "github.com/a/b" (expected one of git, kind, optional, path, rev, tag, version)
            path dot dot      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/lib" = { version = "1.0.0", path = "../lib" } | ingot.toml:4:52: path: invalid segment ".." in subdirectory "../lib": use letters, digits, '.', '_' and '-', and no '.' or '..' segments
            path inner dots   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/lib" = { version = "1.0.0", path = "x/../lib" } | ingot.toml:4:52: path: invalid segment ".." in subdirectory "x/../lib": use letters, digits, '.', '_' and '-', and no '.' or '..' segments
            path absolute     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/lib" = { version = "1.0.0", path = "/lib" } | ingot.toml:4:52: path: a subdirectory is relative to the repository root and separated by '/'
            path not suffix   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/lib" = { version = "1.0.0", path = "core" } | ingot.toml:4:52: "github.com/a/b/lib" must end with /core: a package in a subdirectory is named by its repository path followed by the subdirectory
            path no repo      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/lib" = { version = "1.0.0", path = "lib" } | ingot.toml:4:50: the repository path "github.com/a" of "github.com/a/lib" is not valid: a package path needs a host and at least two segments, for example github.com/acme/money-java
            path empty        | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/lib" = { version = "1.0.0", path = "" } | ingot.toml:4:52: path: a subdirectory cannot be empty; omit path for a package at the repository root
            tag no prefix     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/lib" = { tag = "v1.0.0", path = "lib" } | ingot.toml:4:32: tag "v1.0.0" is not a version tag such as lib/v1.4.0 (the tags of a package in a subdirectory start with the subdirectory)
            root tag prefixed | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { tag = "lib/v1.0.0" } | ingot.toml:4:28: tag "lib/v1.0.0" is not a version tag such as v1.4.0
            workspace no repo | [package]\\nname = "x"\\n[workspace]\\nmembers = ["lib"] | ingot.toml:3:1: [workspace] needs the repository its members are published from, for example repository = "github.com/acme/mono"
            workspace no mbrs | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = [] | ingot.toml:5:11: [workspace] needs members, an array of subdirectories such as members = ["lib", "app"]
            member dot dot    | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = ["../x"] | ingot.toml:5:11: member "../x": invalid segment ".." in subdirectory "../x": use letters, digits, '.', '_' and '-', and no '.' or '..' segments
            member twice      | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = ["lib", "lib"] | ingot.toml:5:11: member "lib" is listed twice
            member nested     | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = ["lib", "lib/core"] | ingot.toml:5:11: member "lib/core" and member "lib" are nested; a member cannot contain another
            bad provides      | [package]\\nname = "x"\\nprovides = ["com.acme:x"] | ingot.toml:3:12: provides entries must look like "maven:group:artifact", found com.acme:x
            unknown kind      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", kind = "provided" } | ingot.toml:4:48: kind must be "compile", "compile-only" or "runtime-only" (for Maven's provided scope write "compile-only")
            kind not string   | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = { version = "1", kind = true } | ingot.toml:4:39: kind must be a string
            optional string   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", optional = "yes" } | ingot.toml:4:52: optional must be true or false
            optional only     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", kind = "compile-only", optional = true } | ingot.toml:4:75: optional = true applies to compile dependencies; a compile-only dependency is never inherited by consumers already
            optional runtime  | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = { version = "1", kind = "runtime-only", optional = true } | ingot.toml:4:66: optional = true applies to compile dependencies; an optional runtime-only dependency would reach no class path of a consumer, so declare it as runtime-only in the project that runs it
            kind in dev       | [package]\\nname = "x"\\n[dev-dependencies]\\n"maven:a:b" = { version = "1", kind = "runtime-only" } | ingot.toml:4:39: kind and optional are not accepted in [dev-dependencies]: they are never inherited, and they are on the test compile and test runtime class paths
            optional in dev   | [package]\\nname = "x"\\n[dev-dependencies]\\n"github.com/a/b" = { version = "1.0.0", optional = false } | ingot.toml:4:52: kind and optional are not accepted in [dev-dependencies]: they are never inherited, and they are on the test compile and test runtime class paths
            http repository   | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "http://maven.example.com/releases" | ingot.toml:4:8: maven repository "corp" must use https; plain http needs { url = "http://...", allow-http = true }
            repository user   | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "https://ci:secret@maven.example.com/" | ingot.toml:4:8: maven repository "corp" has credentials in its URL; credentials never go in ingot.toml (docs/maven-artifacts.md#credentials)
            ftp repository    | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "ftp://maven.example.com/" | ingot.toml:4:8: maven repository "corp" must use https; plain http needs { url = "http://...", allow-http = true }
            repository query  | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "https://maven.example.com/r?token=1" | ingot.toml:4:8: maven repository "corp" must be a plain URL without query or fragment
            repository id     | [package]\\nname = "x"\\n[maven-repositories]\\n"a b" = "https://maven.example.com/" | ingot.toml:4:1: maven repository id "a b" must be letters, digits, '.', '_' and '-'
            repository key    | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { url = "https://m.example.com/", user = "x" } | ingot.toml:4:42: unknown key "user" for maven repository "corp" (expected one of allow-http, groups, url)
            repository no url | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { allow-http = true } | ingot.toml:4:8: maven repository "corp" needs a url
            repository array  | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = ["https://m.example.com/"] | ingot.toml:4:8: maven repository "corp" must be a URL string or an inline table with url
            bad group         | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { url = "https://m.example.com/", groups = ["com/acme"] } | ingot.toml:4:51: groups entries must be group ids such as "com.acme", found com/acme
            group pinned twice | [package]\\nname = "x"\\n[maven-repositories]\\na = { url = "https://a.example.com/", groups = ["com.acme"] }\\nb = { url = "https://b.example.com/", groups = ["com.acme.billing"] } | ingot.toml:5:48: group "com.acme.billing" is also pinned to maven repository "a"; a group can be pinned to one repository only
            """)
    void rejectsInvalidManifestsWithPositions(String name, String input, String message) {
        TomlException e = assertThrows(TomlException.class, () -> ManifestParser.parse("ingot.toml", input.replace("\\n", "\n")));
        assertEquals(message, e.getMessage());
    }

    @Test
    void readsAnnotationProcessorsTheirOptionsAndTheRootsConsent() {
        Manifest m = ManifestParser.parse("ingot.toml", """
                [package]
                name = "money"

                [build]
                annotation-processors = ["maven:org.projectlombok:lombok:1.18.36", "maven:org.mapstruct:mapstruct-processor:1.6.3"]
                processor-options = { "mapstruct.defaultComponentModel" = "spring", "a.b_c" = "x=y z" }

                [allow-processors]
                "github.com/acme/money-java" = ["maven:org.projectlombok:lombok"]
                "github.com/acme/mono/lib" = []
                """);
        assertEquals(List.of(new AnnotationProcessor("org.projectlombok", "lombok", "1.18.36"),
                new AnnotationProcessor("org.mapstruct", "mapstruct-processor", "1.6.3")), m.build().processors());
        assertEquals("org.projectlombok:lombok:1.18.36", m.build().processors().getFirst().gav());
        assertEquals(java.util.Map.of("mapstruct.defaultComponentModel", "spring", "a.b_c", "x=y z"), m.build().options());
        assertEquals(List.of("a.b_c=x=y z", "mapstruct.defaultComponentModel=spring"), m.build().optionArguments());
        assertEquals(java.util.Map.of("github.com/acme/money-java", List.of("org.projectlombok:lombok"), "github.com/acme/mono/lib", List.of()),
                m.allowedProcessors());
        Manifest none = ManifestParser.parse("ingot.toml", MINIMAL_MANIFEST);
        assertEquals(List.of(), none.build().processors());
        assertEquals(java.util.Map.of(), none.allowedProcessors());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
            build key        | [build]\\nprocessors = []                                                     | unknown key "processors" in [build] (expected one of annotation-processors, processor-options)
            not an array     | [build]\\nannotation-processors = "maven:a:b:1"                               | annotation-processors must be an array of "maven:group:artifact:version" strings
            no version       | [build]\\nannotation-processors = ["maven:a:b"]                               | annotation-processors entries must look like "maven:group:artifact:version", found maven:a:b
            git processor    | [build]\\nannotation-processors = ["github.com/acme/gen"]                     | git packages as processors are not supported (ADR-0020), found github.com/acme/gen
            range            | [build]\\nannotation-processors = ["maven:a:b:[1.0,2.0)"]                     | annotation processor "maven:a:b:[1.0,2.0)" needs an exact version
            snapshot         | [build]\\nannotation-processors = ["maven:a:b:1.0-SNAPSHOT"]                  | annotation processor "maven:a:b:1.0-SNAPSHOT" needs an exact version
            latest           | [build]\\nannotation-processors = ["maven:a:b:LATEST"]                        | annotation processor "maven:a:b:LATEST" needs an exact version
            twice            | [build]\\nannotation-processors = ["maven:a:b:1", "maven:a:b:2"]              | annotation processor "maven:a:b" is listed twice
            option key       | [build]\\nprocessor-options = { "a b" = "x" }                                 | processor option "a b" must be Java identifiers separated by dots, as javac -A requires
            option dash      | [build]\\nprocessor-options = { "-processor" = "x" }                          | processor option "-processor" must be Java identifiers separated by dots, as javac -A requires
            option boolean   | [build]\\nprocessor-options = { "a" = true }                                  | processor option "a" must be a string
            option control   | [build]\\nprocessor-options = { "a" = "x\\ty" }                             | processor option "a" must not contain line breaks or control characters
            options array    | [build]\\nprocessor-options = ["a=b"]                                         | processor-options must be an inline table of strings
            allow not array  | [allow-processors]\\n"github.com/a/b" = "maven:x:y"                           | [allow-processors] "github.com/a/b" must be an array of "maven:group:artifact" strings
            allow version    | [allow-processors]\\n"github.com/a/b" = ["maven:x:y:1.0"]                     | [allow-processors] entries name a processor without a version, such as "maven:org.projectlombok:lombok", found maven:x:y:1.0
            allow wildcard   | [allow-processors]\\n"github.com/a/b" = ["*"]                                 | there is no wildcard
            allow bad path   | [allow-processors]\\n"acme/b" = ["maven:x:y"]                                 | [allow-processors] "acme/b": a package path needs a host
            """)
    void rejectsInvalidProcessorDeclarations(String name, String input, String message) {
        String toml = "[package]\nname = \"x\"\n" + input.replace("\\n", "\n");
        TomlException e = assertThrows(TomlException.class, () -> ManifestParser.parse("ingot.toml", toml));
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains(message), e.getMessage());
    }
}
