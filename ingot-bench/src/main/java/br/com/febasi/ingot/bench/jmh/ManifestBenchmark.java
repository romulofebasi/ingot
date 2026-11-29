package br.com.febasi.ingot.bench.jmh;

import br.com.febasi.ingot.bench.graph.Graph;
import br.com.febasi.ingot.bench.graph.GraphSpec;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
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
 * TOML and manifest parsing of a root manifest with {@code dependencies} entries, each an
 * inline table with a version and a git URL, as the scenario graphs use.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class ManifestBenchmark {
    @Param({"5", "50", "500"})
    public int dependencies;

    private String text;

    @Setup
    public void setup() {
        Graph g = Graph.generate(new GraphSpec(dependencies, 1, 1, GraphSpec.DEFAULT_SEED));
        text = g.manifest("bench-app", g.rootDependencies());
    }

    @Benchmark
    public TomlTable toml() {
        return TomlParser.parse("ingot.toml", text);
    }

    @Benchmark
    public Manifest manifest() {
        return ManifestParser.parse("ingot.toml", text);
    }
}
