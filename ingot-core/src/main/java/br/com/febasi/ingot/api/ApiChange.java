package br.com.febasi.ingot.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One entry of an API diff.
 *
 * @param rule the rule that classifies it, which gives its level
 * @param type the binary name of the type it concerns ({@code com.acme.Outer$Inner})
 * @param member the field ({@code NAME}), method ({@code greet(java.lang.String)}) or constructor
 *     ({@code <init>(int)}) it concerns, or {@code null} for the type itself
 * @param detail what changed, for a person: {@code public -> protected}
 */
public record ApiChange(ApiRule rule, String type, String member, String detail) {
    public Bump level() {
        return rule.level();
    }

    /** {@code type} or {@code type#member}. */
    public String subject() {
        return member == null ? type : type + "#" + member;
    }

    /** One line: {@code major  method-removed  com.acme.Greeter#greet(java.lang.String): returned java.lang.String}. */
    public String text() {
        return String.format(java.util.Locale.ROOT, "%-5s  %-26s  %s%s", level().id(), rule.id(), subject(),
                detail == null || detail.isEmpty() ? "" : ": " + detail);
    }

    /** The entry of {@code ingot.api-diff/1} (schemas/ingot.api-diff-1.schema.json). */
    public Map<String, Object> json() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("level", level().id());
        m.put("rule", rule.id());
        m.put("breaks", rule.breaks());
        m.put("type", type);
        m.put("member", member);
        m.put("detail", detail);
        return m;
    }
}
