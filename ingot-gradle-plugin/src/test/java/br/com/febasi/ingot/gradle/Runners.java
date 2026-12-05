package br.com.febasi.ingot.gradle;

import org.gradle.testkit.runner.GradleRunner;

/** ING-76 spike: TestKit runners on the Gradle version named by {@code ingot.gradleVersion}, if set. */
final class Runners {
    private Runners() {
    }

    static GradleRunner create() {
        GradleRunner runner = GradleRunner.create();
        String version = System.getProperty("ingot.gradleVersion");
        return version == null || version.isBlank() ? runner : runner.withGradleVersion(version);
    }
}
