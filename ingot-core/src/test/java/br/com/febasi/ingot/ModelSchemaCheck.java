package br.com.febasi.ingot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import br.com.febasi.ingot.json.Json;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** Validates an emitted {@code ingot.model/1} document against the published schema. */
final class ModelSchemaCheck {
    private ModelSchemaCheck() {}

    static void assertValid(Map<String, Object> model) throws Exception {
        String json = Json.write(model);
        Path file = Path.of(System.getProperty("ingot.schemas"), "ingot.model-1.schema.json");
        JsonSchema schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(Files.readString(file));
        assertEquals(Set.of(), schema.validate(new ObjectMapper().readTree(json)), json);
    }
}
