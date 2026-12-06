package br.com.febasi.ingot.testing;

import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Validates {@code ingot.toml} text against the published {@code schemas/ingot.toml.schema.json}
 * the way a schema-aware TOML editor does: the TOML is read by the core's {@link TomlParser}
 * and the resulting tree is checked as JSON. The schema directory comes from the
 * {@code ingot.schemas} system property set by the build.
 */
public final class ManifestSchema {
    public static final String FILE_NAME = "ingot.toml.schema.json";

    /**
     * One validation error and the JSON pointer of what an editor marks: the offending value,
     * or the key itself for an unknown or malformed key.
     */
    public record Problem(String pointer, String message) {}

    // Errors reported on the object although they are about one of its keys.
    private static final Set<String> KEY_ERRORS = Set.of("additionalProperties", "propertyNames");

    private static Schema schema;

    private ManifestSchema() {}

    public static Path file() {
        return Path.of(System.getProperty("ingot.schemas"), FILE_NAME);
    }

    /** The schema's {@code $id}: the URL a {@code #:schema} directive names. */
    public static String id() {
        return schema().getSchemaNode().get("$id").asString();
    }

    private static synchronized Schema schema() {
        if (schema == null) {
            SchemaRegistryConfig config = SchemaRegistryConfig.builder()
                    .pathType(PathType.JSON_POINTER).locale(Locale.ENGLISH).build();
            try {
                schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                                b -> b.schemaRegistryConfig(config))
                        .getSchema(Files.readString(file()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return schema;
    }

    /** The problems the schema reports for {@code toml}, sorted by pointer; empty when it is valid. */
    public static List<Problem> validate(String toml) {
        return schema().validate(toJson(TomlParser.parse("ingot.toml", toml))).stream()
                .map(m -> new Problem(KEY_ERRORS.contains(m.getKeyword()) && m.getProperty() != null
                        ? m.getInstanceLocation().append(m.getProperty()).toString()
                        : m.getInstanceLocation().toString(), m.getMessage()))
                .sorted(Comparator.comparing(Problem::pointer).thenComparing(Problem::message))
                .toList();
    }

    /** The JSON tree of a parsed TOML table, as a TOML language server hands it to a JSON Schema validator. */
    public static JsonNode toJson(TomlTable table) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        for (String key : table.keys()) {
            node.set(key, value(table.get(key)));
        }
        return node;
    }

    private static JsonNode value(Object v) {
        // An instanceof chain, not a pattern switch: the core compiles for Java 17 (ADR-0031).
        if (v instanceof String s) {
            return JsonNodeFactory.instance.stringNode(s);
        }
        if (v instanceof Long l) {
            return JsonNodeFactory.instance.numberNode(l);
        }
        if (v instanceof Boolean b) {
            return JsonNodeFactory.instance.booleanNode(b);
        }
        if (v instanceof TomlTable t) {
            return toJson(t);
        }
        if (v instanceof List<?> list) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            list.forEach(item -> array.add(value(item)));
            return array;
        }
        throw new IllegalArgumentException("unexpected TOML value " + v.getClass());
    }
}
