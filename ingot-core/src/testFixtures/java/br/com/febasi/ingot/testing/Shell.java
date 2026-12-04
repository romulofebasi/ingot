package br.com.febasi.ingot.testing;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Runs the {@code sh} scripts tests write (a git that counts its calls, a fake gpg) on every
 * system (ING-65). On POSIX systems a script is started directly. Windows cannot start a script,
 * so there it runs with the {@code sh} of Git for Windows, found next to the git on {@code PATH},
 * with MSYS path conversion off so git's arguments reach git unchanged.
 */
public final class Shell {
    public static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private Shell() {}

    /** The command that runs {@code script}, before its arguments. */
    public static List<String> command(Path script) {
        if (!WINDOWS) {
            return List.of(script.toString());
        }
        Path usrBin = gitUsrBin();
        return List.of(usrBin.resolve("env.exe").toString(), "MSYS_NO_PATHCONV=1", "MSYS2_ARG_CONV_EXCL=*",
                usrBin.resolve("sh.exe").toString(), path(script));
    }

    /** A {@link GitRunner} that runs the wrapper {@code script} as its git. */
    public static GitRunner runner(Path script) {
        return new GitRunner(command(script));
    }

    /** {@code p} as a script names it: with forward slashes, which the shell of Git for Windows reads too. */
    public static String path(Path p) {
        return p.toAbsolutePath().toString().replace('\\', '/');
    }

    /** {@code usr/bin} of the Git for Windows that holds the first git on {@code PATH}. */
    private static Path gitUsrBin() {
        for (String dir : System.getenv().getOrDefault("PATH", System.getenv().getOrDefault("Path", "")).split(File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            Path git = Path.of(dir).resolve("git.exe");
            if (!Files.isRegularFile(git)) {
                continue;
            }
            for (Path p = git.getParent(); p != null; p = p.getParent()) {
                Path candidate = p.resolve("usr").resolve("bin");
                if (Files.isRegularFile(candidate.resolve("sh.exe")) && Files.isRegularFile(candidate.resolve("env.exe"))) {
                    return candidate;
                }
            }
        }
        throw new IllegalStateException("no Git for Windows with usr\\bin\\sh.exe found from the git on PATH");
    }
}
