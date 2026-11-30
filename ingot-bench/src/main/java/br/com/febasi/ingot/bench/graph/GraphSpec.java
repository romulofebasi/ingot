package br.com.febasi.ingot.bench.graph;

/**
 * The shape of a generated graph.
 *
 * @param size packages in the graph (the extra package of "add one" is not counted)
 * @param depth layers below the root, so the longest requirement chain has this many packages
 * @param fanout requirements per package on the next layer, when that layer is large enough
 * @param seed random seed; the same spec always produces the same graph
 */
public record GraphSpec(int size, int depth, int fanout, long seed) {
    public static final int DEFAULT_DEPTH = 5;
    public static final int DEFAULT_FANOUT = 3;
    public static final long DEFAULT_SEED = 24;

    public GraphSpec {
        if (depth < 1 || size < depth) {
            throw new IllegalArgumentException("a graph needs 1 <= depth <= size, got size " + size + " and depth " + depth);
        }
        if (fanout < 1) {
            throw new IllegalArgumentException("fanout must be at least 1, got " + fanout);
        }
        if (size > 9999) {
            throw new IllegalArgumentException("at most 9999 packages, got " + size);
        }
    }

    public static GraphSpec of(int size) {
        return new GraphSpec(size, Math.min(DEFAULT_DEPTH, size), DEFAULT_FANOUT, DEFAULT_SEED);
    }
}
