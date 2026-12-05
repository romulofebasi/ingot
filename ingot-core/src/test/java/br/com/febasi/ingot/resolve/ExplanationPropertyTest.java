package br.com.febasi.ingot.resolve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ING-48: on generated graphs, every selected version is explained by a chain that starts at
 * the root, whose links each require the version of the next requiring package, and that ends
 * in a requirement equal to the version the resolver selected and locked. No other
 * requirement on the package asks for more.
 */
class ExplanationPropertyTest {
    private static final int PACKAGES = 5;
    private static final List<String> VERSIONS = List.of("1.0.0", "1.1.0", "1.2.0");

    @TempDir
    Path tmp;

    private static String path(int i) {
        return "example.com/gen/p" + i;
    }

    private String url(int i) {
        return tmp.resolve("repos").resolve("p" + i).toUri().toString();
    }

    private String requirement(int i, String version) {
        return "\"" + path(i) + "\" = { version = \"" + version + "\", git = \"" + url(i) + "\" }";
    }

    @ParameterizedTest
    @ValueSource(longs = {3, 17, 29, 41})
    void everySelectedVersionHasAChainEndingInARequirementEqualToIt(long seed) throws IOException {
        Random random = new Random(seed);
        for (int i = PACKAGES - 1; i >= 0; i--) {
            GitFixture f = GitFixture.create(tmp.resolve("repos").resolve("p" + i));
            for (String v : VERSIONS) {
                List<String> lines = new ArrayList<>();
                for (int j = i + 1; j < PACKAGES; j++) {
                    if (random.nextInt(2) == 0) {
                        lines.add(requirement(j, VERSIONS.get(random.nextInt(VERSIONS.size()))));
                    }
                }
                f.manifest(GitFixture.packageManifest("p" + i, lines.toArray(String[]::new)));
                f.file("VERSION", v + "\n");
                f.commit("p" + i + " " + v);
                f.tag("v" + v);
            }
        }
        Path app = tmp.resolve("app");
        Files.createDirectories(app);
        StringBuilder root = new StringBuilder("[package]\nname = \"app\"\n\n[dependencies]\n");
        root.append(requirement(0, VERSIONS.get(random.nextInt(VERSIONS.size())))).append('\n');
        root.append(requirement(1 + random.nextInt(2), VERSIONS.get(random.nextInt(VERSIONS.size())))).append('\n');
        Files.writeString(app.resolve("ingot.toml"), root.toString());

        Workspace w = new Workspace(app, new GitSource(tmp.resolve("home"), new GitRunner(), x -> {}), Parallel.jobs(3));
        Lockfile lock = w.lock(false, true).lockfile();
        Explanation e = w.explain(false);
        assertFalse(lock.entries().isEmpty());
        for (LockEntry locked : lock.entries()) {
            String where = "seed " + seed + ", " + locked.path();
            Explanation.Why why = e.why(locked.path());
            assertEquals(Explanation.Status.SELECTED, why.status(), where);
            assertEquals(locked.version(), why.version(), where + ": the explanation selects what the resolver locked");
            List<Explanation.Requirement> chain = why.chain();
            assertFalse(chain.isEmpty(), where);
            assertEquals(Explanation.By.ROOT, chain.get(0).by(), where);
            assertEquals(why.decisive(), chain.get(chain.size() - 1), where);
            assertEquals(locked.path(), chain.get(chain.size() - 1).path(), where);
            assertEquals(locked.version(), chain.get(chain.size() - 1).requirement(), where + ": the chain ends in a requirement equal to it");
            assertEquals(Explanation.Effect.DECISIVE, chain.get(chain.size() - 1).effect(), where);
            for (int k = 1; k < chain.size(); k++) {
                assertEquals(chain.get(k - 1).path(), chain.get(k).from(), where + ": link " + k);
                assertEquals(chain.get(k - 1).requirement(), chain.get(k).fromVersion(), where + ": link " + k);
            }
            Version selected = Version.parse(locked.version());
            for (Explanation.Requirement other : why.others()) {
                assertTrue(Version.parse(other.requirement()).compareTo(selected) <= 0, where + ": " + other.describe());
                assertEquals(Explanation.Effect.SATISFIED, other.effect(), where);
            }
            Map<String, Object> notAbove = e.whyNot(locked.path(), selected, null).json();
            assertEquals("selected", notAbove.get("reason"), where);
        }
    }
}
