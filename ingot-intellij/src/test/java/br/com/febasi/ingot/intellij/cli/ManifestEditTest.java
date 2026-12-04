package br.com.febasi.ingot.intellij.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ManifestEditTest {
    @Test
    public void appendsToTheDependenciesTableKeepingEverythingElse() {
        String before = """
                [package]
                name = "billing"

                [dependencies]
                "github.com/acme/decimal-java" = "0.9.0" # pinned by the team
                # a comment at the end of the table

                [dev-dependencies]
                "maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
                """;
        String after = ManifestEdit.addDependency(before, "github.com/acme/money-java", "1.4.2");
        assertEquals("""
                [package]
                name = "billing"

                [dependencies]
                "github.com/acme/decimal-java" = "0.9.0" # pinned by the team
                "github.com/acme/money-java" = "1.4.2"
                # a comment at the end of the table

                [dev-dependencies]
                "maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
                """, after);
    }

    @Test
    public void createsTheTableWhenTheManifestHasNone() {
        assertEquals("[package]\nname = \"billing\"\n\n[dependencies]\n\"github.com/acme/mono/lib\" = \"1.2.0-rc.1\"\n",
                ManifestEdit.addDependency("[package]\nname = \"billing\"", "github.com/acme/mono/lib", "1.2.0-rc.1"));
    }

    @Test
    public void keepsWindowsLineEnds() {
        assertEquals("[dependencies]\r\n\"github.com/a/b\" = \"1.0.0\"\r\n",
                ManifestEdit.addDependency("[dependencies]\r\n", "github.com/a/b", "1.0.0"));
    }

    @Test
    public void refusesADependencyTheTableAlreadyDeclares() {
        String text = "[dependencies]\n'github.com/acme/money-java' = { version = \"1.0.0\" }\n";
        assertThrows(IllegalArgumentException.class, () -> ManifestEdit.addDependency(text, "github.com/acme/money-java", "1.4.2"));
    }

    @Test
    public void refusesManifestsThatSpellDependenciesAnotherWay() {
        // Appending a [dependencies] table to any of these would declare the table twice.
        String inline = "dependencies = { \"github.com/acme/decimal-java\" = \"0.9.0\" }\n\n[package]\nname = \"billing\"\n";
        String dotted = "dependencies.\"github.com/acme/decimal-java\" = \"0.9.0\"\n\n[package]\nname = \"billing\"\n";
        String subtable = "[package]\nname = \"billing\"\n\n[dependencies.\"github.com/acme/decimal-java\"]\nversion = \"0.9.0\"\n";
        for (String[] c : new String[][] {{inline, "inline table"}, {dotted, "dotted keys"}, {subtable, "[dependencies.<path>]"}}) {
            IllegalArgumentException e = assertThrows(c[0], IllegalArgumentException.class,
                    () -> ManifestEdit.addDependency(c[0], "github.com/acme/money-java", "1.4.2"));
            assertTrue(e.getMessage(), e.getMessage().contains(c[1]));
            assertTrue(e.getMessage(), e.getMessage().contains("\"github.com/acme/money-java\" = \"1.4.2\""));
        }
        // Keys that only look alike are not a second spelling.
        String fine = "[package]\nname = \"billing\"\ndescription = \"dependencies = none\"\n\n[dev-dependencies]\n";
        assertTrue(ManifestEdit.addDependency(fine, "github.com/a/b", "1.0.0").endsWith("[dependencies]\n\"github.com/a/b\" = \"1.0.0\"\n"));
        String devInline = "dev-dependencies = {}\n";
        assertTrue(ManifestEdit.addDependency(devInline, "github.com/a/b", "1.0.0").contains("[dependencies]"));
    }

    @Test
    public void refusesValuesThatAreNotAPackagePathOrAVersion() {
        // A value that would break out of the quoted key or add a table never reaches the file.
        for (String path : new String[] {"github.com/a/b\" = \"1.0.0\"\n[evil", "https://github.com/a/b", "github.com/../b",
                "github.com", "localhost/a", "maven:com.acme:money", "", "github.com/a b"}) {
            assertNotNull(path, ManifestEdit.pathProblem(path));
            assertThrows(path, IllegalArgumentException.class, () -> ManifestEdit.addDependency("", path, "1.0.0"));
        }
        assertNull(ManifestEdit.pathProblem("github.com/acme/money-java"));
        for (String version : new String[] {"1.0", "v1.0.0", "1.0.0\"\n", "01.0.0", "latest"}) {
            assertThrows(version, IllegalArgumentException.class, () -> ManifestEdit.addDependency("", "github.com/a/b", version));
        }
    }
}
