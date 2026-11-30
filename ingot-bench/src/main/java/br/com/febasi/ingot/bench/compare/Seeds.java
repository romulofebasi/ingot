package br.com.febasi.ingot.bench.compare;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Maven local repositories that hold only a Maven version's own plugins and the Ingot
 * extension: the "tool installed and used before" state every cold run starts from. They are
 * filled once from Maven Central by deploying a project without dependencies to a local directory.
 */
final class Seeds {
    private Seeds() {}

    static void ensure(Path mavenHome, Path seed, Path javaHome, Path extensionJar, String ingotVersion, Path scratch) throws IOException {
        if (!Files.isDirectory(seed.resolve("org/apache/maven/plugins/maven-deploy-plugin"))) {
            System.err.println("seeding " + seed + " with the plugins of " + mavenHome.getFileName() + " from Maven Central (once)");
            Path project = scratch.resolve("seed-project");
            Fixture.delete(project);
            Proc.writeFiles(project, Projects.seedProject());
            // deploy runs every plugin of the default lifecycle, so the setup scripts can release a library.
            Proc.check(project, Map.of("JAVA_HOME", javaHome.toString()),
                    List.of(mavenHome.resolve("bin/mvn").toString(), "-B", "-q", "-Dmaven.repo.local=" + seed,
                            "-DaltDeploymentRepository=seed::" + project.resolve("deployed").toUri(), "deploy"));
            Fixture.delete(project);
        }
        ToolRepository.installExtension(seed, extensionJar, ingotVersion);
    }
}
