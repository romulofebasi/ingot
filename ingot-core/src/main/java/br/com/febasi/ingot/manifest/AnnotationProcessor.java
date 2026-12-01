package br.com.febasi.ingot.manifest;

/**
 * One entry of {@code [build] annotation-processors} (ADR-0020): a published processor at an
 * exact version.
 */
public record AnnotationProcessor(String group, String artifact, String version) {
    /** {@code group:artifact}, as {@code [allow-processors]} names it after {@code maven:}. */
    public String coordinate() {
        return group + ":" + artifact;
    }

    /** {@code group:artifact:version}. */
    public String gav() {
        return coordinate() + ":" + version;
    }

    /** {@code maven:group:artifact:version}, as the manifest spells it. */
    public String spelling() {
        return "maven:" + gav();
    }
}
