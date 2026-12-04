package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** ING-66: the argument file of a forked JVM is written in the encoding the launcher reads it in. */
class ProcessesTest {
    @Test
    void aCharacterTheLauncherCannotReadIsRefusedNotReplaced() {
        Charset windows1252 = Charset.forName("windows-1252");
        assertArrayEquals(new byte[] {'J', 'o', 's', (byte) 0xe9}, Processes.argFileBytes("Jos\u00e9", windows1252),
                "an accented user name in the ANSI code page of a Western Windows");
        assertArrayEquals("Jos\u00e9".getBytes(StandardCharsets.UTF_8), Processes.argFileBytes("Jos\u00e9", StandardCharsets.UTF_8));
        IngotException e = assertThrows(IngotException.class, () -> Processes.argFileBytes("C:\\Users\\\u4e2d\u6587", windows1252));
        assertTrue(e.getMessage().contains("windows-1252"), e.getMessage());
    }
}
