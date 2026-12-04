package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.toml.TomlException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * ING-19 (ADR-0027): the statement a signed tag makes about a prebuilt jar, how ingot.lock
 * records it, and when an asset may stand for the output binary mode would compile.
 */
class PrebuiltTest {
    private static final String HEX = "a".repeat(64);
    private static final String SIGNER = "ssh:SHA256:" + "A".repeat(43);

    private static Output output(String path, String version, String commit, String release, List<String> closure, List<String> maven) {
        return new Output("k".repeat(64), path, version, commit, "g", path.substring(path.lastIndexOf('/') + 1), release,
                Path.of("/tmp"), List.of(), closure, List.of(), maven, "jdk");
    }

    private static Prebuilt.Statement statement(String closure) {
        return new Prebuilt.Statement("example.com/acme/money", "1.0.0", "25", OutputCache.RECIPE, closure, "sha256:" + HEX,
                "sha256:" + "b".repeat(64));
    }

    @Test
    void aStatementIsReadBackFromItsLineInATagMessage() {
        Prebuilt.Statement s = statement("sha256:" + "c".repeat(64));
        String message = "money 1.0.0\n\nFirst release.\n" + s.line() + "\n";

        assertEquals(List.of(s), Prebuilt.statements(message));
        assertEquals(List.of(), Prebuilt.statements("money 1.0.0\n\nno statement here\n"));
    }

    @Test
    void aMalformedStatementFailsInsteadOfBeingIgnored() {
        assertThrows(IngotException.class, () -> Prebuilt.statements(Prebuilt.MARKER + "example.com/acme/money 1.0.0 java=25\n"));
        assertThrows(IngotException.class, () -> Prebuilt.statements(Prebuilt.MARKER + "example.com/acme/money 1.0.0 java=25 recipe=1"
                + " closure=sha256:" + HEX + " jar=sha256:" + HEX + " sources=sha256:" + HEX + " extra=1\n"));
        assertThrows(IngotException.class, () -> Prebuilt.statements(Prebuilt.MARKER + "example.com/acme/money 1.0.0 java=25 recipe=1"
                + " closure=sha256:" + HEX + " jar=md5:" + HEX + " sources=sha256:" + HEX + "\n"));
    }

    @Test
    void assetNamesAreDerivedFromThePackageAndVersion() {
        assertEquals("money-1.0.0-ingot.jar", Prebuilt.jarName("example.com/acme/money", "1.0.0"));
        assertEquals("money-1.0.0-ingot-sources.jar", Prebuilt.sourcesName("example.com/acme/money", "1.0.0"));
    }

    @Test
    void theLockRecordsTheStatementOnlyNextToASigner() {
        Prebuilt.Statement s = statement("sha256:" + "c".repeat(64));
        LockEntry e = new LockEntry("example.com/acme/money", "1.0.0", "https://example.com/acme/money.git", "", "v1.0.0",
                "1".repeat(40), "sha256:" + HEX, List.of(), SIGNER, "", s.lockValue());
        String text = new Lockfile(List.of(e)).render();

        assertTrue(text.contains("prebuilt = \"" + s.lockValue() + "\""), text);
        assertEquals(e, Lockfile.parse("ingot.lock", text).entries().getFirst());
        assertEquals(s, Prebuilt.Statement.of(Lockfile.parse("ingot.lock", text).entries().getFirst()).orElseThrow());

        String unsigned = text.replace("signer = \"" + SIGNER + "\"\n", "");
        assertThrows(TomlException.class, () -> Lockfile.parse("ingot.lock", unsigned));
        String malformed = text.replace("recipe=", "recipe=x");
        assertThrows(TomlException.class, () -> Lockfile.parse("ingot.lock", malformed));
    }

    @Test
    void anEntryWithoutAPrebuiltJarIsWrittenAsBefore() {
        LockEntry e = new LockEntry("example.com/acme/money", "1.0.0", "https://example.com/acme/money.git", "", "v1.0.0",
                "1".repeat(40), "sha256:" + HEX, List.of(), SIGNER);
        assertFalse(new Lockfile(List.of(e)).render().contains("prebuilt"));
    }

    @Test
    void anAssetStandsOnlyForTheOutputItWasCompiledAs() {
        Output decimal = output("example.com/acme/decimal", "0.9.0", "2".repeat(40), "25", List.of(), List.of());
        Output money = output("example.com/acme/money", "1.0.0", "1".repeat(40), "25", List.of(decimal.path()), List.of());
        Map<String, Output> plan = Map.of(decimal.path(), decimal, money.path(), money);
        String closure = Prebuilt.closure(List.of(decimal.path()), plan);

        assertTrue(Prebuilt.ineligible(statement(closure), money, plan).isEmpty());

        Output newer = output("example.com/acme/decimal", "0.9.1", "3".repeat(40), "25", List.of(), List.of());
        Map<String, Output> raised = Map.of(newer.path(), newer, money.path(), money);
        assertTrue(Prebuilt.ineligible(statement(closure), money, raised).orElseThrow().contains("other versions"));

        Output java21 = output("example.com/acme/money", "1.0.0", "1".repeat(40), "21", List.of(decimal.path()), List.of());
        assertTrue(Prebuilt.ineligible(statement(closure), java21, plan).orElseThrow().contains("Java 25"));

        Output maven = output("example.com/acme/money", "1.0.0", "1".repeat(40), "25", List.of(decimal.path()), List.of("g:a:1"));
        assertTrue(Prebuilt.ineligible(statement(closure), maven, plan).orElseThrow().contains("Maven"));

        Prebuilt.Statement oldRecipe = new Prebuilt.Statement(money.path(), "1.0.0", "25", OutputCache.RECIPE + 1, closure,
                "sha256:" + HEX, "sha256:" + HEX);
        assertTrue(Prebuilt.ineligible(oldRecipe, money, plan).orElseThrow().contains("recipe"));

        Prebuilt.Statement other = new Prebuilt.Statement("example.com/acme/sibling", "1.0.0", "25", OutputCache.RECIPE, closure,
                "sha256:" + HEX, "sha256:" + HEX);
        assertTrue(Prebuilt.ineligible(other, money, plan).isPresent());
    }

    @Test
    void outputsFromAssetsAreNotPassedOnByExportUnlessAsked() {
        Output o = output("example.com/acme/money", "1.0.0", "1".repeat(40), "25", List.of(), List.of());
        assertTrue(OutputCache.foreign(o.encode() + "origin prebuilt\n"));
        assertTrue(OutputCache.foreign(o.encode() + "origin cache\n"));
        assertFalse(OutputCache.foreign(o.encode()));
    }
}
