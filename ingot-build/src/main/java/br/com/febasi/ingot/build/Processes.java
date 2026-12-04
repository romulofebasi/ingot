package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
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
     * {@code -cp classpath}, {@code mainClass} and then {@code args}, which the launcher passes
     * to the program. The argument file keeps long class paths within every platform's
     * command-line limit, and keeps the program's arguments exactly as given: on Windows a
     * command line is one string that each program splits by its own rules, and quotes or a
     * trailing backslash in an argument would not survive it. Standard input is inherited;
     * standard output and error are copied to {@code out} and {@code err}.
     *
     * @return the exit code of the process
     */
    static int java(Path dir, Path argFile, List<String> jvmArgs, List<Path> classpath, String mainClass, List<String> args,
            PrintStream out, PrintStream err) {
        List<String> file = new ArrayList<>(jvmArgs);
        file.add("-cp");
        file.add(String.join(java.io.File.pathSeparator, classpath.stream().map(p -> p.toAbsolutePath().toString()).toList()));
        file.add(mainClass);
        file.addAll(args);
        StringBuilder text = new StringBuilder();
        file.forEach(a -> text.append(quote(a)).append('\n'));
        try {
            Files.createDirectories(argFile.getParent());
            Files.write(argFile, argFileBytes(text.toString(), argFileCharset()));
        } catch (IOException e) {
            throw new IngotException("cannot write " + argFile + ": " + e.getMessage(), e);
        }
        List<String> command = List.of(java().toString(), "@" + argFile.toAbsolutePath());
        ProcessBuilder pb = new ProcessBuilder(command).directory(dir.toFile()).redirectInput(ProcessBuilder.Redirect.INHERIT);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            deleteQuietly(argFile);
            throw new IngotException("cannot start " + java() + ": " + e.getMessage(), e);
        }
        // Stopping Ingot (Ctrl-C, SIGTERM) stops the program and what it started, so no JVM is left behind.
        Thread hook = new Thread(() -> stop(p));
        Runtime.getRuntime().addShutdownHook(hook);
        Thread o = pump(p.getInputStream(), out);
        Thread e = pump(p.getErrorStream(), err);
        try {
            int code = p.waitFor();
            o.join();
            e.join();
            return code;
        } catch (InterruptedException ex) {
            stop(p);
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while " + mainClass + " was running", ex);
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ex) {
                // Already shutting down: the hook runs anyway.
            }
            deleteQuietly(argFile);
        }
    }

    /** Ends {@code p} and every process it started: on Windows nothing else would end them. */
    private static void stop(Process p) {
        List<ProcessHandle> started = p.descendants().toList();
        p.destroyForcibly();
        started.forEach(ProcessHandle::destroyForcibly);
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // Under build/.ingot; the next run overwrites it.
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

    /**
     * The encoding the {@code java} launcher reads an argument file in: the system's native
     * encoding (UTF-8 on macOS and Linux, the ANSI code page on Windows).
     */
    static Charset argFileCharset() {
        try {
            return Charset.forName(System.getProperty("native.encoding", "UTF-8"));
        } catch (IllegalArgumentException e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * {@code text} in {@code charset}, refusing a character the charset cannot hold: the
     * launcher would read a different argument, a path that names another file.
     */
    static byte[] argFileBytes(String text, Charset charset) {
        try {
            ByteBuffer bytes = charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
            byte[] out = new byte[bytes.remaining()];
            bytes.get(out);
            return out;
        } catch (CharacterCodingException e) {
            throw new IngotException("cannot pass the class path and arguments to java: they hold a character that "
                    + charset.displayName() + ", the encoding java reads them in on this system, cannot represent", e);
        }
    }

    /**
     * An argument of a {@code java} argument file: quoted, with backslashes and quotes escaped,
     * and line breaks and tabs written as the escapes the launcher reads back.
     */
    static String quote(String arg) {
        return "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
                .replace("\t", "\\t") + "\"";
    }
}
