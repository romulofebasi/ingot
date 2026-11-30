package br.com.febasi.ingot.bundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-14 security review: swapping a bundle in never loses the previous one. */
class BundleReplaceTest {
    @TempDir
    Path tmp;

    @Test
    void whenTheNewTreeCannotBeMovedInThePreviousOneIsRestored() throws Exception {
        Path dest = tmp.resolve("project/vendor/ingot");
        Files.createDirectories(dest);
        Files.writeString(dest.resolve("ingot.provenance"), "previous\n");
        Path scratch = tmp.resolve("project/.ingot/tmp");
        Files.createDirectories(scratch);

        assertThrows(IOException.class, () -> Bundle.replace(scratch.resolve("vanished"), dest, scratch));

        assertEquals("previous\n", Files.readString(dest.resolve("ingot.provenance")));
        try (Stream<Path> s = Files.list(scratch)) {
            assertEquals(List.of(), s.toList(), "no copy of the previous tree is left behind");
        }
    }
}
