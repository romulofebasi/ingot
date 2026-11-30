package br.com.febasi.ingot.bench.report;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A scenario results file ({@code ingot.bench/1}) reduced to what the reports need. */
record BenchFile(String commit, String timestamp, List<Result> results) {
    static final String SCHEMA = "ingot.bench/1";

    /** One cell of the scenario matrix. */
    record Cell(String scenario, long packages, long latencyMs) implements Comparable<Cell> {
        @Override
        public int compareTo(Cell o) {
            int c = Long.compare(packages, o.packages);
            if (c == 0) {
                c = Long.compare(latencyMs, o.latencyMs);
            }
            return c != 0 ? c : scenario.compareTo(o.scenario);
        }

        String label() {
            return String.format(Locale.ROOT, "%s, %d packages, %d ms", scenario, packages, latencyMs);
        }
    }

    /** The wall clock samples of one cell, in milliseconds. */
    record Result(Cell cell, List<Double> samples) {}

    static BenchFile read(Path file) throws IOException {
        Object doc;
        try {
            doc = JsonReader.read(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(file + ": " + e.getMessage(), e);
        }
        if (!(doc instanceof Map<?, ?> root) || !SCHEMA.equals(root.get("schema"))) {
            throw new IllegalArgumentException(file + " is not a " + SCHEMA + " results file");
        }
        Map<?, ?> env = root.get("environment") instanceof Map<?, ?> m ? m : Map.of();
        List<Result> results = new ArrayList<>();
        if (root.get("results") instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> r) || !(r.get("wallMs") instanceof Map<?, ?> wall)
                        || !(wall.get("samples") instanceof List<?> samples)) {
                    throw new IllegalArgumentException(file + ": a result without wallMs.samples");
                }
                Cell cell = new Cell(String.valueOf(r.get("scenario")), number(r.get("packages")), number(r.get("latencyMs")));
                results.add(new Result(cell, samples.stream().map(v -> ((Number) v).doubleValue()).toList()));
            }
        }
        return new BenchFile(text(env.get("commit")), text(env.get("timestamp")), results);
    }

    private static long number(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        throw new IllegalArgumentException("expected a number, got " + o);
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }

    /** Median: the middle value, or the mean of the two middle values. */
    static double median(List<Double> values) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("no samples");
        }
        List<Double> s = new ArrayList<>(values);
        s.sort(null);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    /** Milliseconds as the scenario tables print them: {@code 87 ms} or {@code 1.23 s}. */
    static String millis(double ms) {
        return ms < 1000 ? String.format(Locale.ROOT, "%.0f ms", ms) : String.format(Locale.ROOT, "%.2f s", ms / 1000);
    }
}
