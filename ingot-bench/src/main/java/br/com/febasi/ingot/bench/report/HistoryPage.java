package br.com.febasi.ingot.bench.report;

import br.com.febasi.ingot.bench.report.BenchFile.Cell;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Builds the benchmark history from the recorded runs on the {@code bench-results} branch: a
 * self-contained HTML page with one inline SVG chart per scenario cell and per JMH benchmark
 * (no scripts, no external resources), and a Markdown summary of the latest change.
 *
 * <p>Layout read: {@code <runs>/<run>/scenarios.json} ({@code ingot.bench/1}, required),
 * {@code jmh.json} (JMH's JSON, optional) and {@code meta.json} (trigger and ref, optional).
 */
public final class HistoryPage {
    private static final String USAGE = "Usage: HistoryPage --runs <dir> --html <file> --markdown <file>\n";

    /** One recorded run. */
    record Run(String dir, BenchFile scenarios, Map<String, Double> jmh, Map<String, String> jmhUnits, String trigger, String ref) {
        String shortCommit() {
            String c = scenarios.commit();
            return c.length() > 7 ? c.substring(0, 7) : c;
        }

        String date() {
            String t = scenarios.timestamp();
            return t.length() >= 10 ? t.substring(0, 10) : t;
        }
    }

    /** One point of a chart: the run index and its value. */
    private record Point(int run, double value) {}

    private HistoryPage() {}

    public static void main(String[] args) {
        System.exit(run(Arrays.asList(args), System.err));
    }

    public static int run(List<String> args, PrintStream err) {
        Map<String, String> o = new LinkedHashMap<>();
        for (int i = 0; i + 1 < args.size(); i += 2) {
            o.put(args.get(i), args.get(i + 1));
        }
        if (args.size() % 2 != 0 || !o.keySet().equals(java.util.Set.of("--runs", "--html", "--markdown"))) {
            err.print(USAGE);
            return 2;
        }
        try {
            List<Run> runs = load(Path.of(o.get("--runs")));
            if (runs.isEmpty()) {
                err.println("history: no runs under " + o.get("--runs"));
                return 2;
            }
            Files.writeString(Path.of(o.get("--html")), html(runs), StandardCharsets.UTF_8);
            Files.writeString(Path.of(o.get("--markdown")), markdown(runs), StandardCharsets.UTF_8);
            return 0;
        } catch (IOException | IllegalArgumentException e) {
            err.println("history: " + e.getMessage());
            return 2;
        }
    }

    /** Every run directory with a scenarios.json, oldest first by its recorded timestamp. */
    static List<Run> load(Path dir) throws IOException {
        List<Run> runs = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            for (Path d : s.filter(p -> Files.isRegularFile(p.resolve("scenarios.json"))).toList()) {
                BenchFile scenarios = BenchFile.read(d.resolve("scenarios.json"));
                Map<String, Double> jmh = new TreeMap<>();
                Map<String, String> units = new TreeMap<>();
                readJmh(d.resolve("jmh.json"), jmh, units);
                Map<?, ?> meta = Map.of();
                if (Files.isRegularFile(d.resolve("meta.json"))
                        && JsonReader.read(Files.readString(d.resolve("meta.json"), StandardCharsets.UTF_8)) instanceof Map<?, ?> m) {
                    meta = m;
                }
                runs.add(new Run(d.getFileName().toString(), scenarios, jmh, units, text(meta.get("trigger")), text(meta.get("ref"))));
            }
        }
        runs.sort(Comparator.comparing((Run r) -> r.scenarios().timestamp()).thenComparing(Run::dir));
        return runs;
    }

    private static void readJmh(Path file, Map<String, Double> scores, Map<String, String> units) throws IOException {
        if (!Files.isRegularFile(file) || !(JsonReader.read(Files.readString(file, StandardCharsets.UTF_8)) instanceof List<?> list)) {
            return;
        }
        for (Object o : list) {
            if (o instanceof Map<?, ?> b && b.get("primaryMetric") instanceof Map<?, ?> metric
                    && metric.get("score") instanceof Number score) {
                String name = String.valueOf(b.get("benchmark"));
                name = name.substring(name.lastIndexOf('.', name.lastIndexOf('.') - 1) + 1);
                if (b.get("params") instanceof Map<?, ?> params && !params.isEmpty()) {
                    StringBuilder sb = new StringBuilder(name).append(" (");
                    new TreeMap<>(params).forEach((k, v) -> sb.append(k).append('=').append(v).append(", "));
                    name = sb.substring(0, sb.length() - 2) + ")";
                }
                scores.put(name, score.doubleValue());
                units.put(name, text(metric.get("scoreUnit")));
            }
        }
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }

    /** Median wall clock per scenario cell, per run index. */
    private static Map<Cell, List<Point>> scenarioSeries(List<Run> runs) {
        Map<Cell, List<Point>> series = new TreeMap<>();
        for (int i = 0; i < runs.size(); i++) {
            for (BenchFile.Result r : runs.get(i).scenarios().results()) {
                series.computeIfAbsent(r.cell(), c -> new ArrayList<>()).add(new Point(i, BenchFile.median(r.samples())));
            }
        }
        return series;
    }

    private static Map<String, List<Point>> jmhSeries(List<Run> runs) {
        Map<String, List<Point>> series = new TreeMap<>();
        for (int i = 0; i < runs.size(); i++) {
            int run = i;
            runs.get(i).jmh().forEach((k, v) -> series.computeIfAbsent(k, x -> new ArrayList<>()).add(new Point(run, v)));
        }
        return series;
    }

    private static String unit(List<Run> runs, String benchmark) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            String u = runs.get(i).jmhUnits().get(benchmark);
            if (u != null) {
                return u;
            }
        }
        return "";
    }

    static String markdown(List<Run> runs) {
        Run last = runs.getLast();
        StringBuilder sb = new StringBuilder();
        sb.append("# Ingot benchmark history\n\n");
        sb.append("Generated from ").append(runs.size()).append(" recorded runs under `runs/`; `index.html` has the charts. ")
                .append("Latest run: `").append(last.shortCommit()).append("` on ").append(last.date());
        if (!last.trigger().isEmpty()) {
            sb.append(" (").append(last.trigger()).append(last.ref().isEmpty() ? "" : ", " + last.ref()).append(')');
        }
        sb.append(". See docs/benchmarks.md on `main` for the method.\n\n");
        sb.append("## Scenarios (median wall clock)\n\n");
        sb.append("| Scenario | Packages | Latency | Latest | Previous | Change | Runs |\n");
        sb.append("| :-- | --: | --: | --: | --: | --: | --: |\n");
        scenarioSeries(runs).forEach((cell, points) -> sb.append(String.format(Locale.ROOT, "| %s | %d | %d ms | %s |%n",
                cell.scenario(), cell.packages(), cell.latencyMs(), latestRow(points, BenchFile::millis))));
        Map<String, List<Point>> jmh = jmhSeries(runs);
        if (!jmh.isEmpty()) {
            sb.append("\n## Microbenchmarks (JMH score)\n\n");
            sb.append("| Benchmark | Latest | Previous | Change | Runs |\n");
            sb.append("| :-- | --: | --: | --: | --: |\n");
            jmh.forEach((name, points) -> {
                String unit = unit(runs, name);
                sb.append("| ").append(name).append(" | ")
                        .append(latestRow(points, v -> String.format(Locale.ROOT, "%.3f %s", v, unit))).append(" |\n");
            });
        }
        return sb.toString();
    }

    private static String latestRow(List<Point> points, java.util.function.DoubleFunction<String> format) {
        double latest = points.getLast().value();
        String previous = "n/a";
        String change = "n/a";
        if (points.size() > 1) {
            double p = points.get(points.size() - 2).value();
            previous = format.apply(p);
            change = String.format(Locale.ROOT, "%+.1f%%", (latest - p) / p * 100).replace("-0.0%", "+0.0%");
        }
        return format.apply(latest) + " | " + previous + " | " + change + " | " + points.size();
    }

    static String html(List<Run> runs) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                <!doctype html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Ingot benchmark history</title>
                <style>
                :root { --bg: #ffffff; --fg: #1d1f23; --muted: #626872; --grid: #e3e5e8; --line: #2463c9; --card: #f6f7f9; }
                @media (prefers-color-scheme: dark) {
                  :root { --bg: #15171a; --fg: #e6e8eb; --muted: #9aa1ab; --grid: #2c3036; --line: #6ea2f5; --card: #1d2024; }
                }
                body { margin: 0; padding: 24px 16px 48px; background: var(--bg); color: var(--fg);
                  font: 14px/1.5 system-ui, -apple-system, "Segoe UI", sans-serif; }
                main { max-width: 1120px; margin: 0 auto; }
                h1 { font-size: 22px; margin: 0 0 4px; }
                h2 { font-size: 17px; margin: 32px 0 12px; }
                p { color: var(--muted); margin: 0 0 8px; }
                .grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(260px, 1fr)); gap: 12px; }
                figure { margin: 0; padding: 10px 12px 6px; background: var(--card); border-radius: 8px; }
                figcaption { font-weight: 600; font-size: 13px; }
                figcaption span { font-weight: 400; color: var(--muted); }
                svg { display: block; width: 100%; height: auto; }
                svg text { fill: var(--muted); font-size: 10px; }
                svg .grid-line { stroke: var(--grid); stroke-width: 1; }
                svg .series { fill: none; stroke: var(--line); stroke-width: 2; }
                svg circle { fill: var(--line); }
                .table-wrap { overflow-x: auto; }
                table { border-collapse: collapse; font-size: 13px; }
                th, td { text-align: left; padding: 4px 12px 4px 0; border-bottom: 1px solid var(--grid); white-space: nowrap; }
                code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                </style>
                </head>
                <body>
                <main>
                <h1>Ingot benchmark history</h1>
                """);
        sb.append("<p>").append(runs.size()).append(" recorded runs from ").append(esc(runs.getFirst().date())).append(" to ")
                .append(esc(runs.getLast().date()))
                .append(". Median wall clock per run; hover a point for its commit. The method is in docs/benchmarks.md.</p>\n");
        sb.append("<h2>Scenarios</h2>\n<div class=\"grid\">\n");
        scenarioSeries(runs).forEach((cell, points) -> sb.append(chart(cell.scenario(),
                cell.packages() + " packages, " + cell.latencyMs() + " ms", points, runs, BenchFile::millis)));
        sb.append("</div>\n");
        Map<String, List<Point>> jmh = jmhSeries(runs);
        if (!jmh.isEmpty()) {
            sb.append("<h2>Microbenchmarks</h2>\n<div class=\"grid\">\n");
            jmh.forEach((name, points) -> {
                String unit = unit(runs, name);
                sb.append(chart(name, unit, points, runs, v -> String.format(Locale.ROOT, "%.3f %s", v, unit)));
            });
            sb.append("</div>\n");
        }
        sb.append("<h2>Runs</h2>\n<div class=\"table-wrap\"><table>\n<tr><th>Date</th><th>Commit</th><th>Trigger</th><th>Ref</th></tr>\n");
        for (Run r : runs) {
            sb.append("<tr><td>").append(esc(r.scenarios().timestamp())).append("</td><td><code>").append(esc(r.shortCommit()))
                    .append("</code></td><td>").append(esc(r.trigger())).append("</td><td>").append(esc(r.ref())).append("</td></tr>\n");
        }
        sb.append("</table></div>\n</main>\n</body>\n</html>\n");
        return sb.toString();
    }

    private static String chart(String title, String subtitle, List<Point> points, List<Run> runs,
            java.util.function.DoubleFunction<String> format) {
        final double w = 300;
        final double h = 120;
        final double left = 4;
        final double right = 4;
        final double top = 14;
        final double bottom = 18;
        double min = points.stream().mapToDouble(Point::value).min().orElseThrow();
        double max = points.stream().mapToDouble(Point::value).max().orElseThrow();
        // Pad the range so a flat series sits in the middle and small changes stay visible.
        double pad = Math.max((max - min) * 0.15, Math.abs(max) * 0.05);
        double lo = Math.max(0, min - pad);
        double hi = max + pad;
        int first = points.getFirst().run();
        int last = points.getLast().run();
        StringBuilder poly = new StringBuilder();
        StringBuilder dots = new StringBuilder();
        for (Point p : points) {
            double x = last == first ? left + (w - left - right) / 2 : left + (p.run() - first) * (w - left - right) / (last - first);
            double y = top + (hi - p.value()) / (hi - lo) * (h - top - bottom);
            poly.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, y));
            Run r = runs.get(p.run());
            dots.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"2.5\"><title>%s %s: %s</title></circle>", x, y,
                    esc(r.date()), esc(r.shortCommit()), esc(format.apply(p.value()))));
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<figure><figcaption>").append(esc(title)).append(" <span>").append(esc(subtitle)).append("</span></figcaption>\n");
        sb.append(String.format(Locale.ROOT, "<svg viewBox=\"0 0 %.0f %.0f\" role=\"img\" aria-label=\"%s, %s\">", w, h, esc(title),
                esc(subtitle)));
        sb.append(String.format(Locale.ROOT, "<line class=\"grid-line\" x1=\"0\" y1=\"%.1f\" x2=\"%.0f\" y2=\"%.1f\"/>", top, w, top));
        sb.append(String.format(Locale.ROOT, "<line class=\"grid-line\" x1=\"0\" y1=\"%.1f\" x2=\"%.0f\" y2=\"%.1f\"/>", h - bottom, w,
                h - bottom));
        sb.append(String.format(Locale.ROOT, "<text x=\"0\" y=\"10\">%s</text>", esc(format.apply(hi))));
        sb.append(String.format(Locale.ROOT, "<text x=\"0\" y=\"%.0f\">%s</text>", h - bottom + 12, esc(format.apply(lo))));
        sb.append(String.format(Locale.ROOT, "<text x=\"%.0f\" y=\"%.0f\" text-anchor=\"end\">latest %s</text>", w, h - bottom + 12,
                esc(format.apply(points.getLast().value()))));
        sb.append("<polyline class=\"series\" points=\"").append(poly.toString().strip()).append("\"/>");
        sb.append(dots).append("</svg></figure>\n");
        return sb.toString();
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
