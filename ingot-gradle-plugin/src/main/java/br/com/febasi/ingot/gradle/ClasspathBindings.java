package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The effective compile class path of each package this build compiled with {@code ingotCompile}
 * (ING-74): one file per planned key under {@code .gradle/ingot/classpaths} of the root project,
 * holding the class path lines ({@code CompileClasspath#lines}). Only a task knows the class path
 * Gradle resolves; the next configuration reads it here to find the output under its effective key
 * ({@link OutputCache#effective}) without resolving anything. It belongs to this build, not to the
 * machine: another project resolves its own class path once and finds the shared output when the
 * two agree.
 */
final class ClasspathBindings {
    /** Where the bindings live, relative to the root project directory. */
    static final String DIRECTORY = ".gradle/ingot/classpaths";

    private static final String HEADER = "ingot.classpath/1";

    private ClasspathBindings() {}

    static Path directory(Path rootDirectory) {
        return rootDirectory.resolve(DIRECTORY);
    }

    /** The output of {@code planned} under the class path this build recorded for it, or empty when it recorded none. */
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
            return Optional.of(OutputCache.effective(planned, lines.subList(1, lines.size())));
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
