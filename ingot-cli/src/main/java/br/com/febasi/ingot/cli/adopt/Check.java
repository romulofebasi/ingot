package br.com.febasi.ingot.cli.adopt;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One result of {@code ingot doctor} (ING-68, ADR-0029): what was checked, how it went, why, and
 * what to do about it.
 *
 * @param id a stable name for tools, such as {@code git} or {@code jdk}
 * @param status {@code ok}, {@code warn} or {@code fail}
 * @param summary what was found, in one line
 * @param fix what to do, or {@code null} when nothing needs doing
 */
public record Check(String id, Status status, String summary, String fix) {
    /** How a check went. Only {@link #FAIL} makes {@code ingot doctor} exit with 1. */
    public enum Status {
        OK, WARN, FAIL;

        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    static Check ok(String id, String summary) {
        return new Check(id, Status.OK, summary, null);
    }

    static Check warn(String id, String summary, String fix) {
        return new Check(id, Status.WARN, summary, fix);
    }

    static Check fail(String id, String summary, String fix) {
        return new Check(id, Status.FAIL, summary, fix);
    }

    Map<String, Object> json() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("status", status.word());
        m.put("summary", summary);
        m.put("fix", fix);
        return m;
    }
}
