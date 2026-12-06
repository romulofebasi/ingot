package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A job of a workflow, read as the template writes it: the job's {@code env}, and each step's
 * {@code env} and {@code run} script. Not a YAML parser; enough for these files.
 */
public record WorkflowSteps(Map<String, String> env, Map<String, Step> steps) {
    /** A step's {@code env} and {@code run} script. */
    public record Step(Map<String, String> env, String run) {}

    public static WorkflowSteps of(String workflow, String name) {
        List<String> lines = workflow.lines().toList();
        int start = lines.indexOf("  " + name + ":");
        assertTrue(start >= 0, "no job " + name);
        int end = start + 1;
        while (end < lines.size() && (lines.get(end).isEmpty() || lines.get(end).startsWith("   "))) {
            end++;
        }
        List<String> job = lines.subList(start + 1, end);
        Map<String, String> env = map(job, job.indexOf("    env:"), 6);
        Map<String, Step> steps = new LinkedHashMap<>();
        for (int i = 0; i < job.size(); i++) {
            if (!job.get(i).startsWith("      - name: ")) {
                continue;
            }
            String stepName = job.get(i).substring("      - name: ".length());
            int j = i + 1;
            while (j < job.size() && job.get(j).startsWith("        ")) {
                j++;
            }
            List<String> body = job.subList(i + 1, j);
            int run = body.indexOf("        run: |");
            StringBuilder script = new StringBuilder();
            if (run >= 0) {
                for (String l : body.subList(run + 1, body.size())) {
                    if (!l.startsWith("          ")) {
                        break;
                    }
                    script.append(l.substring(10)).append('\n');
                }
            } else {
                body.stream().filter(l -> l.startsWith("        run: ")).findFirst()
                        .ifPresent(l -> script.append(l.substring("        run: ".length())).append('\n'));
            }
            steps.put(stepName, new Step(map(body, body.indexOf("        env:"), 10), script.toString()));
        }
        return new WorkflowSteps(env, steps);
    }

    private static Map<String, String> map(List<String> lines, int at, int indent) {
        Map<String, String> m = new LinkedHashMap<>();
        if (at < 0) {
            return m;
        }
        String prefix = " ".repeat(indent);
        for (String l : lines.subList(at + 1, lines.size())) {
            if (!l.startsWith(prefix) || l.charAt(indent) == ' ') {
                break;
            }
            if (l.strip().startsWith("#")) {
                continue;
            }
            int colon = l.indexOf(": ");
            String value = l.substring(colon + 2).strip();
            if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
                value = value.substring(1, value.length() - 1).replace("''", "'");
            }
            m.put(l.substring(indent, colon), value);
        }
        return m;
    }
}
