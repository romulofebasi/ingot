package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * ADR-0017: the POM and the Gradle module metadata of a compiled package carry the kind of
 * each dependency, so Gradle and Maven apply the transitivity rules themselves. Both documents
 * are parsed as their readers parse them.
 */
class MavenMetadataTest {
    private static Output output(List<String> kinds) {
        return new Output("k".repeat(64), "example.com/acme/lib", "1.0.0", "a".repeat(40), "example.com.acme", "lib", "25",
                Path.of("/src/lib"),
                List.of("example.com.acme:api:4.0.0", "example.com.acme:binding:1.0.0", "example.com.acme:plugin:2.0.0",
                        "example.com.acme:shared:1.0.0", "org.slf4j:slf4j-simple:2.0.16"),
                List.of(), List.of(), List.of(), "JDK", kinds);
    }

    private static final List<String> KINDS = List.of("compile-only example.com.acme:api:4.0.0",
            "runtime-only example.com.acme:binding:1.0.0", "optional example.com.acme:plugin:2.0.0",
            "runtime-only org.slf4j:slf4j-simple:2.0.16");

    /** artifactId to "scope" or "scope optional", as Maven reads the POM. */
    private static Map<String, String> pomScopes(Output o) throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(MavenMetadata.pom(o).getBytes(StandardCharsets.UTF_8)));
        Map<String, String> out = new TreeMap<>();
        NodeList deps = doc.getElementsByTagName("dependency");
        for (int i = 0; i < deps.getLength(); i++) {
            Element d = (Element) deps.item(i);
            String scope = text(d, "scope", "compile");
            String optional = text(d, "optional", "false");
            out.put(text(d, "artifactId", null), scope + (optional.equals("true") ? " optional" : ""));
        }
        return out;
    }

    private static String text(Element e, String name, String fallback) {
        NodeList l = e.getElementsByTagName(name);
        return l.getLength() == 0 ? fallback : l.item(0).getTextContent();
    }

    /** The modules each variant of the Gradle module metadata depends on. */
    private static Map<String, List<String>> variants(Output o) throws Exception {
        JsonNode module = new ObjectMapper().readTree(MavenMetadata.module(o, new JavaCompilation.Jars(new byte[1], new byte[1])));
        Map<String, List<String>> out = new TreeMap<>();
        for (JsonNode v : module.get("variants")) {
            List<String> deps = new ArrayList<>();
            if (v.has("dependencies")) {
                v.get("dependencies").forEach(d -> deps.add(d.get("module").asText()));
            }
            out.put(v.get("name").asText(), deps);
        }
        return out;
    }

    @Test
    void thePomMapsKindsToMavenScopes() throws Exception {
        assertEquals(Map.of("api", "provided", "binding", "runtime", "plugin", "compile optional", "shared", "compile",
                "slf4j-simple", "runtime"), pomScopes(output(KINDS)));
    }

    @Test
    void theModuleMetadataListsCompileDependenciesInApiAndRuntimeOnesInRuntimeElements() throws Exception {
        Map<String, List<String>> v = variants(output(KINDS));

        assertEquals(List.of("shared"), v.get("apiElements"), "consumers compile against compile dependencies only");
        assertEquals(List.of("binding", "shared", "slf4j-simple"), v.get("runtimeElements"),
                "consumers run with compile and runtime-only dependencies, never compile-only or optional ones");
        assertEquals(List.of(), v.get("sourcesElements"));
    }

    @Test
    void withoutKindsEveryDependencyIsCompileInBothDocuments() throws Exception {
        Output plain = output(List.of());
        List<String> all = List.of("api", "binding", "plugin", "shared", "slf4j-simple");

        assertEquals(all, variants(plain).get("apiElements"));
        assertEquals(all, variants(plain).get("runtimeElements"));
        pomScopes(plain).values().forEach(s -> assertEquals("compile", s));
    }

    @Test
    void theRecordKeepsTheKinds() {
        Output o = output(KINDS);
        assertEquals(o, Output.decode(o.encode()));
        assertEquals(o.kinds(), Output.decode(o.encode()).kinds());
    }
}
