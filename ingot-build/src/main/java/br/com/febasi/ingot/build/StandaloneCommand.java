package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * The command line of {@code ingot build}, {@code test}, {@code run} and {@code package}
 * (docs/standalone.md). The CLI creates it by name, so the native image, which cannot run
 * {@code javac}, never contains this module and hands these commands to a JVM instead
 * (docs/native-image.md#what-runs-native-what-runs-on-a-jvm).
 *
 * <p>{@link #applyAsInt} takes the command and its arguments and returns the exit code: 0
 * success, 1 a failure (compile errors, failed tests), 2 a usage error, or the program's own
 * exit code for {@code run}.
 */
public final class StandaloneCommand implements ToIntFunction<List<String>> {
    private static final int USAGE = 2;
    private static final Set<String> COMMON = Set.of("--locked", "--refresh", "--verify", "--offline");

    private final PrintStream out;
    private final PrintStream err;
    private final Map<String, String> env;
    private final Path home;
    private final Function<Boolean, Workspace> workspace;

    /**
     * @param home the Ingot home
     * @param workspace the project, given whether {@code --verify} was passed, with the git source the CLI configures
     */
    public StandaloneCommand(PrintStream out, PrintStream err, Map<String, String> env, Path home, Function<Boolean, Workspace> workspace) {
        this.out = out;
        this.err = err;
        this.env = Map.copyOf(env);
        this.home = home;
        this.workspace = workspace;
    }

    private static final class Usage extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Usage(String message) {
            super(message);
        }
    }

    @Override
    public int applyAsInt(List<String> argv) {
        try {
            String command = argv.getFirst();
            List<String> args = new ArrayList<>(argv.subList(1, argv.size()));
            List<String> passed = List.of();
            int dashes = args.indexOf("--");
            if (dashes >= 0) {
                passed = List.copyOf(args.subList(dashes + 1, args.size()));
                args = new ArrayList<>(args.subList(0, dashes));
            }
            String member = value(args, "--member");
            List<String> tests = values(args, "--tests");
            List<String> tags = values(args, "--tag");
            Set<String> options = new HashSet<>(args);
            if (options.size() != args.size()) {
                throw new Usage("an option is given twice");
            }
            Given given = new Given(options, member != null, !passed.isEmpty(), !tests.isEmpty() || !tags.isEmpty());
            switch (command) {
                case "build" -> given.allow(command, Set.of(), false, false, false);
                case "test" -> given.allow(command, Set.of(), false, true, true);
                case "run" -> given.allow(command, Set.of(), true, true, false);
                case "package" -> given.allow(command, Set.of("--fat"), true, false, false);
                default -> throw new Usage("unknown command \"" + command + "\"");
            }
            StandaloneBuild.Options o = new StandaloneBuild.Options(options.contains("--locked"), options.contains("--refresh"),
                    options.contains("--verify"), options.contains("--offline"));
            StandaloneBuild build = new StandaloneBuild(workspace.apply(o.verify()), home, env, out, err);
            return switch (command) {
                case "build" -> {
                    build.build(o);
                    yield 0;
                }
                case "test" -> build.test(o, new StandaloneBuild.TestFilter(tests, tags, passed));
                case "run" -> build.run(o, member, passed);
                default -> {
                    build.pack(o, member, options.contains("--fat"));
                    yield 0;
                }
            };
        } catch (Usage e) {
            err.println("ingot: " + e.getMessage());
            err.println("Run `ingot --help` for usage.");
            return USAGE;
        } catch (IngotException e) {
            err.println("error: " + e.getMessage());
            return 1;
        }
    }

    /** What the command line holds besides the common options. */
    private record Given(Set<String> options, boolean member, boolean passed, boolean filters) {
        /** Fails on what {@code command} does not take. */
        void allow(String command, Set<String> extra, boolean memberOk, boolean passedOk, boolean filtersOk) {
            for (String o : options) {
                if (!COMMON.contains(o) && !extra.contains(o)) {
                    throw new Usage("unknown option " + o + " for " + command);
                }
            }
            if (member && !memberOk) {
                throw new Usage("--member is an option of run and package");
            }
            if (passed && !passedOk) {
                throw new Usage("arguments after -- go to the program (run) or the test launcher (test), not to " + command);
            }
            if (filters && !filtersOk) {
                throw new Usage("--tests and --tag are options of test");
            }
        }
    }

    private static String value(List<String> args, String flag) {
        List<String> all = values(args, flag);
        if (all.size() > 1) {
            throw new Usage(flag + " is given twice");
        }
        return all.isEmpty() ? null : all.getFirst();
    }

    /** Removes every {@code flag <value>} pair from {@code args}. */
    private static List<String> values(List<String> args, String flag) {
        List<String> out = new ArrayList<>();
        for (int i = args.indexOf(flag); i >= 0; i = args.indexOf(flag)) {
            if (i + 1 >= args.size() || args.get(i + 1).startsWith("-")) {
                throw new Usage(flag + " needs a value");
            }
            out.add(args.get(i + 1));
            args.remove(i + 1);
            args.remove(i);
        }
        return out;
    }
}
