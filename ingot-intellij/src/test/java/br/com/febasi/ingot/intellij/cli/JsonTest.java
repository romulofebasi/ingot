package br.com.febasi.ingot.intellij.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class JsonTest {
    @Test
    public void readsEveryKindOfValue() {
        Map<String, Object> o = Json.parseObject("{\"s\": \"a\\\"b\\u00e9\\n\", \"i\": -42, \"d\": 1.5e2, \"t\": true, \"n\": null, \"l\": [1, {}, []]}");
        assertEquals("a\"bé\n", o.get("s"));
        assertEquals(-42L, o.get("i"));
        assertEquals(150.0, o.get("d"));
        assertEquals(Boolean.TRUE, o.get("t"));
        assertTrue(o.containsKey("n"));
        assertNull(o.get("n"));
        assertEquals(List.of(1L, Map.of(), List.of()), o.get("l"));
    }

    @Test
    public void keepsKeysInDocumentOrder() {
        assertEquals(List.of("z", "a", "m"), List.copyOf(Json.parseObject("{\"z\":1,\"a\":2,\"m\":3}").keySet()));
    }

    @Test
    public void refusesWhatIsNotOneJsonValue() {
        for (String bad : List.of("", "{", "{\"a\" 1}", "[1,]", "{\"a\":1} x", "nul", "\"\u0001\"", "{'a':1}", "01x")) {
            assertThrows(bad, Json.JsonException.class, () -> Json.parse(bad));
        }
        assertThrows(Json.JsonException.class, () -> Json.parseObject("[1]"));
    }

    @Test
    public void refusesDeepNestingInsteadOfOverflowingTheStack() {
        String deep = "[".repeat(Json.MAX_DEPTH + 1) + "]".repeat(Json.MAX_DEPTH + 1);
        assertThrows(Json.JsonException.class, () -> Json.parse(deep));
        String fine = "[".repeat(Json.MAX_DEPTH) + "]".repeat(Json.MAX_DEPTH);
        Json.parse(fine);
    }

    @Test
    public void writtenJsonReadsBackTheSame() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", "quote \" backslash \\ tab \t control \u0002");
        m.put("n", 7L);
        m.put("none", null);
        m.put("list", List.of(true, "x"));
        assertEquals(m, Json.parse(Json.write(m)));
    }
}
