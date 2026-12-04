package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** ING-66: what the CLI writes is UTF-8, except on a Windows console, which shows its own code page. */
class OutputCharsetTest {
    @Test
    void utf8EverywhereButAWindowsConsole() {
        assertEquals(StandardCharsets.UTF_8, Main.outputCharset(false, true, "ISO-8859-1"), "macOS and Linux terminals");
        assertEquals(StandardCharsets.UTF_8, Main.outputCharset(true, false, "windows-1252"), "a pipe or a file on Windows");
        assertEquals(Charset.forName("IBM437"), Main.outputCharset(true, true, "IBM437"), "a Windows console in code page 437");
        assertEquals(StandardCharsets.UTF_8, Main.outputCharset(true, true, "UTF-8"), "a Windows console after chcp 65001");
        assertEquals(StandardCharsets.UTF_8, Main.outputCharset(true, true, null));
        assertEquals(StandardCharsets.UTF_8, Main.outputCharset(true, true, "no-such-charset"));
    }
}
