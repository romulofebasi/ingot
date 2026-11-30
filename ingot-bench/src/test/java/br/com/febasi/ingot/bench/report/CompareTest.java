package br.com.febasi.ingot.bench.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.json.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the comparison the pull request gate runs, on result files shaped like ingot-bench output. */
class CompareTest {
    @TempDir
    Path tmp;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void recordedQuickRunsOfTheSameCommitPass() throws IOException {
        Path base = resource("base-quick.json");
        Path head = resource("head-quick.json");

        assertEquals(Compare.PASS, run("--base", base, "--head", head));
        assertTrue(stdout().contains("| no-op | 10 | 0 ms |"), stdout());
        assertTrue(stdout().contains("| warm | 10 | 0 ms |"), stdout());
    }

    @Test
    void aRegressionAboveBothLimitsFails() throws IOException {
        Path base = bench("base", cell("warm", 1000, 1010, 990), cell("no-op", 100, 101, 99));
        Path head = bench("head", cell("warm", 1150, 1160, 1140), cell("no-op", 100, 101, 99));

        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head));
        assertTrue(stdout().contains("regression"), stdout());
    }

    @Test
    void aRelativeSlowdownSmallerThanTheMinimumDeltaPasses() throws IOException {
        // 15% slower, but only 15 ms: the jitter of one JVM start on a shared runner.
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head = bench("head", cell("warm", 1000, 1000, 1000), cell("no-op", 115, 116, 114));

        assertEquals(Compare.PASS, run("--base", base, "--head", head, "--min-delta-ms", "20"));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head, "--min-delta-ms", "10"));
    }

    @Test
    void anAbsoluteSlowdownBelowTheThresholdPasses() throws IOException {
        // 80 ms slower is above the minimum delta, but only 8% of a 1 s scenario.
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head = bench("head", cell("warm", 1080, 1080, 1080), cell("no-op", 100, 100, 100));

        assertEquals(Compare.PASS, run("--base", base, "--head", head, "--threshold-pct", "10"));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head, "--threshold-pct", "5"));
    }

    @Test
    void exactlyTheThresholdIsNotARegression() throws IOException {
        // ADR-0011 fails "more than 10% slower": 1100 against 1000 is exactly 10% (and 100 ms).
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head = bench("head", cell("warm", 1100, 1100, 1100), cell("no-op", 100, 100, 100));
        Path slower = bench("slower", cell("warm", 1100.1, 1100.1, 1100.1), cell("no-op", 100, 100, 100));

        assertEquals(Compare.PASS, run("--base", base, "--head", head, "--threshold-pct", "10", "--min-delta-ms", "25"));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", slower, "--threshold-pct", "10", "--min-delta-ms", "25"));
    }

    @Test
    void exactlyTheMinimumDeltaIsNotARegression() throws IOException {
        // 125 against 100 is 25% (above the threshold) and exactly the 25 ms minimum delta.
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head = bench("head", cell("warm", 1000, 1000, 1000), cell("no-op", 125, 125, 125));
        Path slower = bench("slower", cell("warm", 1000, 1000, 1000), cell("no-op", 125.1, 125.1, 125.1));

        assertEquals(Compare.PASS, run("--base", base, "--head", head, "--threshold-pct", "10", "--min-delta-ms", "25"));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", slower, "--threshold-pct", "10", "--min-delta-ms", "25"));
    }

    @Test
    void theDefaultsAreTenPercentAndTwentyFiveMilliseconds() throws IOException {
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path atLimits = bench("limits", cell("warm", 1100, 1100, 1100), cell("no-op", 125, 125, 125));
        Path beyond = bench("beyond", cell("warm", 1100.1, 1100.1, 1100.1), cell("no-op", 100, 100, 100));

        assertEquals(Compare.PASS, run("--base", base, "--head", atLimits));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", beyond));
    }

    @Test
    void aFasterHeadIsReportedAsAnImprovementAndPasses() throws IOException {
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head = bench("head", cell("warm", 500, 500, 500), cell("no-op", 100, 100, 100));

        assertEquals(Compare.PASS, run("--base", base, "--head", head));
        assertTrue(stdout().contains("| -500 ms | -50.0% | improvement |"), stdout());
    }

    @Test
    void theMedianIgnoresOutlierRuns() throws IOException {
        // Two runs hit a noisy neighbour; the mean would be 250 ms, the median is 100.5 ms.
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head1 = bench("head1", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 101, 500));
        Path head2 = bench("head2", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 600));

        assertEquals(Compare.PASS, run("--base", base, "--head", head1, "--head", head2));
    }

    @Test
    void theMedianIsTakenOverEveryRoundOfASide() throws IOException {
        // Round one alone is 30% slower; pooled with round two, the median is back at 100 ms.
        Path base = bench("base", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100));
        Path head1 = bench("head1", cell("warm", 1000, 1000, 1000), cell("no-op", 130, 130, 130));
        Path head2 = bench("head2", cell("warm", 1000, 1000, 1000), cell("no-op", 100, 100, 100, 100));

        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head1));
        assertEquals(Compare.PASS, run("--base", base, "--head", head1, "--head", head2));
    }

    @Test
    void theMedianOfAnEvenCountIsTheMeanOfTheMiddleTwo() throws IOException {
        // Middle values 100 and 140: median 120, 20% and 20 ms above 100. Taking either middle
        // value alone would give 100 (pass) or 140 (fail by 40 ms); only 120 sits exactly at 20 ms.
        Path base = bench("base", cell("warm", 1000, 1000), cell("no-op", 100, 100));
        Path head = bench("head", cell("warm", 1000, 1000), cell("no-op", 90, 100, 140, 150));

        assertEquals(Compare.PASS, run("--base", base, "--head", head, "--min-delta-ms", "20"));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head, "--min-delta-ms", "19.9"));
    }

    @Test
    void scenariosOutsideTheGateNeverFailIt() throws IOException {
        Path base = bench("base", cell("warm", 1000), cell("no-op", 100), cell("cold", 1500));
        Path head = bench("head", cell("warm", 1000), cell("no-op", 100), cell("cold", 4500));

        assertEquals(Compare.PASS, run("--base", base, "--head", head));
        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head, "--scenarios", "cold"));
    }

    @Test
    void aGatedCellMissingFromTheHeadIsAnError() throws IOException {
        Path base = bench("base", cell("warm", 1000), cell("no-op", 100));
        Path head = bench("head", cell("warm", 1000));

        assertEquals(Compare.ERROR, run("--base", base, "--head", head));
        assertTrue(stderr().contains("no-op"), stderr());
    }

    @Test
    void aFileWithAnotherSchemaIsAnError() throws IOException {
        Path base = bench("base", cell("warm", 1000), cell("no-op", 100));
        Path other = Files.writeString(tmp.resolve("other.json"), "{\"schema\": \"ingot.model/1\"}");

        assertEquals(Compare.ERROR, run("--base", base, "--head", other));
        assertTrue(stderr().contains("ingot.bench/1"), stderr());
    }

    @Test
    void theReportIsWrittenWhenAsked() throws IOException {
        Path base = bench("base", cell("warm", 990, 1000, 1010), cell("no-op", 100));
        Path head = bench("head", cell("warm", 1500, 1490, 1510), cell("no-op", 100));
        Path report = tmp.resolve("report.md");

        assertEquals(Compare.REGRESSION, run("--base", base, "--head", head, "--report", report));
        String md = Files.readString(report);
        assertTrue(md.contains("| warm | 10 | 0 ms | 3 | 1000 ms | 3 | 1500 ms | +500 ms | +50.0% | regression |"), md);
    }

    private int run(Object... args) {
        List<String> list = new ArrayList<>();
        for (Object a : args) {
            list.add(a.toString());
        }
        out.reset();
        err.reset();
        return Compare.run(list, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String stdout() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private Path resource(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/report/" + name)) {
            Path p = tmp.resolve(name);
            Files.write(p, in.readAllBytes());
            return p;
        }
    }

    /** One result cell of 10 packages at 0 ms with the given wall clock samples. */
    static Map<String, Object> cell(String scenario, double... samples) {
        List<Object> list = new ArrayList<>();
        for (double s : samples) {
            list.add(s);
        }
        Map<String, Object> wall = new LinkedHashMap<>();
        wall.put("samples", list);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("scenario", scenario);
        r.put("packages", 10);
        r.put("latencyMs", 0);
        r.put("runs", samples.length);
        r.put("wallMs", wall);
        return r;
    }

    private Path bench(String name, Object... cells) throws IOException {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.bench/1");
        doc.put("environment", Map.of("commit", name));
        doc.put("results", List.of(cells));
        return Files.writeString(tmp.resolve(name + ".json"), Json.write(doc));
    }
}
