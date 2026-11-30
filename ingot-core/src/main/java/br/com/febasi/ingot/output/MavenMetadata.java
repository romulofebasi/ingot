package br.com.febasi.ingot.output;

import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.manifest.DependencyKind;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The POM and the Gradle module metadata of an output, so a build tool reads a compiled
 * package like any published library: its dependencies (other packages by module coordinate
 * and version, Maven artifacts as declared) come with it with the scope of their kind, its {@code org.gradle.jvm.version}
 * is its {@code --release}, as in source mode, and its sources jar is a documentation variant.
 */
final class MavenMetadata {
    private MavenMetadata() {}

    static String pom(Output o) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<project xmlns=\"http://maven.apache.org/POM/4.0.0\"")
                .append(" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"")
                .append(" xsi:schemaLocation=\"http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd\">\n");
        // Gradle reads the .module file next to a POM only when the POM carries this marker.
        sb.append("  <!-- do_not_remove: published-with-gradle-metadata -->\n");
        sb.append("  <modelVersion>4.0.0</modelVersion>\n");
        element(sb, "  ", "groupId", o.group());
        element(sb, "  ", "artifactId", o.name());
        element(sb, "  ", "version", o.version());
        element(sb, "  ", "description", o.path() + " " + o.version() + " (" + o.commit() + "), compiled by Ingot");
        if (!o.dependencies().isEmpty()) {
            sb.append("  <dependencies>\n");
            for (String d : o.dependencies()) {
                String[] gav = d.split(":", 3);
                sb.append("    <dependency>\n");
                element(sb, "      ", "groupId", gav[0]);
                element(sb, "      ", "artifactId", gav[1]);
                element(sb, "      ", "version", gav[2]);
                DependencyKind kind = o.kindOf(d);
                element(sb, "      ", "scope", scope(kind));
                if (kind.optional()) {
                    element(sb, "      ", "optional", "true");
                }
                sb.append("    </dependency>\n");
            }
            sb.append("  </dependencies>\n");
        }
        sb.append("</project>\n");
        return sb.toString();
    }

    /**
     * The Maven scope of a kind (ADR-0017): {@code provided} and {@code <optional>} are not
     * inherited by consumers, {@code runtime} is inherited for running only.
     */
    static String scope(DependencyKind kind) {
        return switch (kind) {
            case COMPILE, OPTIONAL -> "compile";
            case COMPILE_ONLY -> "provided";
            case RUNTIME_ONLY -> "runtime";
        };
    }

    private static void element(StringBuilder sb, String indent, String name, String value) {
        sb.append(indent).append('<').append(name).append('>').append(xml(value)).append("</").append(name).append(">\n");
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String module(Output o, JavaCompilation.Jars jars) {
        Map<String, Object> component = new LinkedHashMap<>();
        component.put("group", o.group());
        component.put("module", o.name());
        component.put("version", o.version());
        component.put("attributes", Map.of("org.gradle.status", "release"));
        // Consumers compile against the dependencies a package exports to compiles and run with
        // those it exports to runs (ADR-0017); without kinds both variants list every dependency.
        List<Object> api = new ArrayList<>();
        List<Object> runtime = new ArrayList<>();
        for (String d : o.dependencies()) {
            String[] gav = d.split(":", 3);
            Map<String, Object> dep = new LinkedHashMap<>();
            dep.put("group", gav[0]);
            dep.put("module", gav[1]);
            dep.put("version", Map.of("requires", gav[2]));
            DependencyKind kind = o.kindOf(d);
            if (kind.exportsCompile()) {
                api.add(dep);
            }
            if (kind.exportsRuntime()) {
                runtime.add(dep);
            }
        }
        String jar = o.name() + "-" + o.version() + ".jar";
        String sources = o.name() + "-" + o.version() + "-sources.jar";
        List<Object> variants = new ArrayList<>();
        variants.add(variant("apiElements", library(o, "java-api"), api, file(jar, jars.jar())));
        variants.add(variant("runtimeElements", library(o, "java-runtime"), runtime, file(jar, jars.jar())));
        Map<String, Object> docs = new LinkedHashMap<>();
        docs.put("org.gradle.category", "documentation");
        docs.put("org.gradle.dependency.bundling", "external");
        docs.put("org.gradle.docstype", "sources");
        docs.put("org.gradle.usage", "java-runtime");
        variants.add(variant("sourcesElements", docs, List.of(), file(sources, jars.sources())));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("formatVersion", "1.1");
        root.put("component", component);
        root.put("variants", variants);
        return Json.write(root);
    }

    private static Map<String, Object> library(Output o, String usage) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("org.gradle.category", "library");
        a.put("org.gradle.dependency.bundling", "external");
        a.put("org.gradle.jvm.version", Integer.parseInt(o.release()));
        a.put("org.gradle.libraryelements", "jar");
        a.put("org.gradle.usage", usage);
        return a;
    }

    private static Map<String, Object> variant(String name, Map<String, Object> attributes, List<Object> dependencies,
            Map<String, Object> file) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("attributes", attributes);
        if (!dependencies.isEmpty()) {
            v.put("dependencies", dependencies);
        }
        v.put("files", List.of(file));
        return v;
    }

    private static Map<String, Object> file(String name, byte[] content) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("name", name);
        f.put("url", name);
        f.put("size", content.length);
        f.put("sha512", hex("SHA-512", content));
        f.put("sha256", hex("SHA-256", content));
        f.put("sha1", hex("SHA-1", content));
        f.put("md5", hex("MD5", content));
        return f;
    }

    private static String hex(String algorithm, byte[] content) {
        return HexFormat.of().formatHex(OutputCache.digest(algorithm, content));
    }
}
