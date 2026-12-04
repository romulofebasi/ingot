package br.com.febasi.ingot.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.ManifestSchema;
import br.com.febasi.ingot.toml.TomlException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The published schema and {@link ManifestParser} agree: every manifest the parser accepts
 * validates, and every manifest it rejects fails validation at the offending value.
 */
class ManifestSchemaTest {
    private static final String COMMIT_64 = "b".repeat(64);

    /** The {@code toml} code blocks of docs/manifest.md. */
    static Stream<Arguments> documentedManifests() throws Exception {
        String doc = Files.readString(Path.of(System.getProperty("ingot.docs"), "manifest.md"));
        Matcher m = Pattern.compile("```toml\\n(.*?)```", Pattern.DOTALL).matcher(doc);
        List<Arguments> out = new ArrayList<>();
        while (m.find()) {
            out.add(Arguments.of("docs/manifest.md block " + (out.size() + 1), m.group(1)));
        }
        return out.stream();
    }

    static Stream<Arguments> acceptedManifests() {
        return Stream.of(
                Arguments.of("ManifestParserTest full", ManifestParserTest.FULL_MANIFEST),
                Arguments.of("ManifestParserTest minimal", ManifestParserTest.MINIMAL_MANIFEST),
                Arguments.of("every documented requirement form", """
                        #:schema https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json
                        [package]
                        name = "a1-b"
                        module = "_x.$y.Z9"
                        java = "17"
                        provides = []
                        transport = "vendor"

                        [dependencies]
                        "github.com/acme/min" = "1.4.0"
                        "github.com/acme/table" = { version = "1.4.0" }
                        "github.com/acme/tagged" = { tag = "v1.5.0-rc.1" }
                        "github.com/acme/rev64" = { rev = "%s" }
                        "gitlab.com/group/sub/lib" = { version = "1.4.0", git = "git@gitlab.com:group/sub/lib.git" }
                        "git.example.com/team/lib" = "0.1.0-alpha.1+build.5"
                        "example.com/.hidden/..x" = "1.0.0"
                        "maven:org.slf4j:slf4j-api" = "[2.0,3.0)"

                        [dev-dependencies]
                        "github.com/acme/test-kit" = "2.0.0"
                        """.formatted(COMMIT_64)),
                Arguments.of("dependency kinds", """
                        [package]
                        name = "web-lib"

                        [dependencies]
                        "github.com/acme/api" = { version = "4.0.0", kind = "compile-only" }
                        "github.com/acme/binding" = { version = "1.0.0", kind = "runtime-only" }
                        "github.com/acme/plugin" = { tag = "v2.0.0", optional = true }
                        "github.com/acme/plain" = { version = "1.0.0", kind = "compile", optional = false }
                        "github.com/acme/mono/lib" = { version = "1.0.0", path = "lib", kind = "compile-only" }
                        "maven:jakarta.servlet:jakarta.servlet-api" = { version = "6.1.0", kind = "compile-only" }
                        "maven:org.slf4j:slf4j-simple" = { version = "2.0.16", kind = "runtime-only", optional = false }
                        "maven:com.acme:integration" = { version = "1.0", kind = "compile", optional = true }

                        [dev-dependencies]
                        "maven:org.junit.jupiter:junit-jupiter" = { version = "5.11.4" }
                        """),
                Arguments.of("a workspace root with subdirectory packages", """
                        [package]
                        name = "mono"

                        [workspace]
                        repository = "github.com/acme/mono"
                        members = ["lib", "tools/cli", ".config-x"]

                        [dependencies]
                        "github.com/acme/other/libs/money" = { version = "1.2.0", path = "libs/money" }
                        "github.com/acme/other/app" = { tag = "app/v0.3.0-rc.1", path = "app", git = "git@github.com:acme/other.git" }
                        "github.com/acme/other/x" = { rev = "%s", path = "x" }

                        [maven-repositories]
                        central = "https://nexus.example.com/repository/maven-central/"
                        corp = { url = "http://127.0.0.1:8081/releases", allow-http = true, groups = ["com.acme"] }
                        plain = { url = "https://maven.example.com/releases" }
                        """.formatted(COMMIT_64)),
                Arguments.of("annotation processors and consent", """
                        [package]
                        name = "money"

                        [build]
                        annotation-processors = ["maven:org.projectlombok:lombok:1.18.36", "maven:com.google.dagger:dagger-compiler:2.52"]
                        processor-options = { "mapstruct.defaultComponentModel" = "spring", "x_1.$y" = "a=b c" }

                        [allow-processors]
                        "github.com/acme/money-java" = ["maven:org.projectlombok:lombok"]
                        "github.com/acme/mono/lib" = []
                        """),
                Arguments.of("trust rules in every form (ING-60)", """
                        [package]
                        name = "billing"

                        [trust]
                        mode = "report"

                        [trust-signers]
                        alice = { ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF alice@example" }

                        [trust-packages]
                        "github.com/acme" = { signers = ["alice"], bind = "message" }
                        "github.com/acme/legacy" = { signers = ["alice"] }
                        "gitlab.com/x" = ["alice"]
                        "*" = "unsigned"
                        """),
                Arguments.of("prebuilt binaries", """
                        [package]
                        name = "app"

                        [prebuilt]
                        use = "signed"
                        """));
    }

    @Test
    void theSchemaRejectsAMalformedBoundRule() {
        String base = "[package]\nname = \"billing\"\n\n[trust-packages]\n";
        assertFalse(ManifestSchema.validate(base + "\"github.com/acme\" = { signers = [\"alice\"], bind = \"repository\" }\n").isEmpty());
        assertFalse(ManifestSchema.validate(base + "\"github.com/acme\" = { bind = \"message\" }\n").isEmpty());
        assertFalse(ManifestSchema.validate(base + "\"github.com/acme\" = { signers = [\"alice\"], strict = true }\n").isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource({"documentedManifests", "acceptedManifests"})
    void manifestsTheParserAcceptsValidate(String name, String toml) {
        ManifestParser.parse("ingot.toml", toml);
        assertEquals(List.of(), ManifestSchema.validate(toml));
    }

    @Test
    void docsContainAManifestExample() throws Exception {
        assertFalse(documentedManifests().toList().isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
            missing package   | [dependencies]                                                                  | ~~
            missing name      | [package]\\njava = "25"                                                         | /package
            unknown top key   | name = "x"\\n[package]\\nname = "x"                                             | /name
            unknown pkg key   | [package]\\nname = "x"\\nversoin = "1"                                          | /package/versoin
            package array     | [[package]]\\nname = "x"                                                        | /package
            bad name          | [package]\\nname = "Money"                                                      | /package/name
            bad module        | [package]\\nname = "x"\\nmodule = "com.acme-money"                             | /package/module
            bad java          | [package]\\nname = "x"\\njava = "25.0"                                          | /package/java
            integer java      | [package]\\nname = "x"\\njava = 25                                              | /package/java
            boolean license   | [package]\\nname = "x"\\nlicense = true                                         | /package/license
            bad transport     | [package]\\nname = "x"\\ntransport = "ftp"                                       | /package/transport
            provides string   | [package]\\nname = "x"\\nprovides = "maven:com.acme:x"                          | /package/provides
            bad provides      | [package]\\nname = "x"\\nprovides = ["com.acme:x"]                              | /package/provides/0
            deps not a table  | dependencies = "x"\\n[package]\\nname = "x"                                     | /dependencies
            array as dep      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = ["1"]              | /dependencies/github.com~1a~1b
            v prefix          | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = "v1.0.0"           | /dependencies/github.com~1a~1b
            not semver        | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = "^1.0"             | /dependencies/github.com~1a~1b
            short path        | [package]\\nname = "x"\\n[dependencies]\\n"acme/b" = "1.0.0"                    | /dependencies/acme~1b
            host without dot  | [package]\\nname = "x"\\n[dependencies]\\n"github/a/b" = "1.0.0"                | /dependencies/github~1a~1b
            dot dot segment   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/../b" = "1.0.0"           | /dependencies/github.com~1..~1b
            git suffix        | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b.git" = "1.0.0"        | /dependencies/github.com~1a~1b.git
            maven no prefix   | [package]\\nname = "x"\\n[dependencies]\\n"org.slf4j:slf4j-api" = "2.0.0"       | /dependencies/org.slf4j:slf4j-api
            maven no artifact | [package]\\nname = "x"\\n[dependencies]\\n"maven:org.slf4j" = "2.0.0"           | /dependencies/maven:org.slf4j
            maven blank       | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = " "                     | /dependencies/maven:a:b
            maven no version  | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = { }                     | /dependencies/maven:a:b
            maven scope       | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = { version = "1", scope = "test" } | /dependencies/maven:a:b/scope
            two forms         | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", tag = "v1.0.0" } | /dependencies/github.com~1a~1b
            git only          | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { git = "x" }      | /dependencies/github.com~1a~1b
            blank git         | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", git = "" } | /dependencies/github.com~1a~1b/git
            tag without v     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { tag = "1.0.0" }  | /dependencies/github.com~1a~1b/tag
            short rev         | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { rev = "a91f3c0" } | /dependencies/github.com~1a~1b/rev
            uppercase rev     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { rev = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" } | /dependencies/github.com~1a~1b/rev
            unknown dep key   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { branch = "main" } | /dependencies/github.com~1a~1b/branch
            dev dependency    | [package]\\nname = "x"\\n[dev-dependencies]\\n"github.com/a/b" = "1"            | /dev-dependencies/github.com~1a~1b
            path dot dot      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/c" = { version = "1.0.0", path = "../c" } | /dependencies/github.com~1a~1b~1c/path
            path absolute     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/c" = { version = "1.0.0", path = "/c" } | /dependencies/github.com~1a~1b~1c/path
            path inner dot    | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/c" = { version = "1.0.0", path = "c/./d" } | /dependencies/github.com~1a~1b~1c/path
            tag bad prefix    | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b/c" = { tag = "../v1.0.0", path = "c" } | /dependencies/github.com~1a~1b~1c/tag
            workspace no repo | [package]\\nname = "x"\\n[workspace]\\nmembers = ["lib"]                             | /workspace
            workspace key     | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = ["l"]\\nexclude = ["x"] | /workspace/exclude
            member dot dot    | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = ["../x"] | /workspace/members/0
            no members        | [package]\\nname = "x"\\n[workspace]\\nrepository = "github.com/a/b"\\nmembers = []  | /workspace/members
            unknown kind      | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", kind = "provided" } | /dependencies/github.com~1a~1b/kind
            maven kind        | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = { version = "1", kind = "test" } | /dependencies/maven:a:b/kind
            optional string   | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", optional = "yes" } | /dependencies/github.com~1a~1b/optional
            optional only     | [package]\\nname = "x"\\n[dependencies]\\n"github.com/a/b" = { version = "1.0.0", kind = "compile-only", optional = true } | /dependencies/github.com~1a~1b/optional
            optional runtime  | [package]\\nname = "x"\\n[dependencies]\\n"maven:a:b" = { version = "1", kind = "runtime-only", optional = true } | /dependencies/maven:a:b/optional
            kind in dev       | [package]\\nname = "x"\\n[dev-dependencies]\\n"maven:a:b" = { version = "1", kind = "runtime-only" } | /dev-dependencies/maven:a:b/kind
            optional in dev   | [package]\\nname = "x"\\n[dev-dependencies]\\n"github.com/a/b" = { version = "1.0.0", optional = false } | /dev-dependencies/github.com~1a~1b/optional
            http repository   | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "http://maven.example.com/" | /maven-repositories/corp
            repository user   | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "https://ci:secret@maven.example.com/" | /maven-repositories/corp
            repository query  | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = "https://maven.example.com/r?token=1" | /maven-repositories/corp
            repository id     | [package]\\nname = "x"\\n[maven-repositories]\\n"a b" = "https://maven.example.com/" | /maven-repositories/a b
            repository key    | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { url = "https://m.example.com/", user = "x" } | /maven-repositories/corp/user
            repository no url | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { allow-http = true } | /maven-repositories/corp
            http not allowed  | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { url = "http://m.example.com/", allow-http = false } | /maven-repositories/corp/url
            bad group         | [package]\\nname = "x"\\n[maven-repositories]\\ncorp = { url = "https://m.example.com/", groups = ["com/acme"] } | /maven-repositories/corp/groups/0
            build key         | [package]\\nname = "x"\\n[build]\\nprocessors = []                                  | /build/processors
            processor string  | [package]\\nname = "x"\\n[build]\\nannotation-processors = "maven:a:b:1"             | /build/annotation-processors
            processor no ver  | [package]\\nname = "x"\\n[build]\\nannotation-processors = ["maven:a:b"]             | /build/annotation-processors/0
            processor git     | [package]\\nname = "x"\\n[build]\\nannotation-processors = ["github.com/a/gen"]      | /build/annotation-processors/0
            processor range   | [package]\\nname = "x"\\n[build]\\nannotation-processors = ["maven:a:b:[1,2)"]       | /build/annotation-processors/0
            processor snap    | [package]\\nname = "x"\\n[build]\\nannotation-processors = ["maven:a:b:1.0-snapshot"] | /build/annotation-processors/0
            processor latest  | [package]\\nname = "x"\\n[build]\\nannotation-processors = ["maven:a:b:LATEST"]      | /build/annotation-processors/0
            option key        | [package]\\nname = "x"\\n[build]\\nprocessor-options = { "-processor" = "x" }        | /build/processor-options/-processor
            option boolean    | [package]\\nname = "x"\\n[build]\\nprocessor-options = { "a" = true }               | /build/processor-options/a
            option control    | [package]\\nname = "x"\\n[build]\\nprocessor-options = { "a" = "x\\ty" }          | /build/processor-options/a
            allow string      | [package]\\nname = "x"\\n[allow-processors]\\n"github.com/a/b" = "maven:x:y"        | /allow-processors/github.com~1a~1b
            allow version     | [package]\\nname = "x"\\n[allow-processors]\\n"github.com/a/b" = ["maven:x:y:1"]    | /allow-processors/github.com~1a~1b/0
            allow wildcard    | [package]\\nname = "x"\\n[allow-processors]\\n"github.com/a/b" = ["*"]              | /allow-processors/github.com~1a~1b/0
            allow bad path    | [package]\\nname = "x"\\n[allow-processors]\\n"acme/b" = ["maven:x:y"]              | /allow-processors/acme~1b
            prebuilt value    | [package]\\nname = "x"\\n[prebuilt]\\nuse = "always"                                 | /prebuilt/use
            prebuilt key      | [package]\\nname = "x"\\n[prebuilt]\\nuse = "signed"\\nverify = "reproduced"         | /prebuilt/verify
            prebuilt no use   | [package]\\nname = "x"\\n[prebuilt]\\n                                             | /prebuilt
            """)
    void manifestsTheParserRejectsFailAtTheOffendingValue(String name, String input, String pointer) {
        String toml = input.replace("\\n", "\n");
        assertThrows(TomlException.class, () -> ManifestParser.parse("ingot.toml", toml));
        String expected = pointer == null ? "" : pointer;
        List<ManifestSchema.Problem> problems = ManifestSchema.validate(toml);
        Set<String> pointers = new TreeSet<>();
        problems.forEach(p -> pointers.add(p.pointer()));
        // The most specific error is at the offending value; the others are its ancestors
        // (a failed oneOf on the enclosing value), never somewhere else in the manifest.
        assertTrue(pointers.contains(expected), problems.toString());
        for (String p : pointers) {
            assertTrue(expected.equals(p) || expected.startsWith(p + "/") || p.isEmpty(), problems.toString());
        }
    }

    @Test
    void schemaDefaultJavaIsTheParserDefault() throws Exception {
        JsonNode schema = new ObjectMapper().readTree(Files.readString(ManifestSchema.file()));
        String java = schema.at("/$defs/package/properties/java/default").asString();
        assertEquals(PackageInfo.DEFAULT_JAVA, java);
        assertEquals(PackageInfo.DEFAULT_JAVA, ManifestParser.parse("ingot.toml", MINIMAL).pkg().java());
    }

    private static final String MINIMAL = ManifestParserTest.MINIMAL_MANIFEST;
}
