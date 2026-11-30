package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Forked JVMs for tests and {@code ingot run}: the JDK this process runs on, an argument file, piped output. */
final class Processes {
    private Processes() {}

    /** The {@code java} launcher of the running JDK. */
    static Path java() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
    }

    /**
     * Runs {@code java @argfile} in {@code dir}, where the argument file holds {@code jvmArgs},
     * {@code -cp classpath} and {@code mainClass}, then {@code args} on the command line. The
     * argument file keeps long class paths within every platform's command-line limit. Standard
     * input is inherited; standard output and error are copied to {@code out} and {@code err}.
     *
     * @return the exit code of the process
     */
    static int java(Path dir, Path argFile, List<String> jvmArgs, List<Path> classpath, String mainClass, List<String> args,
            PrintStream out, PrintStream err) {
        List<String> file = new ArrayList<>(jvmArgs);
        file.add("-cp");
        file.add(String.join(java.io.File.pathSeparator, classpath.stream().map(p -> p.toAbsolutePath().toString()).toList()));
        file.add(mainClass);
        StringBuilder text = new StringBuilder();
        file.forEach(a -> text.append(quote(a)).append('\n'));
        try {
            Files.createDirectories(argFile.getParent());
            Files.writeString(argFile, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot write " + argFile + ": " + e.getMessage(), e);
        }
        List<String> command = new ArrayList<>(List.of(java().toString(), "@" + argFile.toAbsolutePath()));
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command).directory(dir.toFile()).redirectInput(ProcessBuilder.Redirect.INHERIT);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new IngotException("cannot start " + java() + ": " + e.getMessage(), e);
        }
        Thread o = pump(p.getInputStream(), out);
        Thread e = pump(p.getErrorStream(), err);
        try {
            int code = p.waitFor();
            o.join();
            e.join();
            return code;
        } catch (InterruptedException ex) {
            p.destroy();
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while " + mainClass + " was running", ex);
        }
    }

    private static Thread pump(InputStream in, PrintStream to) {
        return Thread.ofPlatform().daemon().start(() -> {
            byte[] buffer = new byte[8192];
            try (in) {
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    to.write(buffer, 0, n);
                    to.flush();
                }
            } catch (IOException e) {
                // The process ended; nothing more to copy.
            }
        });
    }

    /** An argument of a {@code java} argument file: quoted, with backslashes and quotes escaped. */
    private static String quote(String arg) {
        return "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
