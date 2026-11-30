package br.com.febasi.ingot.bench.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.com.febasi.ingot.json.Json;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonReaderTest {
    @Test
    void readsWhatTheCoreWriterWrites() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.bench/1");
        doc.put("text", "quote \" slash \\ tab \t newline \n control \u0001");
        doc.put("long", 12345678901L);
        doc.put("double", -1234.5);
        doc.put("flags", List.of(true, false));
        doc.put("nothing", null);
        doc.put("nested", Map.of("samples", List.of(1.5, 2, 3e2)));

        Object read = JsonReader.read(Json.write(doc));

        assertEquals(Json.write(normalize(doc)), Json.write(read));
    }

    @Test
    void readsUnicodeEscapesAndExponents() {
        Map<?, ?> m = (Map<?, ?>) JsonReader.read("{\"a\": \"\\u00e9\\/\", \"b\": 1.5E3, \"c\": null}");
        assertEquals("é/", m.get("a"));
        assertEquals(1500.0, ((Number) m.get("b")).doubleValue());
        assertNull(m.get("c"));
    }

    @Test
    void rejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> JsonReader.read("{\"a\": 1,}"));
        assertThrows(IllegalArgumentException.class, () -> JsonReader.read("[1, 2"));
        assertThrows(IllegalArgumentException.class, () -> JsonReader.read("{} trailing"));
        assertThrows(IllegalArgumentException.class, () -> JsonReader.read("\"unterminated"));
    }

    /** The writer prints whole doubles with a fraction; the reader returns integers as longs. */
    private static Object normalize(Object o) {
        return switch (o) {
            case Map<?, ?> m -> {
                Map<String, Object> out = new LinkedHashMap<>();
                m.forEach((k, v) -> out.put(String.valueOf(k), normalize(v)));
                yield out;
            }
            case List<?> l -> l.stream().map(JsonReaderTest::normalize).toList();
            case Integer i -> i.longValue();
            case null -> null;
            default -> o;
        };
    }
}
