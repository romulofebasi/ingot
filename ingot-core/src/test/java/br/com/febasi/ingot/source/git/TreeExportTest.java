package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-51: {@link TreeExport} writes exactly the files of one directory of a commit. */
class TreeExportTest {
    @TempDir
    Path tmp;

    private static List<String> files(Path dir) throws Exception {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).map(p -> dir.relativize(p).toString().replace('\\', '/')).sorted().toList();
        }
    }

    @Test
    void theDirectoryIsANameNeverAPathspec() throws Exception {
        GitFixture repo = GitFixture.create(tmp.resolve("repo"));
        repo.file(":lib/a.txt", "a");
        repo.file("lib/b.txt", "b");
        repo.file("other/c.txt", "c");
        String commit = repo.commit("three directories");
        Path into = Files.createDirectories(tmp.resolve("into"));
        // ":lib" is pathspec magic for "lib" unless pathspecs are literal.
        assertEquals(1, TreeExport.export(new GitRunner(), repo.directory(), commit, ":lib", into, "the test tree"));
        assertEquals(List.of(":lib/a.txt"), files(into));
        assertTrue(Files.readString(into.resolve(":lib/a.txt")).equals("a"));
    }
}
