package br.com.febasi.ingot.bench.jmh;

import br.com.febasi.ingot.hash.ContentHash;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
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
 * The content hash of a source tree held in memory: {@code files} files of {@code fileBytes}
 * bytes each. Reading the files from git or disk is not included.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class ContentHashBenchmark {
    @Param({"10", "100", "1000"})
    public int files;

    @Param({"4096"})
    public int fileBytes;

    private final List<String> paths = new ArrayList<>();
    private final List<byte[]> contents = new ArrayList<>();

    @Setup
    public void setup() {
        Random random = new Random(24);
        for (int i = 0; i < files; i++) {
            // Reverse order, so value() has to sort.
            paths.add(String.format(Locale.ROOT, "src/main/java/p%02d/Type%04d.java", (files - i) % 37, files - i));
            byte[] b = new byte[fileBytes];
            random.nextBytes(b);
            contents.add(b);
        }
    }

    @Benchmark
    public String hash() {
        ContentHash h = new ContentHash();
        for (int i = 0; i < files; i++) {
            h.add(paths.get(i), contents.get(i));
        }
        return h.value();
    }
}
