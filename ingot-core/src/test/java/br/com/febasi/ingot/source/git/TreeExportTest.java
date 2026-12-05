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
        repo.file("li[b]/a.txt", "a");
        repo.file("lib/b.txt", "b");
        repo.file("other/c.txt", "c");
        String commit = repo.commit("three directories");
        Path into = Files.createDirectories(tmp.resolve("into"));
        // "li[b]" is a glob that matches "lib" unless pathspecs are literal. A name with pathspec
        // magic (":lib") is a name Windows cannot hold, refused before git sees it (ING-65).
        assertEquals(1, TreeExport.export(new GitRunner(), repo.directory(), commit, "li[b]", into, "the test tree"));
        assertEquals(List.of("li[b]/a.txt"), files(into));
        assertTrue(Files.readString(into.resolve("li[b]/a.txt")).equals("a"));
    }
}
