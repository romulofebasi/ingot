package br.com.febasi.ingot.toml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

class TomlParserTest {
    @Test
    void parsesTablesStringsIntegersBooleansArraysAndInlineTables() {
        TomlTable root = TomlParser.parse("t.toml", """
                #:schema https://example.invalid/schema.json
                top = 7

                [package]
                name = "money-java"   # trailing comment
                literal = 'C:\\path'
                escaped = "tab\\there \\u00e9"
                flag = true
                list = [
                  "a", # first
                  "b",
                ]

                [dependencies]
                "github.com/acme/x" = { version = "1.4.0", git = "file:///tmp/x" }
                """);
        assertEquals(7L, root.get("top"));
        TomlTable pkg = (TomlTable) root.get("package");
        assertEquals("money-java", pkg.get("name"));
        assertEquals("C:\\path", pkg.get("literal"));
        assertEquals("tab\there \u00e9", pkg.get("escaped"));
        assertEquals(Boolean.TRUE, pkg.get("flag"));
        assertEquals(List.of("a", "b"), pkg.get("list"));
        TomlTable dep = (TomlTable) ((TomlTable) root.get("dependencies")).get("github.com/acme/x");
        assertEquals("1.4.0", dep.get("version"));
        assertEquals("file:///tmp/x", dep.get("git"));
    }

    @Test
    void collectsArraysOfTablesInOrder() {
        TomlTable root = TomlParser.parse("t.toml", """
                [[package]]
                path = "a"

                [[package]]
                path = "b"
                """);
        List<?> list = (List<?>) root.get("package");
        assertEquals(2, list.size());
        assertEquals("b", ((TomlTable) list.get(1)).get("path"));
    }

    @Test
    void remembersValuePositions() {
        TomlTable root = TomlParser.parse("t.toml", "[package]\nname =   \"x\"\n");
        TomlTable pkg = (TomlTable) root.get("package");
        assertEquals(new Position("t.toml", 2, 10), pkg.entry("name").valuePosition());
        assertEquals(new Position("t.toml", 2, 1), pkg.entry("name").keyPosition());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
            unquoted version   | v = 1.4.0                 | t.toml:1:5: floats, dates and unquoted versions are not supported; quote it: "1.4.0"
            dotted key         | a.b = "x"                 | t.toml:1:2: dotted keys are not supported; quote the key if it contains dots, for example "a.x"
            duplicate key      | a = 1\\na = 2             | t.toml:2:1: duplicate key "a" (first defined at t.toml:1:1)
            unclosed string    | a = "x                    | t.toml:1:5: string is not closed
            multi-line string  | a = \"\"\"x\"\"\"         | t.toml:1:5: multi-line strings are not supported
            unclosed array     | a = [1, 2                 | t.toml:1:5: array is not closed
            bare word          | a = yes                   | t.toml:1:5: expected a value, found 'y'
            trailing garbage   | a = "x" "y"               | t.toml:1:9: expected the end of the line, found '"'
            inline across line | a = { b = 1,\\nc = 2 }    | t.toml:1:13: inline tables must be closed on the same line
            redefined table    | [p]\\n[p]                 | t.toml:2:1: table [p] is already defined at t.toml:1:1
            dotted header      | [a.b]                     | t.toml:1:3: dotted table names are not supported; use a single name such as [dependencies]
            bad escape         | a = "\\q"                 | t.toml:1:6: invalid escape \\q
            """)
    void reportsErrorsWithPosition(String name, String input, String message) {
        TomlException e = assertThrows(TomlException.class,
                () -> TomlParser.parse("t.toml", input.replace("\\n", "\n").replace("\\\\", "\\")));
        assertEquals(message.replace("\\\\", "\\"), e.getMessage());
    }

    @Test
    void acceptsCrlfLineEndings() {
        TomlTable root = TomlParser.parse("t.toml", "[package]\r\nname = \"x\"\r\n");
        assertTrue(((TomlTable) root.get("package")).has("name"));
    }
}
