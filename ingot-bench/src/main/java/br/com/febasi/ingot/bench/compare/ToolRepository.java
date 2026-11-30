package br.com.febasi.ingot.bench.compare;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Puts the unpublished Ingot integrations where a published release would be found: the
 * Gradle plugin (with its plugin marker and {@code ingot-core}) in a file repository that
 * stands in for the Gradle Plugin Portal, and the Maven extension in a Maven local
 * repository, as {@code publishToMavenLocal} does.
 */
final class ToolRepository {
    static final String GROUP = "br.com.febasi.ingot";
    static final String PLUGIN_ID = "br.com.febasi.ingot";

    private ToolRepository() {}

    static void writePluginRepository(Path repo, Path pluginJar, Path coreJar, String version) throws IOException {
        artifact(repo, GROUP, "ingot-core", version, coreJar, "");
        artifact(repo, GROUP, "ingot-gradle-plugin", version, pluginJar, dependency(GROUP, "ingot-core", version));
        artifact(repo, PLUGIN_ID, PLUGIN_ID + ".gradle.plugin", version, null, dependency(GROUP, "ingot-gradle-plugin", version));
    }

    static void installExtension(Path localRepo, Path extensionJar, String version) throws IOException {
        artifact(localRepo, GROUP, "ingot-maven-extension", version, extensionJar, "");
    }

    private static String dependency(String group, String artifact, String version) {
        return "  <dependencies>\n    <dependency>\n      <groupId>" + group + "</groupId>\n      <artifactId>" + artifact
                + "</artifactId>\n      <version>" + version + "</version>\n    </dependency>\n  </dependencies>\n";
    }

    private static void artifact(Path repo, String group, String artifact, String version, Path jar, String dependencies)
            throws IOException {
        Path dir = repo.resolve(group.replace('.', '/')).resolve(artifact).resolve(version);
        Files.createDirectories(dir);
        String base = artifact + "-" + version;
        String pom = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n"
                + "  <modelVersion>4.0.0</modelVersion>\n  <groupId>" + group + "</groupId>\n  <artifactId>" + artifact
                + "</artifactId>\n  <version>" + version + "</version>\n  <packaging>" + (jar == null ? "pom" : "jar")
                + "</packaging>\n" + dependencies + "</project>\n";
        byte[] pomBytes = pom.getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve(base + ".pom"), pomBytes);
        Files.writeString(dir.resolve(base + ".pom.sha1"), Fixture.digest("SHA-1", pomBytes), StandardCharsets.US_ASCII);
        if (jar != null) {
            byte[] jarBytes = Files.readAllBytes(jar);
            Files.write(dir.resolve(base + ".jar"), jarBytes);
            Files.writeString(dir.resolve(base + ".jar.sha1"), Fixture.digest("SHA-1", jarBytes), StandardCharsets.US_ASCII);
        }
    }
}
