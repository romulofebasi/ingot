package br.com.febasi.ingot.bench.jmh;

import br.com.febasi.ingot.bench.graph.Graph;
import br.com.febasi.ingot.bench.graph.GraphSpec;
import br.com.febasi.ingot.bench.graph.MemorySource;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.Resolver;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Minimal version selection over the scenario graphs (depth 5, fan-out 3) with an in-memory
 * source: the algorithm alone, without git or parsing.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class ResolveBenchmark {
    @Param({"10", "100", "500"})
    public int packages;

    private Resolver resolver;
    private Manifest root;

    @Setup
    public void setup() {
        Graph g = Graph.generate(GraphSpec.of(packages));
        resolver = new Resolver(new MemorySource(g));
        root = ManifestParser.parse("ingot.toml", g.manifest("bench-app", g.rootDependencies()));
    }

    @Benchmark
    public Resolution resolve() {
        return resolver.resolve(root);
    }
}
