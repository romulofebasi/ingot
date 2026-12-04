package br.com.febasi.ingot.intellij.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import br.com.febasi.ingot.intellij.cli.IngotModel.GitPackage;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Reading the CLI's JSON contracts: ingot.model/1, ingot.why/1 and ingot.outdated/1. */
public class ReportsTest {
    @Test
    public void readsTheModel() {
        IngotModel m = IngotModel.parse(Fixtures.read("model.json"));
        assertEquals("billing", m.root().name());
        assertEquals(List.of("github.com/acme/money-java", "github.com/acme/mono/lib"), m.root().dependencies());
        assertEquals(List.of("github.com/acme/test-kit"), m.root().devDependencies());
        assertEquals("github.com/acme/money-java", m.root().maven().get(1).providedBy());
        assertNull(m.root().maven().get(0).providedBy());

        GitPackage money = m.find("github.com/acme/money-java").orElseThrow();
        assertEquals("1.4.2", money.version());
        assertEquals("v1.4.2", money.tag());
        assertEquals("a91f3c0b2d4e", money.shortCommit());
        assertEquals("https://github.com/acme/money-java.git", money.source());
        assertEquals(Map.of("github.com/acme/servlet-api", "compile-only"), money.dependencyKinds());
        assertEquals("runtime-only", money.maven().getFirst().kind());
        assertEquals(List.of("maven:com.acme:money"), money.provides());

        assertEquals("lib", m.find("github.com/acme/mono/lib").orElseThrow().subdir());
        assertEquals(5, m.packages().size());
        assertEquals("billing-api", m.member("github.com/acme/billing/api").orElseThrow().name());
    }

    @Test
    public void refusesAnotherSchemaOrAMalformedModel() {
        String model = Fixtures.read("model.json");
        assertThrows(Json.JsonException.class, () -> IngotModel.parse(model.replace("ingot.model/1", "ingot.model/2")));
        assertThrows(Json.JsonException.class, () -> IngotModel.parse("{\"schema\": \"ingot.model/1\"}"));
        assertThrows(Json.JsonException.class, () -> IngotModel.parse(model.replace("\"version\": \"1.4.2\"", "\"version\": 142")));
        assertThrows(Json.JsonException.class, () -> IngotModel.parse("error: no ingot.toml here"));
    }

    @Test
    public void readsWhyAndDescribesTheChain() {
        WhyReport w = WhyReport.parse(Fixtures.read("why.json"));
        assertEquals("selected", w.status());
        assertEquals("0.9.0", w.version());
        assertEquals(2, w.chain().size());
        assertEquals("root", w.chain().get(0).who());
        assertEquals("github.com/acme/money-java@1.4.2", w.chain().get(1).who());
        assertEquals("ingot.toml:7", w.chain().get(0).where());
        String text = w.describe();
        assertTrue(text, text.startsWith("github.com/acme/decimal-java: selected at 0.9.0\n"));
        assertTrue(text, text.contains("github.com/acme/money-java@1.4.2 requires github.com/acme/decimal-java 0.9.0 (decisive)"));
        assertFalse(text, text.contains("out of date"));
        assertTrue(WhyReport.parse(Fixtures.read("why.json").replace("\"current\"", "\"stale\"")).describe().contains("out of date"));
    }

    @Test
    public void readsOutdatedWithDriftAndUpdates() {
        OutdatedReport r = OutdatedReport.parse(Fixtures.read("outdated.json"));
        assertEquals(3, r.packages().size());
        assertEquals(List.of("github.com/acme/decimal-java"), r.drifted().stream().map(OutdatedReport.Entry::path).toList());
        OutdatedReport.Entry money = r.find("github.com/acme/money-java").orElseThrow();
        assertEquals("1.5.0 available, new major 2.0.0", money.summary());
        assertEquals("tag v0.9.0 moved at the host", r.find("github.com/acme/decimal-java").orElseThrow().summary());
        assertFalse(r.find("github.com/acme/test-kit").orElseThrow().notable());
    }
}
