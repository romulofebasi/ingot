package br.com.febasi.ingot.cli.adopt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text of the leaf elements of a {@code pom.xml}, by their path from the root
 * ({@code project/artifactId}), read by a small tokenizer rather than an XML parser: the values
 * {@code ingot init} reads are plain text, and anything with a property reference
 * ({@code ${...}}) is computed and reported as such. Comments and CDATA are skipped.
 */
final class Pom {
    private static final Pattern TAG = Pattern.compile("<(/?)([A-Za-z_][\\w.:-]*)[^>]*?(/?)>");
    private static final Pattern SKIPPED = Pattern.compile("(?s)<!--.*?-->|<!\\[CDATA\\[.*?]]>|<\\?.*?\\?>|<!DOCTYPE[^>]*>");

    private final Map<String, List<String>> values = new LinkedHashMap<>();

    Pom(String text) {
        String masked = SKIPPED.matcher(text).replaceAll(" ");
        Deque<String> path = new ArrayDeque<>();
        Matcher m = TAG.matcher(masked);
        int textStart = -1;
        boolean leaf = false;
        while (m.find()) {
            String name = m.group(2);
            if (!m.group(1).isEmpty()) {
                if (leaf && !path.isEmpty() && path.peekLast().equals(name)) {
                    values.computeIfAbsent(String.join("/", path), k -> new ArrayList<>())
                            .add(unescape(masked.substring(textStart, m.start()).strip()));
                }
                if (!path.isEmpty()) {
                    path.removeLast();
                }
                leaf = false;
            } else if (m.group(3).isEmpty()) {
                path.addLast(name);
                textStart = m.end();
                leaf = true;
            } else {
                leaf = false;
            }
        }
    }

    /** The first value at {@code path}, or {@code null}. */
    String get(String path) {
        List<String> v = values.get(path);
        return v == null || v.isEmpty() ? null : v.getFirst();
    }

    /** Every value at {@code path}, in document order. */
    List<String> all(String path) {
        return values.getOrDefault(path, List.of());
    }

    /** The first value at a path that ends with {@code suffix} under {@code prefix}, or {@code null}. */
    String find(String prefix, String suffix) {
        for (Map.Entry<String, List<String>> e : values.entrySet()) {
            if (e.getKey().startsWith(prefix) && e.getKey().endsWith(suffix) && !e.getValue().isEmpty()) {
                return e.getValue().getFirst();
            }
        }
        return null;
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }
}
