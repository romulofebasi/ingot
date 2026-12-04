package br.com.febasi.ingot.cli.adopt;

import java.util.ArrayList;
import java.util.List;

/** A unified diff of two texts, line by line with three lines of context, as {@code diff -u} and {@code git diff} print it. */
final class UnifiedDiff {
    private static final int CONTEXT = 3;

    private record Op(char kind, String line, int a, int b) {}

    private UnifiedDiff() {}

    /**
     * The diff from {@code before} to {@code after} of the file {@code name}; {@code before} is
     * {@code null} for a new file. Empty when the texts are equal.
     */
    static String of(String name, String before, String after) {
        List<String> a = before == null ? List.of() : lines(before);
        List<String> b = lines(after);
        List<Op> ops = ops(a, b);
        if (ops.stream().allMatch(o -> o.kind() == ' ')) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("--- ").append(before == null ? "/dev/null" : "a/" + name).append('\n');
        sb.append("+++ b/").append(name).append('\n');
        int i = 0;
        while (i < ops.size()) {
            if (ops.get(i).kind() == ' ') {
                i++;
                continue;
            }
            int start = Math.max(0, i - CONTEXT);
            int end = i;
            // Extend the hunk while the next change is within twice the context.
            while (true) {
                while (end < ops.size() && ops.get(end).kind() != ' ') {
                    end++;
                }
                int next = end;
                while (next < ops.size() && ops.get(next).kind() == ' ') {
                    next++;
                }
                if (next < ops.size() && next - end <= 2 * CONTEXT) {
                    end = next;
                } else {
                    end = Math.min(ops.size(), end + CONTEXT);
                    break;
                }
            }
            int aStart = ops.get(start).a();
            int bStart = ops.get(start).b();
            int aCount = 0;
            int bCount = 0;
            StringBuilder body = new StringBuilder();
            for (int k = start; k < end; k++) {
                Op o = ops.get(k);
                body.append(o.kind()).append(o.line()).append('\n');
                if (o.kind() != '+') {
                    aCount++;
                }
                if (o.kind() != '-') {
                    bCount++;
                }
            }
            sb.append("@@ -").append(range(aStart, aCount)).append(" +").append(range(bStart, bCount)).append(" @@\n").append(body);
            i = end;
        }
        return sb.toString();
    }

    private static String range(int start, int count) {
        // Lines count from 1; an empty range names the line before it.
        return (count == 0 ? start : start + 1) + (count == 1 ? "" : "," + count);
    }

    private static List<String> lines(String text) {
        return text.lines().toList();
    }

    /** The edit script of a longest common subsequence: kept, removed and added lines with their positions. */
    private static List<Op> ops(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<Op> ops = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < n || j < m) {
            if (i < n && j < m && a.get(i).equals(b.get(j))) {
                ops.add(new Op(' ', a.get(i), i, j));
                i++;
                j++;
            } else if (i < n && (j == m || lcs[i + 1][j] >= lcs[i][j + 1])) {
                ops.add(new Op('-', a.get(i), i, j));
                i++;
            } else {
                ops.add(new Op('+', b.get(j), i, j));
                j++;
            }
        }
        return ops;
    }
}
