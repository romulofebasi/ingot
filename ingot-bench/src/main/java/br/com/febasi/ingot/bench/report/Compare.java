package br.com.febasi.ingot.bench.report;

import br.com.febasi.ingot.bench.report.BenchFile.Cell;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The pull request benchmark gate (ADR-0011 rule 3, docs/benchmarks.md). Pools the wall clock
 * samples of every base round and every head round, takes the median of each side, and flags
 * a gated cell as a regression only when the head median is more than {@code threshold}
 * percent <em>and</em> more than {@code minDelta} milliseconds above the base median.
 *
 * <p>Exit status: {@value #PASS} pass, {@value #REGRESSION} regression, {@value #ERROR}
 * usage or input error.
 */
public final class Compare {
    public static final int PASS = 0;
    public static final int REGRESSION = 1;
    public static final int ERROR = 2;

    static final List<String> DEFAULT_SCENARIOS = List.of("warm", "no-op");
    static final double DEFAULT_THRESHOLD_PCT = 10;
    static final double DEFAULT_MIN_DELTA_MS = 25;

    private static final String USAGE = """
            Usage: Compare --base <scenarios.json> [--base ...] --head <scenarios.json> [--head ...] [options]

            Options:
              --scenarios <list>     Gated scenarios (default warm,no-op)
              --threshold-pct <n>    Fail when the head median is more than n percent slower (default 10)
              --min-delta-ms <n>     ... and more than n ms slower (default 25)
              --report <file>        Also write the Markdown report to this file
            """;

    /** The outcome for one cell. */
    enum Verdict {
        REGRESSION("regression"), IMPROVEMENT("improvement"), WITHIN_NOISE("within noise");

        final String text;

        Verdict(String text) {
            this.text = text;
        }
    }

    record Row(Cell cell, List<Double> base, List<Double> head, Verdict verdict) {
        double baseMedian() {
            return BenchFile.median(base);
        }

        double headMedian() {
            return BenchFile.median(head);
        }
    }

    private Compare() {}

    public static void main(String[] args) {
        System.exit(run(Arrays.asList(args), System.out, System.err));
    }

    /** Runs the comparison and returns the exit status; the report goes to {@code out}. */
    public static int run(List<String> args, PrintStream out, PrintStream err) {
        List<Path> base = new ArrayList<>();
        List<Path> head = new ArrayList<>();
        List<String> scenarios = DEFAULT_SCENARIOS;
        double threshold = DEFAULT_THRESHOLD_PCT;
        double minDelta = DEFAULT_MIN_DELTA_MS;
        Path report = null;
        try {
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (i + 1 >= args.size()) {
                    throw new IllegalArgumentException("missing value for " + a);
                }
                String v = args.get(++i);
                switch (a) {
                    case "--base" -> base.add(Path.of(v));
                    case "--head" -> head.add(Path.of(v));
                    case "--scenarios" -> scenarios = Arrays.stream(v.split(",")).map(String::strip).toList();
                    case "--threshold-pct" -> threshold = nonNegative(v, a);
                    case "--min-delta-ms" -> minDelta = nonNegative(v, a);
                    case "--report" -> report = Path.of(v);
                    default -> throw new IllegalArgumentException("unknown option " + a);
                }
            }
            if (base.isEmpty() || head.isEmpty()) {
                throw new IllegalArgumentException("at least one --base and one --head file are required");
            }
        } catch (IllegalArgumentException e) {
            err.println("compare: " + e.getMessage());
            err.print(USAGE);
            return ERROR;
        }
        try {
            List<Row> rows = compare(pool(base), pool(head), scenarios, threshold, minDelta);
            String md = markdown(rows, base.size(), head.size(), threshold, minDelta);
            out.print(md);
            if (report != null) {
                Files.writeString(report, md, StandardCharsets.UTF_8);
            }
            return rows.stream().anyMatch(r -> r.verdict() == Verdict.REGRESSION) ? REGRESSION : PASS;
        } catch (IllegalArgumentException | IOException e) {
            err.println("compare: " + e.getMessage());
            return ERROR;
        }
    }

    /** Every sample of every file, per cell. */
    static Map<Cell, List<Double>> pool(List<Path> files) throws IOException {
        Map<Cell, List<Double>> out = new TreeMap<>();
        for (Path f : files) {
            for (BenchFile.Result r : BenchFile.read(f).results()) {
                out.computeIfAbsent(r.cell(), c -> new ArrayList<>()).addAll(r.samples());
            }
        }
        return out;
    }

    static List<Row> compare(Map<Cell, List<Double>> base, Map<Cell, List<Double>> head, List<String> scenarios, double threshold,
            double minDelta) {
        TreeSet<Cell> gated = new TreeSet<>();
        base.keySet().stream().filter(c -> scenarios.contains(c.scenario())).forEach(gated::add);
        head.keySet().stream().filter(c -> scenarios.contains(c.scenario())).forEach(gated::add);
        if (gated.isEmpty()) {
            throw new IllegalArgumentException("no results for the gated scenarios " + String.join(", ", scenarios));
        }
        List<Row> rows = new ArrayList<>();
        for (Cell c : gated) {
            List<Double> b = base.get(c);
            List<Double> h = head.get(c);
            if (b == null || b.isEmpty() || h == null || h.isEmpty()) {
                throw new IllegalArgumentException("gated cell " + c.label() + " is missing from the " + (b == null ? "base" : "head")
                        + " results");
            }
            rows.add(new Row(c, b, h, verdict(BenchFile.median(b), BenchFile.median(h), threshold, minDelta)));
        }
        return rows;
    }

    /**
     * A change counts only when it is larger than both limits. Products instead of a ratio keep
     * the boundary exact: 220 against 200 is exactly 10% and is not a regression.
     */
    static Verdict verdict(double base, double head, double thresholdPct, double minDeltaMs) {
        if (head * 100 > base * (100 + thresholdPct) && head - base > minDeltaMs) {
            return Verdict.REGRESSION;
        }
        if (base * 100 > head * (100 + thresholdPct) && base - head > minDeltaMs) {
            return Verdict.IMPROVEMENT;
        }
        return Verdict.WITHIN_NOISE;
    }

    static String markdown(List<Row> rows, int baseRounds, int headRounds, double threshold, double minDelta) {
        boolean failed = rows.stream().anyMatch(r -> r.verdict() == Verdict.REGRESSION);
        StringBuilder sb = new StringBuilder();
        sb.append("### Benchmark gate: ").append(failed ? "regression" : "pass").append("\n\n");
        sb.append(String.format(Locale.ROOT,
                "Medians of every run of %d base and %d head rounds. A cell fails when the head is more than %s%% and more than %s ms "
                        + "slower than the base (ADR-0011).%n%n",
                baseRounds, headRounds, number(threshold), number(minDelta)));
        sb.append("| Scenario | Packages | Latency | Base runs | Base median | Head runs | Head median | Delta | Change | Verdict |\n");
        sb.append("| :-- | --: | --: | --: | --: | --: | --: | --: | --: | :-- |\n");
        for (Row r : rows) {
            double b = r.baseMedian();
            double h = r.headMedian();
            sb.append(String.format(Locale.ROOT, "| %s | %d | %d ms | %d | %s ms | %d | %s ms | %s%s ms | %+.1f%% | %s |%n",
                    r.cell().scenario(), r.cell().packages(), r.cell().latencyMs(), r.base().size(), number(b), r.head().size(),
                    number(h), h >= b ? "+" : "-", number(Math.abs(h - b)), (h - b) / b * 100, r.verdict().text));
        }
        return sb.toString();
    }

    /** A number with at most one decimal and no trailing {@code .0}. */
    private static String number(double v) {
        String s = String.format(Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    private static double nonNegative(String v, String option) {
        double d;
        try {
            d = Double.parseDouble(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " expects a number, got " + v);
        }
        if (d < 0 || Double.isNaN(d)) {
            throw new IllegalArgumentException(option + " must not be negative");
        }
        return d;
    }
}
