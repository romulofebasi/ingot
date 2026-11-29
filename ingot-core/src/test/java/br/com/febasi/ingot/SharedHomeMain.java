package br.com.febasi.ingot;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A separate process for {@link ParallelResolutionTest}: locks the project in {@code args[0]}
 * with {@code INGOT_HOME} {@code args[1]}, then prints the lock. Warnings go to stderr.
 */
public final class SharedHomeMain {
    private SharedHomeMain() {}

    public static void main(String[] args) throws Exception {
        Path app = Path.of(args[0]);
        Workspace w = new Workspace(app, new GitSource(Path.of(args[1]), new GitRunner(), m -> System.err.println("warning: " + m)),
                Parallel.jobs(4));
        w.lock(false, true, true);
        System.out.print(Files.readString(app.resolve(Lockfile.FILE_NAME)));
    }
}
