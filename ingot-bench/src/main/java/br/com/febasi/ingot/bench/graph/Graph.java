package br.com.febasi.ingot.bench.graph;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * A synthetic dependency graph for benchmarks: {@code size} packages in {@code depth}
 * layers, each package depending on up to {@code fanout} packages of the next layer.
 * Random extra edges create diamonds, and requirements mix {@code 1.0.0} and {@code 1.1.0}
 * so minimal version selection has to compare minimums. Every package has the tags
 * {@code v1.0.0}, {@code v1.1.0} and {@code v1.2.0}; nobody in the graph requires
 * {@code 1.2.0}, so an update to it always changes the build list.
 *
 * <p>Every package is reachable from the root. One more package, the extra, is not part of
 * the graph; the "add one" scenario adds it to the root.
 *
 * <p>The same seed always produces the same graph and the same file contents.
 */
public final class Graph {
    /** Host of every package path. {@code .invalid} never resolves, so nothing leaves the machine by accident. */
    public static final String HOST = "bench.ingot.invalid";
    /** The default URL prefix in manifests; runners rewrite it with git's {@code url.<base>.insteadOf}. */
    public static final String BASE_URL = "git://" + HOST + "/";
    public static final List<String> VERSIONS = List.of("1.0.0", "1.1.0", "1.2.0");
    /** Source files per package version, besides {@code ingot.toml}. */
    public static final int SOURCE_FILES = 8;

    /** A requirement on {@code target} with a minimum version. */
    public record Edge(int target, String minimum) {}

    /** A package of the graph; {@code layer} 0 is required by the root. */
    public record Node(int index, int layer, List<Edge> dependencies) {}

    private final GraphSpec spec;
    private final String baseUrl;
    private final List<Node> nodes;
    private final List<Edge> roots;

    private Graph(GraphSpec spec, String baseUrl, List<Node> nodes, List<Edge> roots) {
        this.spec = spec;
        this.baseUrl = baseUrl;
        this.nodes = List.copyOf(nodes);
        this.roots = List.copyOf(roots);
    }

    /** A graph whose manifests point at {@link #BASE_URL}. */
    public static Graph generate(GraphSpec spec) {
        return generate(spec, BASE_URL);
    }

    /** A graph whose manifests fetch {@code <baseUrl>pkg-NNNN.git}. */
    public static Graph generate(GraphSpec spec, String baseUrl) {
        Random random = new Random(spec.seed());
        List<List<Integer>> layers = new ArrayList<>();
        int next = 0;
        for (int layer = 0; layer < spec.depth(); layer++) {
            int count = spec.size() / spec.depth() + (layer < spec.size() % spec.depth() ? 1 : 0);
            List<Integer> members = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                members.add(next++);
            }
            layers.add(members);
        }
        List<Set<Integer>> targets = new ArrayList<>();
        for (int i = 0; i < spec.size(); i++) {
            targets.add(new LinkedHashSet<>());
        }
        for (int layer = 0; layer + 1 < layers.size(); layer++) {
            List<Integer> from = layers.get(layer);
            List<Integer> to = layers.get(layer + 1);
            // Coverage first: every package of the next layer gets one parent.
            for (int j = 0; j < to.size(); j++) {
                targets.get(from.get(j % from.size())).add(to.get(j));
            }
            // Then random edges up to the fan-out; a second parent makes a diamond.
            int fanout = Math.min(spec.fanout(), to.size());
            for (int parent : from) {
                while (targets.get(parent).size() < fanout) {
                    targets.get(parent).add(to.get(random.nextInt(to.size())));
                }
            }
        }
        List<Node> nodes = new ArrayList<>();
        for (int layer = 0; layer < layers.size(); layer++) {
            for (int index : layers.get(layer)) {
                List<Edge> deps = new ArrayList<>();
                for (int t : targets.get(index)) {
                    deps.add(new Edge(t, random.nextBoolean() ? "1.0.0" : "1.1.0"));
                }
                deps.sort((a, b) -> Integer.compare(a.target(), b.target()));
                nodes.add(new Node(index, layer, deps));
            }
        }
        List<Edge> roots = new ArrayList<>();
        for (int index : layers.getFirst()) {
            roots.add(new Edge(index, random.nextBoolean() ? "1.0.0" : "1.1.0"));
        }
        return new Graph(spec, baseUrl, nodes, roots);
    }

    public GraphSpec spec() {
        return spec;
    }

    public int size() {
        return nodes.size();
    }

    public List<Node> nodes() {
        return nodes;
    }

    /** The root's requirements: every package of layer 0. */
    public List<Edge> rootDependencies() {
        return roots;
    }

    /** Index of the package outside the graph, used by "add one". */
    public int extraIndex() {
        return nodes.size();
    }

    /** Indices of every repository to create: the graph plus the extra package. */
    public int repositoryCount() {
        return nodes.size() + 1;
    }

    /** The dependencies of a package; the extra package has none. */
    public List<Edge> dependencies(int index) {
        return index == extraIndex() ? List.of() : nodes.get(index).dependencies();
    }

    public static String name(int index) {
        return String.format(Locale.ROOT, "pkg-%04d", index);
    }

    public static String path(int index) {
        return HOST + "/graph/" + name(index);
    }

    public String url(int index) {
        return baseUrl + name(index) + ".git";
    }

    /** Index of a package from its path or URL. */
    public static int indexOf(String pathOrUrl) {
        int at = pathOrUrl.lastIndexOf("pkg-");
        return Integer.parseInt(pathOrUrl.substring(at + 4, at + 8));
    }

    /** The {@code ingot.toml} of a package. It is the same at every version. */
    public String manifest(int index) {
        return manifest(name(index), dependencies(index));
    }

    /** A manifest named {@code name} with the given requirements, as a root project or package uses. */
    public String manifest(String name, List<Edge> dependencies) {
        StringBuilder sb = new StringBuilder("[package]\nname = \"").append(name).append("\"\njava = \"25\"\n\n[dependencies]\n");
        for (Edge e : dependencies) {
            sb.append('"').append(path(e.target())).append("\" = { version = \"").append(e.minimum())
                    .append("\", git = \"").append(url(e.target())).append("\" }\n");
        }
        return sb.toString();
    }

    /** The files of a package at a version, by path, {@code ingot.toml} included. */
    public Map<String, byte[]> files(int index, String version) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("ingot.toml", manifest(index).getBytes(StandardCharsets.UTF_8));
        String pkg = "bench.p" + String.format(Locale.ROOT, "%04d", index);
        for (int f = 0; f < SOURCE_FILES; f++) {
            String cls = "Type" + f;
            StringBuilder src = new StringBuilder("package ").append(pkg).append(";\n\n/** Generated for benchmarks, version ")
                    .append(version).append(". */\npublic final class ").append(cls).append(" {\n");
            for (int m = 0; m < 24; m++) {
                src.append("    public static int m").append(m).append("(int x) {\n        return x * ").append(31 + m + f)
                        .append(" + ").append(index).append(";\n    }\n\n");
            }
            src.append("}\n");
            files.put("src/main/java/" + pkg.replace('.', '/') + "/" + cls + ".java", src.toString().getBytes(StandardCharsets.UTF_8));
        }
        return files;
    }
}
