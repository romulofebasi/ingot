package br.com.febasi.ingot.cli.ide;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The {@code .gitignore} lines for the files {@code ingot ide sync} writes and the output
 * folders those files name. {@code ingot init} adds them; {@code ide sync} only prints a hint,
 * because it should not edit a tracked file the user did not ask it to touch.
 */
public final class GitIgnore {
    static final String FILE = ".gitignore";
    static final String COMMENT = "# Written by `ingot ide sync`; regenerate with it instead of committing.";

    static final List<String> ECLIPSE = List.of("/.project", "/.classpath", "/.settings/", "/bin/");
    static final List<String> IDEA = List.of("/*.iml", "/.idea/modules.xml", "/.idea/misc.xml", "/.idea/ingot/",
            "/.idea/libraries/ingot_*.xml", "/out/");

    private GitIgnore() {}

    /** Every line, Eclipse first. */
    static List<String> all() {
        List<String> all = new ArrayList<>(ECLIPSE);
        all.addAll(IDEA);
        return all;
    }

    /**
     * {@code dir/.gitignore} with the lines it lacks appended, or empty when it has them all.
     * {@code ingot init} shows it as a diff and writes it with {@code --yes}.
     */
    public static Optional<String> proposed(Path dir) {
        Path file = dir.resolve(FILE);
        List<String> missing = missing(dir, all());
        if (missing.isEmpty()) {
            return Optional.empty();
        }
        if (Files.isSymbolicLink(file)) {
            throw new IngotException(file + " is a symbolic link; Ingot does not write through links");
        }
        try {
            String existing = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
            StringBuilder sb = new StringBuilder(existing);
            if (!existing.isEmpty()) {
                sb.append(existing.endsWith("\n") ? "\n" : "\n\n");
            }
            sb.append(COMMENT).append('\n');
            missing.forEach(l -> sb.append(l).append('\n'));
            return Optional.of(sb.toString());
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * The lines of {@code wanted} that {@code dir/.gitignore} does not already cover. A line
     * counts as covered when the file has it with or without the leading {@code /}, or ignores
     * all of {@code .idea} for the IntelliJ lines under it.
     */
    static List<String> missing(Path dir, List<String> wanted) {
        Path file = dir.resolve(FILE);
        Set<String> lines;
        try {
            lines = Files.isRegularFile(file)
                    ? Files.readAllLines(file, StandardCharsets.UTF_8).stream().map(String::strip).collect(Collectors.toSet())
                    : Set.of();
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
        boolean wholeIdea = lines.contains(".idea/") || lines.contains("/.idea/") || lines.contains(".idea") || lines.contains("/.idea");
        return wanted.stream()
                .filter(l -> !lines.contains(l) && !lines.contains(l.substring(1)))
                .filter(l -> !(wholeIdea && l.startsWith("/.idea/")))
                .toList();
    }
}
