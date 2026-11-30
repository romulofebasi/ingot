package br.com.febasi.ingot.bench.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The cache size the scenarios report counts a hard-linked store entry and its tree file once (ING-31). */
class DiskUsageTest {
    @TempDir
    Path tmp;

    @Test
    void countsEachInodeOnce() throws Exception {
        Files.createDirectories(tmp.resolve("home/store/sha256/ab"));
        Path entry = Files.writeString(tmp.resolve("home/store/sha256/ab/cd"), "x".repeat(100));
        Files.createDirectories(tmp.resolve("home/src/p@1.0.0-abc"));
        Files.createLink(tmp.resolve("home/src/p@1.0.0-abc/A.java"), entry);
        Files.writeString(tmp.resolve("home/src/p@1.0.0-abc/B.java"), "y".repeat(10));
        assertEquals(110, ScenarioRunner.diskUsage(tmp.resolve("home")));
    }
}
