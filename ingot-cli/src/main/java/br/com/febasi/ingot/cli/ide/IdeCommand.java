package br.com.febasi.ingot.cli.ide;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.SafeTree;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.store.Store;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * {@code ingot ide sync} (docs/ide-integration.md, Tier 2): writes the project files Eclipse
 * JDT, jdt.ls and IntelliJ read, from {@code ingot.model/1} and never from a resolution of its
 * own (ADR-0006). The output depends only on the model, the trees it names and the local Maven
 * repository, so a second run writes nothing.
 */
public final class IdeCommand {
    /** Exit codes, as {@code Main} defines them. */
    private static final int OK = 0;
    private static final int USAGE = 2;

    private final PrintStream out;
    private final PrintStream err;
    private final Map<String, String> env;
    private final GitRunner git;

    public IdeCommand(PrintStream out, PrintStream err, Map<String, String> env, GitRunner git) {
        this.out = out;
        this.err = err;
        this.env = env;
        this.git = git;
    }

    /** @param args the arguments after {@code ide} */
    public int run(Path dir, List<String> args) {
        if (args.isEmpty() || !args.getFirst().equals("sync")) {
            return usage(args.isEmpty() ? "ide needs a subcommand: sync" : "unknown ide subcommand \"" + args.getFirst() + "\"");
        }
        Set<String> options = new HashSet<>(args.subList(1, args.size()));
        Set<String> rest = new HashSet<>(options);
        rest.removeAll(Set.of("--eclipse", "--idea", "--no-fetch"));
        if (!rest.isEmpty()) {
            return usage("unknown option " + rest.iterator().next() + " for ide sync");
        }
        boolean eclipse = options.contains("--eclipse") || !options.contains("--idea");
        boolean idea = options.contains("--idea") || !options.contains("--eclipse");
        Consumer<String> warn = w -> err.println("warning: " + w);

        IdeModel model = IdeModel.of(model(dir, options.contains("--no-fetch"), warn));
        IdeLayout layout = IdeLayout.of(model, mavenRepository(), warn);
        Map<String, String> files = new TreeMap<>();
        if (eclipse) {
            files.putAll(EclipseFiles.render(layout, warn));
        }
        if (idea) {
            files.putAll(IdeaFiles.render(layout));
        }
        int changed = 0;
        for (Map.Entry<String, String> f : files.entrySet()) {
            if (write(dir, f.getKey(), f.getValue())) {
                out.println("wrote " + f.getKey());
                changed++;
            }
        }
        if (idea) {
            for (String stale : stale(dir, files.keySet())) {
                delete(dir, stale);
                out.println("removed " + stale);
                changed++;
            }
        }
        if (changed == 0) {
            out.println("IDE files are up to date");
        }
        List<String> wanted = new ArrayList<>();
        if (eclipse) {
            wanted.addAll(GitIgnore.ECLIPSE);
            // Each member's project files are in its own directory.
            model.members().forEach(m -> wanted.addAll(EclipseFiles.ignored(m)));
        }
        if (idea) {
            wanted.addAll(GitIgnore.IDEA);
        }
        List<String> missing = GitIgnore.missing(dir, wanted);
        if (!missing.isEmpty()) {
            out.println("hint: these files are generated; add to " + GitIgnore.FILE + ": " + String.join(" ", missing));
        }
        return OK;
    }

    /**
     * The model as {@code ingot model} prints it. With {@code noFetch}, nothing is downloaded:
     * trees come from the mirrors already in the cache, and when the cache cannot answer, the
     * model is built as {@code ingot model --no-fetch} builds it, without trees.
     */
    private Map<String, Object> model(Path dir, boolean noFetch, Consumer<String> warn) {
        String configured = env.get("INGOT_HOME");
        Path home = configured != null && !configured.isBlank() ? Path.of(configured)
                : Path.of(System.getProperty("user.home"), ".ingot");
        GitSource source = new GitSource(home.toAbsolutePath(), git, warn, Store.forHome(home.toAbsolutePath(), env, warn));
        if (!noFetch) {
            return new Workspace(dir, source).model(true, false);
        }
        try {
            return new Workspace(dir, source.offline().orElseThrow()).model(true, false);
        } catch (IngotException e) {
            warn.accept("the cache cannot provide every source tree (" + e.getMessage() + ")");
            return new Workspace(dir, source).model(false, false);
        }
    }

    /** {@code INGOT_MAVEN_REPO}, else {@code ~/.m2/repository}. */
    private Path mavenRepository() {
        String configured = env.get("INGOT_MAVEN_REPO");
        return (configured != null && !configured.isBlank() ? Path.of(configured)
                : Path.of(System.getProperty("user.home"), ".m2", "repository")).toAbsolutePath().normalize();
    }

    /** Package modules and libraries an earlier sync wrote that this one does not. */
    private static List<String> stale(Path dir, Set<String> current) {
        List<String> out = new ArrayList<>();
        out.addAll(listed(dir, IdeaFiles.PACKAGE_DIR, n -> n.endsWith(".iml")));
        out.addAll(listed(dir, IdeaFiles.MEMBER_DIR, n -> n.endsWith(".iml")));
        out.addAll(listed(dir, IdeaFiles.LIBRARY_DIR, n -> n.startsWith(IdeaFiles.LIBRARY_PREFIX) && n.endsWith(".xml")));
        out.removeAll(current);
        return out.stream().sorted().toList();
    }

    private static List<String> listed(Path dir, String sub, java.util.function.Predicate<String> ours) {
        Path d = dir.resolve(sub);
        try {
            // Listing through a link would remove files outside the project.
            SafeTree.requireNoLinks(dir, sub, "the project in " + dir);
        } catch (IOException e) {
            throw new IngotException("cannot read " + d + ": " + e.getMessage(), e);
        }
        if (!Files.isDirectory(d, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(d)) {
            return s.map(p -> p.getFileName().toString()).filter(ours).map(n -> sub + "/" + n).toList();
        } catch (IOException e) {
            throw new IngotException("cannot list " + d + ": " + e.getMessage(), e);
        }
    }

    /**
     * Writes {@code content} to {@code relative} below {@code dir} unless the file already holds
     * exactly it. No name on the way may be a symbolic link, the file itself included, so a
     * repository that commits {@code .project} or {@code .idea} as a link cannot make a sync
     * write outside the checkout (ING-45).
     */
    private static boolean write(Path dir, String relative, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try {
            Path file = SafeTree.prepare(dir, relative, false, "the project in " + dir);
            if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) && Arrays.equals(Files.readAllBytes(file), bytes)) {
                return false;
            }
            Files.write(file, bytes);
            return true;
        } catch (IOException e) {
            throw new IngotException("cannot write " + dir.resolve(relative) + ": " + e.getMessage(), e);
        }
    }

    private static void delete(Path dir, String relative) {
        try {
            SafeTree.requireNoLinks(dir, relative.substring(0, relative.lastIndexOf('/')), "the project in " + dir);
            Files.deleteIfExists(dir.resolve(relative));
        } catch (IOException e) {
            throw new IngotException("cannot remove " + dir.resolve(relative) + ": " + e.getMessage(), e);
        }
    }

    private int usage(String message) {
        err.println("ingot: " + message);
        err.println("Run `ingot --help` for usage.");
        return USAGE;
    }
}
