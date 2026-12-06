package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.gradle.api.GradleException;
import org.gradle.util.GradleVersion;
import org.junit.jupiter.api.Test;

/** ING-102, ADR-0031: the plugin refuses a Gradle older than its floor, and names the floor. */
class GradleFloorTest {
    @Test
    void theFloorComesFromTheBuild() {
        assertEquals("8.8", IngotSettingsPlugin.GRADLE_FLOOR);
    }

    @Test
    void anOlderGradleIsRefusedWithTheFloorAndTheFix() {
        GradleException e = assertThrows(GradleException.class,
                () -> IngotSettingsPlugin.requireGradle(GradleVersion.version("8.7"), "8.8"));
        assertEquals("the Ingot plugin needs Gradle 8.8 or newer, and this build runs Gradle 8.7. Upgrade the wrapper:"
                + " ./gradlew wrapper --gradle-version 8.8 (docs/gradle-plugin.md#requirements)", e.getMessage());
        assertThrows(GradleException.class, () -> IngotSettingsPlugin.requireGradle(GradleVersion.version("8.7.1"), "8.8"));
        assertThrows(GradleException.class, () -> IngotSettingsPlugin.requireGradle(GradleVersion.version("7.6.4"), "8.8"));
    }

    @Test
    void theFloorAndNewerAreAccepted() {
        for (String v : new String[] {"8.8", "8.8-rc-1", "8.14.3", "9.0", "9.9.3"}) {
            assertDoesNotThrow(() -> IngotSettingsPlugin.requireGradle(GradleVersion.version(v), "8.8"), v);
        }
    }
}
