package br.com.febasi.ingot.bench.scenario;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Summary statistics of repeated measurements. */
final class Stats {
    private Stats() {}

    /** Median: the middle value, or the mean of the two middle values. */
    static double median(List<? extends Number> values) {
        List<Double> s = sorted(values);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    /** Nearest-rank percentile: the smallest value with at least {@code p} percent of samples at or below it. */
    static double percentile(List<? extends Number> values, double p) {
        List<Double> s = sorted(values);
        int rank = (int) Math.ceil(p / 100.0 * s.size());
        return s.get(Math.max(0, rank - 1));
    }

    /** {@code median, p95, min, max, mean} and the raw samples, or {@code null} without samples. */
    static Map<String, Object> summary(List<? extends Number> values, int decimals) {
        if (values.isEmpty()) {
            return null;
        }
        List<Double> s = sorted(values);
        double mean = s.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("median", round(median(s), decimals));
        out.put("p95", round(percentile(s, 95), decimals));
        out.put("min", round(s.getFirst(), decimals));
        out.put("max", round(s.getLast(), decimals));
        out.put("mean", round(mean, decimals));
        List<Object> samples = new ArrayList<>();
        for (Number v : values) {
            samples.add(round(v.doubleValue(), decimals));
        }
        out.put("samples", samples);
        return out;
    }

    private static Number round(double v, int decimals) {
        if (decimals == 0) {
            return Math.round(v);
        }
        double f = Math.pow(10, decimals);
        return Math.round(v * f) / f;
    }

    private static List<Double> sorted(List<? extends Number> values) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("no samples");
        }
        List<Double> s = new ArrayList<>();
        values.forEach(v -> s.add(v.doubleValue()));
        s.sort(null);
        return s;
    }
}
