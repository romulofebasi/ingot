package br.com.febasi.ingot.gradle;

import org.gradle.testkit.runner.GradleRunner;

/**
 * The TestKit runners of the suite. They run the Gradle that runs the tests, unless the system
 * property {@code ingot.gradleVersion} names another: the {@code testGradleFloor} task runs the
 * whole suite on {@code ingot.gradleFloor} that way (ADR-0031).
 */
final class Runners {
    private Runners() {
    }

    static GradleRunner create() {
        GradleRunner runner = GradleRunner.create();
        String version = System.getProperty("ingot.gradleVersion", "");
        return version.isBlank() ? runner : runner.withGradleVersion(version);
    }
}
