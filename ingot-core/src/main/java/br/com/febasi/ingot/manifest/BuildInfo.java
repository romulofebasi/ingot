package br.com.febasi.ingot.manifest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The {@code [build]} table (ADR-0020): the annotation processors a package's sources need, in
 * processor path order, and the options passed to them as {@code -Akey=value}.
 *
 * @param processors the declared processors, in declaration order
 * @param options processor options, sorted by key
 */
public record BuildInfo(List<AnnotationProcessor> processors, SortedMap<String, String> options) {
    /** A manifest without {@code [build]}. */
    public static final BuildInfo EMPTY = new BuildInfo(List.of(), new TreeMap<>());

    public BuildInfo {
        processors = List.copyOf(processors);
        options = Collections.unmodifiableSortedMap(new TreeMap<>(options));
    }

    public BuildInfo(List<AnnotationProcessor> processors, Map<String, String> options) {
        this(processors, new TreeMap<>(options));
    }

    /** {@code key=value} for each option, sorted by key; {@code javac} receives each after {@code -A}. */
    public List<String> optionArguments() {
        List<String> out = new ArrayList<>();
        options.forEach((k, v) -> out.add(k + "=" + v));
        return out;
    }
}
