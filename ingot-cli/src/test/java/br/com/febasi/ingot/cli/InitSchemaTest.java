package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import br.com.febasi.ingot.testing.ManifestSchema;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The manifest written by {@code ingot init} points editors at the published schema and validates against it. */
class InitSchemaTest {
    @TempDir
    Path tmp;

    private String init() throws Exception {
        Path dir = tmp.resolve("Payments Service");
        Files.createDirectories(dir);
        PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        int code = new Main(sink, sink, Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir).run(new String[] {"init", "--yes"});
        assertEquals(0, code);
        return Files.readString(dir.resolve("ingot.toml"));
    }

    @Test
    void initOutputValidatesAgainstTheSchema() throws Exception {
        assertEquals(List.of(), ManifestSchema.validate(init()));
    }

    @Test
    void firstLineIsTheSchemaDirectiveForThePublishedSchemaId() throws Exception {
        assertEquals("#:schema " + ManifestSchema.id(), init().lines().findFirst().orElseThrow());
    }
}
