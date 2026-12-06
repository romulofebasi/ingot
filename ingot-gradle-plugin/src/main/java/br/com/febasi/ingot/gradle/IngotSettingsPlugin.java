package br.com.febasi.ingot.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.initialization.Settings;
import org.gradle.util.GradleVersion;

/**
 * The {@code br.com.febasi.ingot} settings plugin (ADR-0001, ADR-0009 bridge and hybrid modes).
 *
 * <p>It reads {@code ingot.toml} next to the settings script and locks and materializes the
 * build list through the core. In binary mode (the default, ING-32) every package is compiled
 * once per machine into {@code INGOT_HOME/build} and consumed as a jar with its sources jar
 * from a file repository; a package in source mode is included as a project
 * {@code :ingot:<name>} whose directory is the read-only cached source tree and whose build
 * directory is {@code build/ingot/<name>} under the root project. See docs/gradle-plugin.md.
 *
 * <p>The {@code ingot} block of the settings script ({@link IngotSettings}) chooses the mode.
 * Gradle properties: {@code ingot.mode} is the default mode; {@code ingot.locked=true} fails
 * instead of writing {@code ingot.lock} (use it in CI); {@code ingot.refresh=true} asks the
 * hosts even when the lock already answers, as {@code ingot lock --refresh}, and ignores the class
 * paths this machine recorded for packages that need Maven artifacts (ING-74);
 * {@code ingot.verify=true} hashes every cached source tree and compiled output again instead
 * of trusting its record, as {@code --verify}; {@code ingot.home} overrides {@code INGOT_HOME}.
 */
public class IngotSettingsPlugin implements Plugin<Settings> {
    /**
     * The build file name of synthesized projects. No such file exists in a package, so
     * Gradle never evaluates a build script that a dependency ships: packages cannot run
     * code at build time (docs/architecture.md, Integrity).
     */
    static final String NO_BUILD_FILE = "ingot-synthesized-project-has-no-build-script.gradle.kts";

    /**
     * The oldest Gradle the plugin supports, {@code ingot.gradleFloor} of the build (ADR-0031):
     * the plugin uses {@code Gradle.getLifecycle().beforeProject(IsolatedAction)}, new in 8.8.
     */
    static final String GRADLE_FLOOR = floor();

    @Override
    public void apply(Settings settings) {
        // First, and in this class, which names no API newer than the floor: Gradle inspects the
        // plugin class before apply runs, and SettingsSetup needs Gradle 8.8 to load.
        requireGradle(GradleVersion.current(), GRADLE_FLOOR);
        SettingsSetup.apply(settings);
    }

    /** Fails with a message that names the floor when {@code current} is older than {@code floor}. */
    static void requireGradle(GradleVersion current, String floor) {
        if (current.getBaseVersion().compareTo(GradleVersion.version(floor)) < 0) {
            throw new GradleException("the Ingot plugin needs Gradle " + floor + " or newer, and this build runs Gradle "
                    + current.getVersion() + ". Upgrade the wrapper: ./gradlew wrapper --gradle-version " + floor
                    + " (docs/gradle-plugin.md#requirements)");
        }
    }

    private static String floor() {
        Properties p = new Properties();
        try (InputStream in = IngotSettingsPlugin.class.getResourceAsStream("gradle-floor.properties")) {
            if (in == null) {
                throw new IllegalStateException("gradle-floor.properties is missing from the Ingot plugin jar");
            }
            p.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return p.getProperty("gradleFloor");
    }
}
