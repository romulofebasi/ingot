package br.com.febasi.ingot.toml;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses the TOML subset Ingot manifests and lockfiles use (docs/manifest.md): tables,
 * arrays of tables, basic and literal strings, integers, booleans, arrays (which may span
 * lines), inline tables and comments.
 *
 * <p>Anything outside the subset is rejected with a message naming the construct, never
 * accepted with a different meaning. ADR-0005 explains why this is not a library.
 */
public final class TomlParser {
    private final String source;
    private final String text;
    private int pos;
    private int line = 1;
    private int column = 1;

    private TomlParser(String source, String text) {
        this.source = source;
        this.text = text;
    }

    /**
     * Parses {@code text}; {@code source} names it in error positions (usually a file name).
     *
     * @throws TomlException on the first error
     */
    public static TomlTable parse(String source, String text) {
        return new TomlParser(source, text).document();
    }

    private TomlTable document() {
        TomlTable root = new TomlTable(here());
        TomlTable current = root;
        while (true) {
            skipBlankLinesAndComments();
            if (atEnd()) {
                return root;
            }
            if (peek() == '[') {
                current = header(root);
            } else {
                keyValue(current);
            }
            endOfLine();
        }
    }

    private TomlTable header(TomlTable root) {
        Position at = here();
        advance();
        boolean arrayOfTables = !atEnd() && peek() == '[';
        if (arrayOfTables) {
            advance();
        }
        skipSpaces();
        String name = key();
        skipSpaces();
        if (!atEnd() && peek() == '.') {
            throw error("dotted table names are not supported; use a single name such as [dependencies]");
        }
        expect(']');
        if (arrayOfTables) {
            expect(']');
        }
        TomlTable table = new TomlTable(at);
        TomlTable.Entry existing = root.entry(name);
        if (arrayOfTables) {
            if (existing == null) {
                List<Object> list = new ArrayList<>();
                list.add(table);
                root.put(name, list, at, at);
            } else if (existing.value() instanceof List<?> l && isTableArray(l)) {
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) l;
                list.add(table);
            } else {
                throw new TomlException(at, "[[" + name + "]] conflicts with the key defined at " + existing.keyPosition());
            }
        } else {
            if (existing != null) {
                throw new TomlException(at, "table [" + name + "] is already defined at " + existing.keyPosition());
            }
            root.put(name, table, at, at);
        }
        return table;
    }

    private static boolean isTableArray(List<?> list) {
        return !list.isEmpty() && list.getFirst() instanceof TomlTable;
    }

    private void keyValue(TomlTable table) {
        Position keyAt = here();
        String key = key();
        skipSpaces();
        if (!atEnd() && peek() == '.') {
            throw error("dotted keys are not supported; quote the key if it contains dots, for example \"" + key + ".x\"");
        }
        expect('=');
        skipSpaces();
        Position valueAt = here();
        Object value = value();
        TomlTable.Entry existing = table.entry(key);
        if (existing != null) {
            throw new TomlException(keyAt, "duplicate key \"" + key + "\" (first defined at " + existing.keyPosition() + ")");
        }
        table.put(key, value, keyAt, valueAt);
    }

    private String key() {
        if (atEnd()) {
            throw error("expected a key");
        }
        char c = peek();
        if (c == '"') {
            return basicString();
        }
        if (c == '\'') {
            return literalString();
        }
        int start = pos;
        while (!atEnd() && isBareKeyChar(peek())) {
            advance();
        }
        if (start == pos) {
            throw error("expected a key, found " + describe(c));
        }
        return text.substring(start, pos);
    }

    private static boolean isBareKeyChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private Object value() {
        if (atEnd()) {
            throw error("expected a value");
        }
        char c = peek();
        return switch (c) {
            case '"' -> {
                if (text.startsWith("\"\"\"", pos)) {
                    throw error("multi-line strings are not supported");
                }
                yield basicString();
            }
            case '\'' -> {
                if (text.startsWith("'''", pos)) {
                    throw error("multi-line strings are not supported");
                }
                yield literalString();
            }
            case '[' -> array();
            case '{' -> inlineTable();
            case 't', 'f' -> bool();
            default -> {
                if (c == '+' || c == '-' || (c >= '0' && c <= '9')) {
                    yield integer();
                }
                throw error("expected a value, found " + describe(c));
            }
        };
    }

    private Boolean bool() {
        if (text.startsWith("true", pos) && !bareContinues(pos + 4)) {
            advanceBy(4);
            return Boolean.TRUE;
        }
        if (text.startsWith("false", pos) && !bareContinues(pos + 5)) {
            advanceBy(5);
            return Boolean.FALSE;
        }
        throw error("expected a value, found " + describe(peek()) + " (strings must be quoted)");
    }

    private boolean bareContinues(int index) {
        return index < text.length() && isBareKeyChar(text.charAt(index));
    }

    private Long integer() {
        Position at = here();
        int start = pos;
        if (peek() == '+' || peek() == '-') {
            advance();
        }
        while (!atEnd() && (Character.isDigit(peek()) || peek() == '_')) {
            advance();
        }
        if (!atEnd() && (peek() == '.' || peek() == ':' || peek() == 'e' || peek() == 'E' || peek() == '-')) {
            throw new TomlException(at, "floats, dates and unquoted versions are not supported; quote it: \""
                    + text.substring(start, scanToDelimiter()) + "\"");
        }
        String digits = text.substring(start, pos).replace("_", "");
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            throw new TomlException(at, "invalid integer " + text.substring(start, pos));
        }
    }

    private int scanToDelimiter() {
        int i = pos;
        while (i < text.length() && " \t\r\n,]}#".indexOf(text.charAt(i)) < 0) {
            i++;
        }
        return i;
    }

    private List<Object> array() {
        Position at = here();
        expect('[');
        List<Object> items = new ArrayList<>();
        while (true) {
            skipWhitespaceAndComments();
            if (atEnd()) {
                throw new TomlException(at, "array is not closed");
            }
            if (peek() == ']') {
                advance();
                return items;
            }
            items.add(value());
            skipWhitespaceAndComments();
            if (!atEnd() && peek() == ',') {
                advance();
            } else if (!atEnd() && peek() != ']') {
                throw error("expected ',' or ']' in array, found " + describe(peek()));
            }
        }
    }

    private TomlTable inlineTable() {
        TomlTable table = new TomlTable(here());
        expect('{');
        skipSpaces();
        if (!atEnd() && peek() == '}') {
            advance();
            return table;
        }
        while (true) {
            skipSpaces();
            if (atEnd() || peek() == '\n' || peek() == '\r') {
                throw error("inline tables must be closed on the same line");
            }
            keyValue(table);
            skipSpaces();
            if (atEnd() || peek() == '\n' || peek() == '\r') {
                throw error("inline tables must be closed on the same line");
            }
            char c = peek();
            advance();
            if (c == '}') {
                return table;
            }
            if (c != ',') {
                throw new TomlException(new Position(source, line, column - 1),
                        "expected ',' or '}' in inline table, found " + describe(c));
            }
        }
    }

    private String basicString() {
        Position at = here();
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (atEnd() || peek() == '\n') {
                throw new TomlException(at, "string is not closed");
            }
            char c = peek();
            advance();
            if (c == '"') {
                return sb.toString();
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (atEnd()) {
                throw new TomlException(at, "string is not closed");
            }
            char e = peek();
            advance();
            switch (e) {
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'u' -> sb.appendCodePoint(unicode(4));
                case 'U' -> sb.appendCodePoint(unicode(8));
                default -> throw new TomlException(new Position(source, line, column - 2), "invalid escape \\" + e);
            }
        }
    }

    private int unicode(int digits) {
        Position at = here();
        if (pos + digits > text.length()) {
            throw new TomlException(at, "incomplete unicode escape");
        }
        String hex = text.substring(pos, pos + digits);
        try {
            int cp = Integer.parseInt(hex, 16);
            if (!Character.isValidCodePoint(cp)) {
                throw new TomlException(at, "invalid unicode escape " + hex);
            }
            advanceBy(digits);
            return cp;
        } catch (NumberFormatException e) {
            throw new TomlException(at, "invalid unicode escape " + hex);
        }
    }

    private String literalString() {
        Position at = here();
        expect('\'');
        int start = pos;
        while (!atEnd() && peek() != '\'' && peek() != '\n') {
            advance();
        }
        if (atEnd() || peek() != '\'') {
            throw new TomlException(at, "string is not closed");
        }
        String s = text.substring(start, pos);
        advance();
        return s;
    }

    private void endOfLine() {
        skipSpaces();
        if (atEnd()) {
            return;
        }
        char c = peek();
        if (c == '#') {
            skipComment();
            return;
        }
        if (c == '\r' && pos + 1 < text.length() && text.charAt(pos + 1) == '\n') {
            advance();
            advance();
            return;
        }
        if (c == '\n') {
            advance();
            return;
        }
        throw error("expected the end of the line, found " + describe(c));
    }

    private void skipBlankLinesAndComments() {
        skipWhitespaceAndComments();
    }

    private void skipWhitespaceAndComments() {
        while (!atEnd()) {
            char c = peek();
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                advance();
            } else if (c == '#') {
                skipComment();
            } else {
                return;
            }
        }
    }

    private void skipComment() {
        while (!atEnd() && peek() != '\n') {
            advance();
        }
    }

    private void skipSpaces() {
        while (!atEnd() && (peek() == ' ' || peek() == '\t')) {
            advance();
        }
    }

    private void expect(char c) {
        if (atEnd()) {
            throw error("expected '" + c + "', found the end of the file");
        }
        if (peek() != c) {
            throw error("expected '" + c + "', found " + describe(peek()));
        }
        advance();
    }

    private static String describe(char c) {
        return switch (c) {
            case '\n' -> "the end of the line";
            case '\r' -> "a carriage return";
            case '\t' -> "a tab";
            default -> "'" + c + "'";
        };
    }

    private TomlException error(String message) {
        return new TomlException(here(), message);
    }

    private Position here() {
        return new Position(source, line, column);
    }

    private boolean atEnd() {
        return pos >= text.length();
    }

    private char peek() {
        return text.charAt(pos);
    }

    private void advance() {
        if (text.charAt(pos) == '\n') {
            line++;
            column = 1;
        } else {
            column++;
        }
        pos++;
    }

    private void advanceBy(int n) {
        for (int i = 0; i < n; i++) {
            advance();
        }
    }
}
