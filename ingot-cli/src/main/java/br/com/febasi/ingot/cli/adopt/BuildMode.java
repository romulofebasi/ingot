package br.com.febasi.ingot.cli.adopt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * The build a project uses, told from its files alone and never by running it (ADR-0029): the
 * usage mode of ADR-0009 that Ingot joins it in.
 */
public enum BuildMode {
    /** {@code settings.gradle(.kts)} or {@code build.gradle(.kts)}: the hybrid mode, through the settings plugin. */
    GRADLE("Gradle"),
    /** {@code pom.xml}: the bridge mode, through the core extension. */
    MAVEN("Maven"),
    /** No build files and a {@code src/main/java}: the standalone mode. */
    STANDALONE("standalone"),
    /** No build files and no sources yet. */
    NONE("no build");

    private final String label;

    BuildMode(String label) {
        this.label = label;
    }

    /** {@code Gradle}, {@code Maven}, {@code standalone} or {@code no build}. */
    public String label() {
        return label;
    }

    /** The word {@code --mode} takes: {@code gradle}, {@code maven} or {@code standalone}. */
    public String word() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The mode {@code --mode word} names; {@link #NONE} cannot be chosen. */
    public static Optional<BuildMode> of(String word) {
        for (BuildMode m : values()) {
            if (m != NONE && m.word().equals(word)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    /** The mode of the project in {@code dir}. Gradle wins over Maven when both are present. */
    public static BuildMode detect(Path dir) {
        for (String f : new String[] {"settings.gradle.kts", "settings.gradle", "build.gradle.kts", "build.gradle"}) {
            if (Files.isRegularFile(dir.resolve(f))) {
                return GRADLE;
            }
        }
        if (Files.isRegularFile(dir.resolve("pom.xml"))) {
            return MAVEN;
        }
        return Files.isDirectory(dir.resolve("src/main/java")) ? STANDALONE : NONE;
    }
}
