package br.com.febasi.ingot.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VersionTest {
    @Test
    void ordersByTheSemverSpecificationExample() {
        // SemVer 2.0.0, section 11.
        List<String> expected = List.of("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2",
                "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.0.1", "1.1.0", "2.0.0", "10.0.0");
        List<Version> shuffled = new ArrayList<>(expected.stream().map(Version::parse).toList());
        Collections.reverse(shuffled);
        Collections.shuffle(shuffled, new java.util.Random(7));
        Collections.sort(shuffled);
        assertEquals(expected, shuffled.stream().map(Version::toString).toList());
    }

    @Test
    void ignoresBuildMetadataForPrecedence() {
        assertEquals(Version.parse("1.0.0+a"), Version.parse("1.0.0+b"));
        assertEquals("1.0.0+a", Version.parse("1.0.0+a").toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.4", "01.4.0", "1.4.0-", "1.4.0-01", "v1.4.0", " 1.4.0", "1.4.0.1", ""})
    void rejectsInvalidVersions(String text) {
        assertTrue(Version.tryParse(text).isEmpty(), text);
    }

    @Test
    void readsOnlyVTags() {
        assertEquals(Optional.of(Version.parse("1.4.0")), Version.fromTag("v1.4.0"));
        assertTrue(Version.fromTag("1.4.0").isEmpty());
        assertTrue(Version.fromTag("release-1").isEmpty());
        assertEquals("v1.5.0-rc.1", Version.parse("1.5.0-rc.1").tag());
    }

    @Test
    void knowsPreReleases() {
        assertTrue(Version.parse("1.0.0-rc.1").isPreRelease());
        assertFalse(Version.parse("1.0.0").isPreRelease());
    }
}
