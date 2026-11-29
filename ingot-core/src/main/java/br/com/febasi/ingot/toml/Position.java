package br.com.febasi.ingot.toml;

/** A 1-based line and column in a named source, formatted as {@code source:line:column}. */
public record Position(String source, int line, int column) {
    @Override
    public String toString() {
        return source + ":" + line + ":" + column;
    }
}
