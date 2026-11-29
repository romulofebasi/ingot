package br.com.febasi.ingot.resolve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.PackageRef;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResolutionTest {
    private static final Manifest ROOT = ManifestParser.parse("ingot.toml", """
            [package]
            name = "billing"
            [dependencies]
            "github.com/acme/money-fork" = "1.0.0"
            "maven:com.acme:money" = "2.3.0"
            "maven:org.slf4j:slf4j-api" = "2.0.16"
            [dev-dependencies]
            "maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
            """);

    private static ResolvedPackage pkg(String path, String version, String toml) {
        Manifest m = ManifestParser.parse(path + "/ingot.toml", toml);
        String commit = Integer.toHexString(path.hashCode()) + "0".repeat(40);
        return new ResolvedPackage(new PackageRef(path, "https://" + path + ".git"), version,
                ResolvedPackage.REVISION.equals(version) ? null : "v" + version, commit.substring(0, 40), m, List.of());
    }

    private static ResolvedPackage fork(String path, String version) {
        return pkg(path, version, """
                [package]
                name = "money-fork"
                provides = ["maven:com.acme:money"]
                """);
    }

    private static ResolvedPackage ledger() {
        return pkg("github.com/acme/ledger", "0.4.0", """
                [package]
                name = "ledger"
                [dependencies]
                "maven:com.acme:money" = "1.9.0"
                "maven:com.google.guava:guava" = "33.3.1-jre"
                """);
    }

    @Test
    void aProvidedCoordinateMapsToItsPackageAndIsNoLongerPassedThrough() {
        Resolution res = new Resolution(ROOT, List.of(fork("github.com/acme/money-fork", "1.0.0"), ledger()));

        assertEquals(Map.of("com.acme:money", "github.com/acme/money-fork"), res.providers());
        assertEquals(Optional.of("github.com/acme/money-fork"), res.providerOf("com.acme:money"));
        assertEquals(Optional.empty(), res.providerOf("org.slf4j:slf4j-api"));
        // Both the root's and the ledger's request for com.acme:money are replaced by the fork.
        assertEquals(Set.of("org.slf4j:slf4j-api:2.0.16", "org.junit.jupiter:junit-jupiter:5.11.4", "com.google.guava:guava:33.3.1-jre"),
                res.mavenCoordinates());
    }

    @Test
    void withoutAProviderEveryCoordinateIsPassedThrough() {
        Resolution res = new Resolution(ROOT, List.of(ledger()));

        assertEquals(Map.of(), res.providers());
        assertEquals(Set.of("com.acme:money:2.3.0", "org.slf4j:slf4j-api:2.0.16", "org.junit.jupiter:junit-jupiter:5.11.4",
                "com.acme:money:1.9.0", "com.google.guava:guava:33.3.1-jre"), res.mavenCoordinates());
    }

    @Test
    void twoPackagesThatProvideTheSameCoordinateAreAConflictThatNamesBoth() {
        IngotException e = assertThrows(IngotException.class, () -> new Resolution(ROOT,
                List.of(fork("github.com/acme/money-fork", "1.0.0"), fork("github.com/other/money-fork", "rev"))));

        String other = Integer.toHexString("github.com/other/money-fork".hashCode()) + "0".repeat(40);
        assertEquals("maven:com.acme:money is provided by two packages of the build list, github.com/acme/money-fork@1.0.0"
                + " and github.com/other/money-fork@" + other.substring(0, 12) + ", and the class path can hold only one of them."
                + "\nKeep one of them in the graph, or remove maven:com.acme:money from the provides of the other.", e.getMessage());
    }

    @Test
    void aPackageCannotProvideAnArtifactItDependsOn() {
        ResolvedPackage selfish = pkg("github.com/acme/money-fork", "1.0.0", """
                [package]
                name = "money-fork"
                provides = ["maven:com.acme:money"]
                [dependencies]
                "maven:com.acme:money" = "1.0.0"
                """);

        IngotException e = assertThrows(IngotException.class, () -> new Resolution(ROOT, List.of(selfish)));

        assertEquals("github.com/acme/money-fork@1.0.0 provides maven:com.acme:money and also depends on it;"
                + " a package cannot replace an artifact it requires."
                + "\nRemove maven:com.acme:money from its [dependencies] or from its provides.", e.getMessage());
    }

    @Test
    void aPackageThatListsACoordinateTwiceIsNotAConflict() {
        ResolvedPackage twice = pkg("github.com/acme/money-fork", "1.0.0", """
                [package]
                name = "money-fork"
                provides = ["maven:com.acme:money", "maven:com.acme:money"]
                """);

        assertEquals(Map.of("com.acme:money", "github.com/acme/money-fork"), new Resolution(ROOT, List.of(twice)).providers());
    }
}
