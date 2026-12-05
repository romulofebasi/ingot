package br.com.febasi.ingot.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.PackageRef;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ModelBuilderTest {
    private static final String COMMIT = "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a";

    private static Schema schema() throws Exception {
        Path file = Path.of(System.getProperty("ingot.schemas"), "ingot.model-1.schema.json");
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(Files.readString(file));
    }

    private static Resolution resolution() {
        Manifest root = ManifestParser.parse("ingot.toml", """
                [package]
                name = "billing"
                [dependencies]
                "github.com/acme/money-java" = "1.4.0"
                "maven:com.fasterxml.jackson.core:jackson-databind" = "2.18.2"
                [dev-dependencies]
                "maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
                """);
        Manifest money = ManifestParser.parse("money/ingot.toml", """
                [package]
                name = "money-java"
                module = "com.acme.money"
                provides = ["maven:com.acme:money"]
                [dependencies]
                "maven:org.slf4j:slf4j-api" = "2.0.16"
                """);
        ResolvedPackage p = new ResolvedPackage(new PackageRef("github.com/acme/money-java", "https://github.com/acme/money-java.git"),
                "1.4.2", "v1.4.2", COMMIT, money, List.of());
        return new Resolution(root, List.of(p));
    }

    @Test
    void emitsADocumentThatValidatesAgainstTheSchema() throws Exception {
        Map<String, Object> model = ModelBuilder.build(Path.of("/work/billing"), resolution(),
                Map.of("github.com/acme/money-java", "sha256:" + "4".repeat(64)),
                Map.of("github.com/acme/money-java", Path.of("/cache/src/money")));
        JsonNode node = new ObjectMapper().readTree(Json.write(model));
        assertEquals(List.of(), schema().validate(node));
        assertEquals("ingot.model/1", node.get("schema").asString());
        assertEquals("maven:com.acme:money", node.get("packages").get(0).get("provides").get(0).asString());
        // An absolute path of this system: D:\cache\src\money on Windows.
        assertEquals(Path.of("/cache/src/money").toAbsolutePath().toString(), node.get("packages").get(0).get("directory").asString());
        assertEquals("main", node.get("root").get("maven").get(0).get("scope").asString());
        assertEquals("test", node.get("root").get("maven").get(1).get("scope").asString());
    }

    @Test
    void unknownHashesAndDirectoriesAreNullAndStillValid() throws Exception {
        Map<String, Object> model = ModelBuilder.build(Path.of("/work/billing"), resolution(), Map.of(), Map.of());
        JsonNode node = new ObjectMapper().readTree(Json.write(model));
        assertEquals(List.of(), schema().validate(node));
        assertEquals(true, node.get("packages").get(0).get("directory").isNull());
    }

    @Test
    void aMavenEntryNamesThePackageThatProvidesItAndValidates() throws Exception {
        Manifest root = ManifestParser.parse("ingot.toml", """
                [package]
                name = "billing"
                [dependencies]
                "github.com/acme/money-java" = "1.4.0"
                "maven:com.acme:money" = "1.2.0"
                [dev-dependencies]
                "maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
                """);
        Resolution res = new Resolution(root, resolution().packages());

        JsonNode node = new ObjectMapper().readTree(Json.write(ModelBuilder.build(Path.of("/work/billing"), res, Map.of(), Map.of())));

        assertEquals(List.of(), schema().validate(node));
        JsonNode maven = node.get("root").get("maven");
        assertEquals("com.acme:money", maven.get(0).get("coordinate").asString());
        assertEquals("github.com/acme/money-java", maven.get(0).get("providedBy").asString());
        assertEquals(true, maven.get(1).get("providedBy").isNull());
        assertEquals(true, node.get("packages").get(0).get("maven").get(0).get("providedBy").isNull());
    }

    @Test
    void schemaAcceptsAMavenEntryWithoutProvidedByFromAnEarlierVersion() throws Exception {
        JsonNode node = new ObjectMapper().readTree("""
                {"schema": "ingot.model/1",
                 "root": {"name": "billing", "module": null, "java": "25", "directory": "/work/billing",
                          "dependencies": [], "devDependencies": [],
                          "maven": [{"coordinate": "org.slf4j:slf4j-api", "version": "2.0.16", "scope": "main"}]},
                 "packages": []}
                """);
        assertEquals(List.of(), schema().validate(node));
    }

    @Test
    void schemaRejectsAProvidedByThatIsNotAPackagePath() throws Exception {
        JsonNode node = new ObjectMapper().readTree("""
                {"schema": "ingot.model/1",
                 "root": {"name": "billing", "module": null, "java": "25", "directory": "/work/billing",
                          "dependencies": [], "devDependencies": [],
                          "maven": [{"coordinate": "com.acme:money", "version": "1.2.0", "scope": "main", "providedBy": "money"}]},
                 "packages": []}
                """);
        assertEquals(false, schema().validate(node).isEmpty());
    }

    @Test
    void schemaRejectsAnotherSchemaVersion() throws Exception {
        JsonNode node = new ObjectMapper().readTree("{\"schema\": \"ingot.model/2\", \"root\": {}, \"packages\": []}");
        assertEquals(false, schema().validate(node).isEmpty());
    }
}
