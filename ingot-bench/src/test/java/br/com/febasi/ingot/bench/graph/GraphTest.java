package br.com.febasi.ingot.bench.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.resolve.Resolver;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphTest {
    private static final GraphSpec SMALL = new GraphSpec(9, 3, 2, 7);

    @Test
    void everyPackageIsReachableAndSomeHaveTwoParents() {
        Graph g = Graph.generate(SMALL);
        Resolution res = new Resolver(new MemorySource(g)).resolve(
                ManifestParser.parse("ingot.toml", g.manifest("app", g.rootDependencies())));
        assertEquals(9, res.packages().size());

        Map<Integer, Integer> parents = new HashMap<>();
        g.nodes().forEach(n -> n.dependencies().forEach(e -> parents.merge(e.target(), 1, Integer::sum)));
        assertTrue(parents.values().stream().anyMatch(c -> c > 1), "the graph should contain a diamond");
        assertEquals(3, g.nodes().stream().mapToInt(Graph.Node::layer).distinct().count());
    }

    @Test
    void theSameSeedGivesTheSameGraph() {
        Graph a = Graph.generate(SMALL);
        Graph b = Graph.generate(SMALL);
        for (int i = 0; i < a.repositoryCount(); i++) {
            assertEquals(a.manifest(i), b.manifest(i));
        }
    }

    @Test
    void gitRepositoriesResolveLikeTheMemorySource(@TempDir Path tmp) throws Exception {
        Path repos = Files.createDirectories(tmp.resolve("repos"));
        Graph g = Graph.generate(SMALL, repos.toUri().toString());
        new GitGraphWriter(new GitRunner()).write(g, repos);

        Path project = Files.createDirectories(tmp.resolve("app"));
        Files.writeString(project.resolve("ingot.toml"), g.manifest("app", g.rootDependencies()), StandardCharsets.UTF_8);
        Workspace ws = new Workspace(project, new GitSource(tmp.resolve("home"), new GitRunner(), w -> {}));
        Workspace.LockResult lock = ws.lock(false, true);

        Resolution memory = new Resolver(new MemorySource(g)).resolve(ws.manifest());
        assertEquals(versions(memory), versions(lock.resolution()));
        assertEquals(9, lock.lockfile().entries().size());
        Path first = lock.sources().get(Graph.path(0)).directory();
        try (Stream<Path> files = Files.walk(first)) {
            assertEquals(Graph.SOURCE_FILES + 1, files.filter(Files::isRegularFile).count());
        }
    }

    private static Map<String, String> versions(Resolution r) {
        Map<String, String> out = new TreeMap<>();
        for (ResolvedPackage p : r.packages()) {
            out.put(p.path(), p.version());
        }
        return out;
    }
}
