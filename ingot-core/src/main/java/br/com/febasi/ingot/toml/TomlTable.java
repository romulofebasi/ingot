package br.com.febasi.ingot.toml;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A TOML table that remembers where each key and value appeared, so semantic errors found
 * after parsing (an unknown key, a wrong type) can still point at a line and column.
 *
 * <p>Values are {@link String}, {@link Long}, {@link Boolean}, {@link List} of values, or
 * {@link TomlTable}. An array of tables is a {@code List<TomlTable>}.
 */
public final class TomlTable {
    /** A value with the position of its key and of the value itself. */
    public record Entry(Object value, Position keyPosition, Position valuePosition) {}

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Position position;

    TomlTable(Position position) {
        this.position = position;
    }

    /** Where the table starts: its header, the opening brace, or the top of the file. */
    public Position position() {
        return position;
    }

    public Set<String> keys() {
        return Collections.unmodifiableSet(entries.keySet());
    }

    public boolean has(String key) {
        return entries.containsKey(key);
    }

    public Entry entry(String key) {
        return entries.get(key);
    }

    public Object get(String key) {
        Entry e = entries.get(key);
        return e == null ? null : e.value();
    }

    void put(String key, Object value, Position keyPosition, Position valuePosition) {
        entries.put(key, new Entry(value, keyPosition, valuePosition));
    }

    Map<String, Entry> entries() {
        return entries;
    }
}
