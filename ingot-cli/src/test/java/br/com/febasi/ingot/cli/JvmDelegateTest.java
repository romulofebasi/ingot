package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-16: how a binary without ingot-build (the native image) finds the JVM jars it hands standalone commands to. */
class JvmDelegateTest {
    @TempDir
    Path tmp;

    @Test
    void theJarsAreInLibNextToTheBinaryOrInAnInstalledLibIngot() throws Exception {
        Path archive = tmp.resolve("ingot-0.7.0-macos-arm64");
        Files.createDirectories(archive.resolve("lib"));
        assertEquals(Optional.empty(), JvmDelegate.lib(archive), "a lib/ without ingot-build is not Ingot's");
        Files.writeString(archive.resolve("lib/ingot-build-0.7.0.jar"), "");
        assertEquals(Optional.of(archive.resolve("lib")), JvmDelegate.lib(archive));

        Path prefix = tmp.resolve("prefix");
        Files.createDirectories(prefix.resolve("bin"));
        Files.createDirectories(prefix.resolve("lib/ingot"));
        Files.writeString(prefix.resolve("lib/ingot/ingot-build-0.7.0.jar"), "");
        assertEquals(Optional.of(prefix.resolve("lib/ingot")), JvmDelegate.lib(prefix.resolve("bin")));
    }

    @Test
    void withoutTheJarsTheErrorSaysWhereTheyAreExpected() {
        IngotException e = assertThrows(IngotException.class, () -> new JvmDelegate(Map.of()).run(tmp, List.of("build")));
        assertTrue(e.getMessage().contains("lib/ or ../lib/ingot"), e.getMessage());
    }

    @Test
    void aDelegatedJvmNeverDelegatesAgain() {
        IngotException e = assertThrows(IngotException.class,
                () -> new JvmDelegate(Map.of(Main.DELEGATED, "1")).run(tmp, List.of("build")));
        assertTrue(e.getMessage().contains("needs ingot-build"), e.getMessage());
    }
}
