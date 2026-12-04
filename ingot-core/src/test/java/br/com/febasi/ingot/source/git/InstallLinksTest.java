package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-45: a tree imported from a cache directory holds regular files only, so a cache entry
 * never stands for a tree with a symbolic link. The content hash cannot tell a link from a
 * file holding its target text, so without this a crafted entry could bless a tree whose link
 * was never checked.
 */
class InstallLinksTest {
    @TempDir
    Path tmp;

    private PackageRef ref;
    private String commit;
    private GitSource source;
    private Materialized tree;

    @BeforeEach
    void treeWithALink() throws Exception {
        GitFixture lib = GitFixture.create(tmp.resolve("lib"));
        lib.manifest(GitFixture.packageManifest("lib"));
        lib.file("shared/data.txt", "inside\n");
        Files.createDirectories(lib.directory().resolve("docs"));
        Files.createSymbolicLink(lib.directory().resolve("docs/data.txt"), Path.of("../shared/data.txt"));
        commit = lib.commit("lib");
        ref = new PackageRef("example.com/acme/lib", lib.url());
        source = new GitSource(tmp.resolve("home"), new GitRunner(), w -> {});
        tree = source.materialize(ref, "1.0.0", commit);
    }

    /** What a cache entry for the same hash holds: regular files, the link as a file with its target text. */
    private Map<String, byte[]> craftedEntry() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(tree.directory())) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                String rel = tree.directory().relativize(p).toString().replace('\\', '/');
                if (Files.isSymbolicLink(p)) {
                    files.put(rel, Files.readSymbolicLink(p).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                } else if (Files.isRegularFile(p)) {
                    files.put(rel, Files.readAllBytes(p));
                }
            }
        }
        return files;
    }

    @Test
    void aCacheEntryCannotStandForATreeWithALink() throws Exception {
        Files.walk(tmp.resolve("home/verified")).filter(Files::isRegularFile).forEach(p -> p.toFile().delete());
        IngotException e = assertThrows(IngotException.class,
                () -> source.install(ref, "1.0.0", commit, tree.hash(), craftedEntry()));
        assertTrue(e.getMessage().contains("hold the symbolic link docs/data.txt"), e.getMessage());
        assertEquals(Optional.empty(), source.verifiedTree(ref, "1.0.0", commit, tree.hash()), "nothing was recorded");
    }

    @Test
    void anImportedRecordIsNotTrustedForATreeWithALink() throws Exception {
        new TreeRecords(tmp.resolve("home")).write(ref, commit, tree.hash(), tree.directory(),
                Files.readAllBytes(tree.directory().resolve("ingot.toml")), true);
        assertEquals(Optional.empty(), new TreeRecords(tmp.resolve("home")).read(ref, commit, tree.hash(), tree.directory(), false));
    }
}
