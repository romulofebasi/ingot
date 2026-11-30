package br.com.febasi.ingot.bench.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.json.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Builds the history page from a directory laid out like the bench-results branch. */
class HistoryPageTest {
    @TempDir
    Path tmp;

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void chartsEveryCellAndTabulatesTheLatestChange() throws IOException {
        Path runs = tmp.resolve("runs");
        // Directory names sort the other way round on purpose: order comes from the timestamp.
        run(runs.resolve("b-older"), "1111111aaaa", "2026-12-01T05:00:00Z", 100, 1000);
        run(runs.resolve("a-newer"), "2222222bbbb", "2026-12-02T05:00:00Z", 110, 900);

        assertEquals(0, page(runs));

        String html = Files.readString(tmp.resolve("index.html"));
        assertEquals(3, count(html, "<svg"), "one chart per scenario cell plus one per JMH benchmark");
        assertTrue(html.indexOf("1111111") < html.indexOf("2222222"), "runs are in time order");
        assertFalse(html.contains("<script src"), "the page is self-contained");
        assertFalse(html.contains("<link"), "the page is self-contained");

        String md = Files.readString(tmp.resolve("README.md"));
        assertTrue(md.contains("| no-op | 10 | 0 ms | 110 ms | 100 ms | +10.0% | 2 |"), md);
        assertTrue(md.contains("| warm | 10 | 0 ms | 900 ms | 1.00 s | -10.0% | 2 |"), md);
        assertTrue(md.contains("2222222"), md);
    }

    @Test
    void aSingleRunHasNoChangeYet() throws IOException {
        Path runs = tmp.resolve("runs");
        run(runs.resolve("only"), "3333333cccc", "2026-12-01T05:00:00Z", 100, 1000);

        assertEquals(0, page(runs));

        String md = Files.readString(tmp.resolve("README.md"));
        assertTrue(md.contains("| no-op | 10 | 0 ms | 100 ms | n/a | n/a | 1 |"), md);
    }

    @Test
    void textFromResultFilesIsEscaped() throws IOException {
        Path runs = tmp.resolve("runs");
        run(runs.resolve("x"), "<b>evil</b>", "2026-12-01T05:00:00Z", 100, 1000);

        assertEquals(0, page(runs));

        String html = Files.readString(tmp.resolve("index.html"));
        assertFalse(html.contains("<b>evil"), html);
        assertTrue(html.contains("&lt;b&gt;evil"), html);
    }

    @Test
    void anEmptyHistoryIsAnError() throws IOException {
        Path runs = Files.createDirectories(tmp.resolve("runs"));

        assertEquals(2, page(runs));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("no runs"));
    }

    private int page(Path runs) {
        return HistoryPage.run(List.of("--runs", runs.toString(), "--html", tmp.resolve("index.html").toString(), "--markdown",
                tmp.resolve("README.md").toString()), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private static int count(String s, String needle) {
        Matcher m = Pattern.compile(Pattern.quote(needle)).matcher(s);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** One recorded run: scenarios.json with no-op and warm medians, jmh.json and meta.json. */
    private static void run(Path dir, String commit, String timestamp, double noOp, double warm) throws IOException {
        Files.createDirectories(dir);
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("commit", commit);
        env.put("timestamp", timestamp);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.bench/1");
        doc.put("environment", env);
        doc.put("results", List.of(result("no-op", noOp), result("warm", warm)));
        Files.writeString(dir.resolve("scenarios.json"), Json.write(doc));

        Map<String, Object> metric = new LinkedHashMap<>();
        metric.put("score", noOp / 1000);
        metric.put("scoreUnit", "us/op");
        Map<String, Object> jmh = new LinkedHashMap<>();
        jmh.put("benchmark", "br.com.febasi.ingot.bench.jmh.ResolveBenchmark.resolve");
        jmh.put("params", Map.of("packages", "10"));
        jmh.put("primaryMetric", metric);
        Files.writeString(dir.resolve("jmh.json"), Json.write(List.of(jmh)));

        Files.writeString(dir.resolve("meta.json"), Json.write(Map.of("trigger", "schedule", "ref", "main")));
    }

    private static Map<String, Object> result(String scenario, double median) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("scenario", scenario);
        r.put("packages", 10);
        r.put("latencyMs", 0);
        r.put("runs", 3);
        r.put("wallMs", Map.of("median", median, "p95", median, "samples", List.of(median, median, median)));
        return r;
    }
}
