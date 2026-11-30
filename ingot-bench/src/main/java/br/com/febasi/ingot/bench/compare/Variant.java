package br.com.febasi.ingot.bench.compare;

import java.util.Arrays;

/** One way to consume the private library: a tool, its version and how it reaches the library. */
public enum Variant {
    MAVEN_39("maven-3.9", Tool.MAVEN, "Maven 3.9 with the private Maven repository and a settings.xml token"),
    MAVEN_4("maven-4", Tool.MAVEN, "Maven 4 with the private Maven repository and a settings.xml token"),
    GRADLE("gradle", Tool.GRADLE, "Gradle 9 with the private Maven repository and credentials in gradle.properties"),
    GRADLE_COMPOSITE("gradle-composite", Tool.GRADLE, "Gradle 9 with git checkouts of the libraries and includeBuild"),
    INGOT_CLI("ingot-cli", Tool.INGOT, "ingot lock: resolve and fetch sources only, no compilation"),
    INGOT_BUILD("ingot-build", Tool.INGOT, "ingot build: standalone mode, javac in process, no Gradle or Maven (ING-16)"),
    INGOT_GRADLE("ingot-gradle", Tool.GRADLE, "Gradle 9 with the Ingot settings plugin"),
    INGOT_MAVEN_39("ingot-maven-3.9", Tool.MAVEN, "Maven 3.9 with the Ingot core extension"),
    INGOT_MAVEN_4("ingot-maven-4", Tool.MAVEN, "Maven 4 with the Ingot core extension");

    /** The program that runs the measured command. */
    public enum Tool {
        MAVEN,
        GRADLE,
        INGOT
    }

    public final String id;
    public final Tool tool;
    public final String description;

    Variant(String id, Tool tool, String description) {
        this.id = id;
        this.tool = tool;
        this.description = description;
    }

    /** Whether the libraries come from git through Ingot. */
    public boolean ingot() {
        return this == INGOT_CLI || this == INGOT_BUILD || this == INGOT_GRADLE || this == INGOT_MAVEN_39 || this == INGOT_MAVEN_4;
    }

    /** Whether the libraries come from the private Maven repository. */
    public boolean registry() {
        return this == MAVEN_39 || this == MAVEN_4 || this == GRADLE;
    }

    /** Maven 4 or Maven 3.9, for the Maven variants. */
    public boolean maven4() {
        return this == MAVEN_4 || this == INGOT_MAVEN_4;
    }

    public static Variant of(String id) {
        for (Variant v : values()) {
            if (v.id.equals(id)) {
                return v;
            }
        }
        throw new IllegalArgumentException("unknown variant " + id + "; known: "
                + String.join(", ", Arrays.stream(values()).map(v -> v.id).toList()));
    }
}
