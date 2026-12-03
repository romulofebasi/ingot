package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import br.com.febasi.ingot.json.Json;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** Validates an emitted {@code ingot.model/1} document against the published schema. */
final class ModelSchemaCheck {
    private ModelSchemaCheck() {}

    static void assertValid(Map<String, Object> model) throws Exception {
        String json = Json.write(model);
        Path file = Path.of(System.getProperty("ingot.schemas"), "ingot.model-1.schema.json");
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(Files.readString(file));
        assertEquals(List.of(), schema.validate(new ObjectMapper().readTree(json)), json);
    }
}
