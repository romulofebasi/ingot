package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The effective compile class path this machine resolved for a package of one checkout (ING-74,
 * ADR-0032): one file per planned key under {@code $INGOT_HOME/bindings/<SHA-256 of the checkout's
 * real path>/}, holding the class path lines ({@code CompileClasspath}). {@code ingotCompile} and
 * {@code ingotCheck} write it; the next configuration prefers it to the class path
 * {@code ingot.lock} records. It lives in the Ingot home, never in the checkout, so a file
 * committed to a repository cannot choose bytecode; a forged record can at most make
 * {@code ingotCheck} fail, since it checks the output against what Gradle resolves.
 */
final class ClasspathBindings {
    /** Where the records live, relative to the Ingot home. */
    static final String DIRECTORY = "bindings";

    private static final String HEADER = "ingot.classpath/1";

    private ClasspathBindings() {}

    /** The records of the checkout {@code rootDirectory} in the Ingot home {@code home}. */
    static Path directory(Path home, Path rootDirectory) {
        Path root;
        try {
            root = rootDirectory.toRealPath();
        } catch (IOException e) {
            root = rootDirectory.toAbsolutePath().normalize();
        }
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(root.toString().getBytes(StandardCharsets.UTF_8));
            return home.toAbsolutePath().resolve(DIRECTORY).resolve(HexFormat.of().formatHex(d));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }

    /** The output of {@code planned} under the class path this machine recorded for it, or empty when it recorded none or the record is malformed. */
    static Optional<Output> read(Path directory, Output planned) {
        Path file = directory.resolve(planned.key());
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
            if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
                return Optional.empty();
            }
            Output e = OutputCache.effective(planned, lines.subList(1, lines.size()));
            OutputCache.packageKeys(e);
            return Optional.of(e);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Records the class path {@code planned} was compiled against, replacing any earlier one in one rename. */
    static void write(Path directory, Output planned, List<String> classpath) throws IOException {
        Files.createDirectories(directory);
        Path tmp = directory.resolve(planned.key() + "." + Long.toHexString(ThreadLocalRandom.current().nextLong()) + ".tmp");
        StringBuilder text = new StringBuilder(HEADER).append('\n');
        classpath.forEach(l -> text.append(l).append('\n'));
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            try {
                Files.move(tmp, directory.resolve(planned.key()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, directory.resolve(planned.key()), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
