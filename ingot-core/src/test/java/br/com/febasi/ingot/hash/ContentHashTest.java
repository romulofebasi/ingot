package br.com.febasi.ingot.hash;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContentHashTest {
    private static String sha(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void followsTheDocumentedFormula() throws Exception {
        // docs/lockfile.md: sha256 over "path NUL hex(sha256(content)) LF", sorted by path bytes.
        String expected = "sha256:" + sha("a.txt\0" + sha("A") + "\n" + "b/c.txt\0" + sha("C") + "\n");
        String actual = new ContentHash().add("b/c.txt", "C".getBytes(StandardCharsets.UTF_8))
                .add("a.txt", "A".getBytes(StandardCharsets.UTF_8)).value();
        assertEquals(expected, actual);
    }

    @Test
    void sortsByUtf8BytesNotByJavaChars() throws Exception {
        // U+00E9 encodes as 0xC3 0xA9, which sorts after 'z' (0x7A) as unsigned bytes.
        String expected = "sha256:" + sha("z\0" + sha("1") + "\n" + "é\0" + sha("2") + "\n");
        assertEquals(expected, new ContentHash().add("é", "2".getBytes(StandardCharsets.UTF_8))
                .add("z", "1".getBytes(StandardCharsets.UTF_8)).value());
    }

    @Test
    void directoryHashMatchesTheSameFilesAddedDirectly(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("src/main/java"));
        Files.writeString(dir.resolve("src/main/java/A.java"), "class A {}");
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"a\"\n");
        Files.createSymbolicLink(dir.resolve("link"), Path.of("ingot.toml"));
        String direct = new ContentHash()
                .add("ingot.toml", "[package]\nname = \"a\"\n".getBytes(StandardCharsets.UTF_8))
                .add("src/main/java/A.java", "class A {}".getBytes(StandardCharsets.UTF_8))
                .add("link", "ingot.toml".getBytes(StandardCharsets.UTF_8)).value();
        assertEquals(direct, ContentHash.ofDirectory(dir));
    }

    @Test
    void anyContentChangeChangesTheHash(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a"), "one");
        String before = ContentHash.ofDirectory(dir);
        Files.writeString(dir.resolve("a"), "two");
        assertNotEquals(before, ContentHash.ofDirectory(dir));
    }
}
