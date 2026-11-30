package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class IngotBuildTest {
    private static IngotBuild.Package pkg(String path, String name, List<String> deps, List<String> maven) {
        return new IngotBuild.Package(path, name, "1.0.0", "a".repeat(40), "/cache/src/" + path + "@1.0.0", "21", deps, maven, List.of());
    }

    @Test
    void theEncodedBuildListDecodesToTheSamePackages() {
        IngotBuild build = new IngotBuild(List.of(
                pkg("github.com/acme/money-java", "money-java", List.of("github.com/acme/decimal-java"),
                        List.of("org.slf4j:slf4j-api:[2.0, 3.0)")),
                new IngotBuild.Package("github.com/acme/decimal-java", "decimal-java", "0.9.0", "b".repeat(40), "/cache/src/d", "25",
                        List.of(), List.of(), List.of("com.acme:decimal", "com.acme:decimal-core"), IngotBuild.BINARY,
                        "/home/.ingot/build/0a1b/repo", ""),
                new IngotBuild.Package("github.com/acme/ledger", "ledger", "0.4.0", "c".repeat(40), "/cache/src/l", "25",
                        List.of(), List.of("com.acme:helper:1.0.0"), List.of(), IngotBuild.PENDING, "", "c2NoZW1h")));

        IngotBuild decoded = IngotBuild.decode(build.encode());

        assertEquals(build.packages(), decoded.packages());
        assertEquals(List.of("github.com/acme/money-java", "github.com/acme/ledger"),
                decoded.projects().stream().map(IngotBuild.Package::path).toList(), "a binary package is not a project");
        assertEquals(IngotBuild.decode("").packages(), List.of());
    }

    @Test
    void projectsAreNamedAfterThePackageAndByPathWhenNamesCollide() {
        IngotBuild build = new IngotBuild(List.of(
                pkg("github.com/a/util", "util", List.of(), List.of()),
                pkg("gitlab.com/b/util", "util", List.of(), List.of()),
                pkg("github.com/acme/money-java", "money-java", List.of(), List.of())));

        assertEquals(":ingot:github-com-a-util", build.projectPath("github.com/a/util"));
        assertEquals(":ingot:gitlab-com-b-util", build.projectPath("gitlab.com/b/util"));
        assertEquals(":ingot:money-java", build.projectPath("github.com/acme/money-java"));
    }

    @Test
    void theCoordinateOfAPathKeepsTheLastSegmentAsTheName() {
        assertEquals("github.com.acme:money-java", IngotBuild.coordinate("github.com/acme/money-java"));
        assertEquals("gitlab.com.group.sub:lib", IngotBuild.coordinate("gitlab.com/group/sub/lib"));
    }

    @Test
    void aValueThatWouldBreakTheEncodingIsRefused() {
        IngotBuild build = new IngotBuild(List.of(new IngotBuild.Package("github.com/a/b", "b", "1.0.0", "c", "/odd\tdir", "25",
                List.of(), List.of(), List.of())));

        assertThrows(IllegalArgumentException.class, build::encode);
    }
}
