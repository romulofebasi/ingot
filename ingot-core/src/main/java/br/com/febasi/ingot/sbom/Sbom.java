package br.com.febasi.ingot.sbom;

import br.com.febasi.ingot.json.Json;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/**
 * CycloneDX 1.6 and SPDX 2.3 JSON documents of an {@link Inventory} (docs/sbom.md). The output
 * is a function of the inventory, the tool version and the timestamp: the serial number and
 * the SPDX document namespace are UUIDs derived from the rest of the document, so the same lock
 * at the same timestamp always gives the same bytes.
 */
public final class Sbom {
    /** The CycloneDX specification version written. */
    public static final String CYCLONEDX_VERSION = "1.6";
    /** The SPDX specification version written. */
    public static final String SPDX_VERSION = "SPDX-2.3";

    private static final String SERIAL_PLACEHOLDER = "urn:uuid:00000000-0000-0000-0000-000000000000";
    /** RFC 9562 name space for URLs, the namespace of the version 5 UUIDs. */
    private static final UUID URL_NAMESPACE = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8");

    private Sbom() {}

    /** The timestamp both formats write: UTC, whole seconds. */
    public static String timestamp(Instant instant) {
        return DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS));
    }

    /** The CycloneDX 1.6 JSON document. */
    public static String cycloneDx(Inventory inv, String toolVersion, Instant time) {
        Map<String, Object> bom = new LinkedHashMap<>();
        bom.put("$schema", "http://cyclonedx.org/schema/bom-1.6.schema.json");
        bom.put("bomFormat", "CycloneDX");
        bom.put("specVersion", CYCLONEDX_VERSION);
        bom.put("serialNumber", SERIAL_PLACEHOLDER);
        bom.put("version", 1);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("timestamp", timestamp(time));
        metadata.put("tools", obj("components", List.of(tool(toolVersion))));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("type", "application");
        root.put("bom-ref", Inventory.ROOT_REF);
        root.put("name", inv.root().name());
        cycloneLicenses(inv.root().license()).ifPresent(l -> root.put("licenses", l));
        metadata.put("component", root);
        List<Map<String, Object>> lockProperties = new ArrayList<>();
        if (!inv.lock().inputs().isEmpty()) {
            lockProperties.add(property("ingot:lock-inputs", inv.lock().inputs()));
        }
        if (!inv.lock().maven().inputs().isEmpty()) {
            lockProperties.add(property("ingot:lock-maven-inputs", inv.lock().maven().inputs()));
        }
        if (!lockProperties.isEmpty()) {
            metadata.put("properties", lockProperties);
        }
        bom.put("metadata", metadata);

        List<Map<String, Object>> components = new ArrayList<>();
        for (Inventory.Component c : inv.components()) {
            components.add(cycloneComponent(c));
        }
        bom.put("components", components);
        bom.put("dependencies", dependencies(inv));

        String draft = Json.write(bom);
        bom.put("serialNumber", "urn:uuid:" + uuid5(draft));
        return Json.write(bom);
    }

    private static Map<String, Object> tool(String version) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("type", "application");
        t.put("name", "ingot");
        t.put("version", version);
        t.put("externalReferences", List.of(obj("type", "vcs", "url", "https://github.com/romulofebasi/ingot")));
        return t;
    }

    private static Map<String, Object> cycloneComponent(Inventory.Component c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "library");
        m.put("bom-ref", c.ref());
        if (!c.group().isEmpty()) {
            m.put("group", c.group());
        }
        m.put("name", c.name());
        m.put("version", c.version());
        m.put("scope", c.scope().label());
        if (!c.sha256().isEmpty()) {
            m.put("hashes", List.of(obj("alg", "SHA-256", "content", c.sha256())));
        }
        cycloneLicenses(c.license()).ifPresent(l -> m.put("licenses", l));
        m.put("purl", c.purl());
        if (c.git() != null && c.git().source().contains("://")) {
            m.put("externalReferences", List.of(obj("type", "vcs", "url", c.git().source())));
        }
        List<Map<String, Object>> props = new ArrayList<>();
        if (c.git() != null) {
            // The signer of ADR-0022 becomes "ingot:signer" here (docs/sbom.md#signers).
            props.add(property("ingot:commit", c.git().commit()));
            props.add(property("ingot:content-hash", c.git().contentHash()));
            if (!c.git().subdir().isEmpty()) {
                props.add(property("ingot:subdir", c.git().subdir()));
            }
            if (!c.git().tag().isEmpty()) {
                props.add(property("ingot:tag", c.git().tag()));
            }
        }
        props.add(property("ingot:kind", c.kind().label()));
        props.add(property("ingot:license-source", c.license().source()));
        props.add(property("ingot:license-status", c.license().status().label()));
        if (!c.mavenScope().isEmpty()) {
            props.add(property("ingot:maven-scope", c.mavenScope()));
        }
        for (String p : c.processorOf()) {
            props.add(property("ingot:processor-of", p));
        }
        m.put("properties", props);
        return m;
    }

    private static java.util.Optional<List<Map<String, Object>>> cycloneLicenses(License l) {
        return switch (l.status()) {
            // An expression is valid for every identifier, also those newer than the schema's enumeration.
            case SPDX -> java.util.Optional.of(List.of(obj("expression", l.spdx())));
            case UNKNOWN -> {
                List<Map<String, Object>> out = new ArrayList<>();
                for (License.Declared d : l.declared()) {
                    Map<String, Object> license = new LinkedHashMap<>();
                    license.put("name", d.label());
                    if (!d.url().isEmpty() && d.url().contains("://")) {
                        license.put("url", d.url());
                    }
                    out.add(obj("license", license));
                }
                yield java.util.Optional.of(out);
            }
            case NONE -> java.util.Optional.empty();
        };
    }

    private static List<Map<String, Object>> dependencies(Inventory inv) {
        Map<String, TreeSet<String>> out = new TreeMap<>();
        out.put(Inventory.ROOT_REF, new TreeSet<>());
        inv.components().forEach(c -> out.put(c.ref(), new TreeSet<>()));
        inv.edges().forEach(e -> out.get(e.from()).add(e.to()));
        List<Map<String, Object>> list = new ArrayList<>();
        out.forEach((ref, deps) -> {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("ref", ref);
            d.put("dependsOn", List.copyOf(deps));
            list.add(d);
        });
        return list;
    }

    /** A JSON object with its keys in the order given; Map.of would not keep an order. */
    private static Map<String, Object> obj(Object... keysAndValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            m.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> property(String name, String value) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("value", value);
        return p;
    }

    /** The SPDX 2.3 JSON document. */
    public static String spdx(Inventory inv, String toolVersion, Instant time) {
        Map<String, String> ids = new TreeMap<>();
        ids.put(Inventory.ROOT_REF, "SPDXRef-Package-root");
        for (Inventory.Component c : inv.components()) {
            ids.put(c.ref(), "SPDXRef-Package-" + idstring(c.kind().label() + "-" + c.name() + "-" + c.version()) + "-"
                    + sha256(c.ref()).substring(0, 8));
        }
        Map<String, Map<String, Object>> extracted = new TreeMap<>();
        Function<License, String> declared = l -> spdxLicense(l, extracted);

        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("spdxVersion", SPDX_VERSION);
        doc.put("dataLicense", "CC0-1.0");
        doc.put("SPDXID", "SPDXRef-DOCUMENT");
        doc.put("name", inv.root().name());
        doc.put("documentNamespace", "");
        Map<String, Object> creation = new LinkedHashMap<>();
        creation.put("created", timestamp(time));
        creation.put("creators", List.of("Tool: ingot-" + toolVersion));
        creation.put("licenseListVersion", listVersion());
        doc.put("creationInfo", creation);
        doc.put("documentDescribes", List.of("SPDXRef-Package-root"));

        List<Map<String, Object>> packages = new ArrayList<>();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("SPDXID", "SPDXRef-Package-root");
        root.put("name", inv.root().name());
        root.put("downloadLocation", "NOASSERTION");
        root.put("filesAnalyzed", false);
        root.put("licenseConcluded", "NOASSERTION");
        root.put("licenseDeclared", declared.apply(inv.root().license()));
        root.put("copyrightText", "NOASSERTION");
        root.put("primaryPackagePurpose", "APPLICATION");
        packages.add(root);
        for (Inventory.Component c : inv.components()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("SPDXID", ids.get(c.ref()));
            p.put("name", c.kind() == Inventory.Kind.GIT ? c.name() : c.group() + ":" + c.name());
            p.put("versionInfo", c.version());
            p.put("downloadLocation", c.git() != null && c.git().source().contains("://")
                    ? "git+" + c.git().source() + "@" + c.git().commit() + (c.git().subdir().isEmpty() ? "" : "#" + c.git().subdir())
                    : "NOASSERTION");
            p.put("filesAnalyzed", false);
            if (!c.sha256().isEmpty()) {
                p.put("checksums", List.of(obj("algorithm", "SHA256", "checksumValue", c.sha256())));
            }
            p.put("licenseConcluded", "NOASSERTION");
            p.put("licenseDeclared", declared.apply(c.license()));
            p.put("copyrightText", "NOASSERTION");
            if (c.git() != null) {
                p.put("sourceInfo", "git commit " + c.git().commit() + (c.git().tag().isEmpty() ? "" : ", tag " + c.git().tag())
                        + ", content hash " + c.git().contentHash() + " (docs/lockfile.md#the-content-hash)");
            } else if (c.kind() == Inventory.Kind.DECLARED) {
                p.put("comment", "Declared in ingot.toml and resolved by the build tool, not pinned in ingot.lock;"
                        + " the version is the declared one and there is no hash.");
            }
            p.put("externalRefs", List.of(obj("referenceCategory", "PACKAGE-MANAGER", "referenceType", "purl",
                    "referenceLocator", c.purl())));
            p.put("primaryPackagePurpose", "LIBRARY");
            packages.add(p);
        }
        if (!extracted.isEmpty()) {
            doc.put("hasExtractedLicensingInfos", List.copyOf(extracted.values()));
        }
        doc.put("packages", packages);

        record Rel(String element, String type, String related) {}
        TreeSet<Rel> rels = new TreeSet<>(java.util.Comparator.comparing(Rel::element).thenComparing(Rel::type)
                .thenComparing(Rel::related));
        rels.add(new Rel("SPDXRef-DOCUMENT", "DESCRIBES", "SPDXRef-Package-root"));
        for (Inventory.Edge e : inv.edges()) {
            String from = ids.get(e.from());
            String to = ids.get(e.to());
            switch (e.relation()) {
                case COMPILE, MAVEN -> rels.add(new Rel(from, "DEPENDS_ON", to));
                case COMPILE_ONLY -> rels.add(new Rel(to, "PROVIDED_DEPENDENCY_OF", from));
                case RUNTIME_ONLY -> rels.add(new Rel(to, "RUNTIME_DEPENDENCY_OF", from));
                case OPTIONAL -> rels.add(new Rel(to, "OPTIONAL_DEPENDENCY_OF", from));
                case DEV -> rels.add(new Rel(to, "TEST_DEPENDENCY_OF", from));
                case PROCESSOR -> rels.add(new Rel(to, "BUILD_TOOL_OF", from));
            }
        }
        List<Map<String, Object>> relationships = new ArrayList<>();
        for (Rel r : rels) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("spdxElementId", r.element());
            m.put("relationshipType", r.type());
            m.put("relatedSpdxElement", r.related());
            relationships.add(m);
        }
        doc.put("relationships", relationships);

        String draft = Json.write(doc);
        doc.put("documentNamespace", "https://spdx.org/spdxdocs/" + idstring(inv.root().name()) + "-" + uuid5(draft));
        return Json.write(doc);
    }

    /** {@code licenseDeclared}: the expression, a {@code LicenseRef-} per unknown license joined with OR, or NOASSERTION. */
    private static String spdxLicense(License l, Map<String, Map<String, Object>> extracted) {
        return switch (l.status()) {
            case SPDX -> {
                // A LicenseRef of the manifest must be defined in the document (SPDX 2.3, 10.1).
                l.expression().ifPresent(e -> refs(e).forEach(ref -> {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("licenseId", ref);
                    info.put("extractedText", "Declared as " + ref + " in the " + l.source() + "; the license text is not included.");
                    info.put("name", ref);
                    extracted.putIfAbsent(ref, info);
                }));
                yield l.spdx();
            }
            case NONE -> "NOASSERTION";
            case UNKNOWN -> {
                List<String> refs = new ArrayList<>();
                for (License.Declared d : l.declared()) {
                    String ref = "LicenseRef-" + idstring(d.label()) + "-" + sha256(d.name() + "\n" + d.url()).substring(0, 8);
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("licenseId", ref);
                    info.put("extractedText", "Declared as \"" + d.label() + "\"" + (d.url().isEmpty() || d.label().equals(d.url())
                            ? "" : " (" + d.url() + ")") + " in the " + l.source() + "; the license text is not included.");
                    info.put("name", d.label());
                    extracted.put(ref, info);
                    refs.add(ref);
                }
                yield String.join(" OR ", new TreeSet<>(refs));
            }
        };
    }

    /** The {@code LicenseRef-} identifiers of this document in {@code e}; a {@code DocumentRef-} names another document. */
    private static List<String> refs(LicenseExpression e) {
        // An instanceof chain, not a pattern switch: the core compiles for Java 17 (ADR-0031).
        if (e instanceof LicenseExpression.Id id) {
            return id.license().startsWith("LicenseRef-") ? List.of(id.license()) : List.of();
        }
        if (e instanceof LicenseExpression.And a) {
            return a.parts().stream().flatMap(p -> refs(p).stream()).toList();
        }
        return ((LicenseExpression.Or) e).parts().stream().flatMap(p -> refs(p).stream()).toList();
    }

    private static String listVersion() {
        String v = SpdxLicenseList.get().version();
        // SPDX 2.3 wants major.minor.
        String[] p = v.split("\\.");
        return p.length >= 2 ? p[0] + "." + p[1] : v;
    }

    /** {@code s} with every character outside {@code [A-Za-z0-9.-]} replaced by {@code -}, as SPDX identifiers allow. */
    static String idstring(String s) {
        String out = s.replaceAll("[^A-Za-z0-9.-]+", "-").replaceAll("^-+|-+$", "");
        return out.isEmpty() ? "unnamed" : out;
    }

    static String sha256(String s) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A version 5 UUID (RFC 9562) of {@code content} in the URL name space. */
    static UUID uuid5(String content) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            ByteBuffer ns = ByteBuffer.allocate(16);
            ns.putLong(URL_NAMESPACE.getMostSignificantBits()).putLong(URL_NAMESPACE.getLeastSignificantBits());
            sha1.update(ns.array());
            byte[] h = sha1.digest(content.getBytes(StandardCharsets.UTF_8));
            h[6] = (byte) ((h[6] & 0x0f) | 0x50);
            h[8] = (byte) ((h[8] & 0x3f) | 0x80);
            ByteBuffer b = ByteBuffer.wrap(h, 0, 16);
            return new UUID(b.getLong(), b.getLong());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
