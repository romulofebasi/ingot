package br.com.febasi.ingot.intellij.cli;

import br.com.febasi.ingot.intellij.cli.Json.JsonException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Typed reads of parsed JSON. A field of the wrong type fails with its name, so a document
 * that does not match its schema is reported instead of half shown. Absent optional fields
 * read as {@code null} or empty, since every contract adds fields within a version.
 */
final class Fields {
    private Fields() {}

    static String string(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (v == null || v instanceof String) {
            return (String) v;
        }
        throw new JsonException("\"" + key + "\" is not a string");
    }

    static String required(Map<String, Object> o, String key) {
        String v = string(o, key);
        if (v == null) {
            throw new JsonException("\"" + key + "\" is missing");
        }
        return v;
    }

    static boolean bool(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (v == null) {
            return false;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        throw new JsonException("\"" + key + "\" is not a boolean");
    }

    static Integer integer(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Long l && l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
            return l.intValue();
        }
        throw new JsonException("\"" + key + "\" is not an integer");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new JsonException("\"" + key + "\" is not an object");
    }

    static List<Object> list(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (v == null) {
            return List.of();
        }
        if (v instanceof List<?> l) {
            return Collections.unmodifiableList(new ArrayList<Object>(l));
        }
        throw new JsonException("\"" + key + "\" is not an array");
    }

    static List<String> strings(Map<String, Object> o, String key) {
        List<String> out = new ArrayList<>();
        for (Object item : list(o, key)) {
            if (!(item instanceof String s)) {
                throw new JsonException("\"" + key + "\" holds a value that is not a string");
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> objects(Map<String, Object> o, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list(o, key)) {
            if (!(item instanceof Map<?, ?> m)) {
                throw new JsonException("\"" + key + "\" holds a value that is not an object");
            }
            out.add((Map<String, Object>) m);
        }
        return List.copyOf(out);
    }

    /** Requires {@code schema} to name exactly {@code expected}; a consumer refuses any other value. */
    static void schema(Map<String, Object> o, String expected) {
        String actual = string(o, "schema");
        if (!expected.equals(actual)) {
            throw new JsonException("expected schema " + expected + ", found " + (actual == null ? "none" : actual));
        }
    }
}
