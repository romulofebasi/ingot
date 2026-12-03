package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.sbom.Inventory;
import br.com.febasi.ingot.sbom.License;
import br.com.febasi.ingot.sbom.LicensePolicy;
import br.com.febasi.ingot.sbom.PomLicenses;
import br.com.febasi.ingot.sbom.Sbom;
import br.com.febasi.ingot.sbom.SpdxLicenseList;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * {@code ingot sbom} and {@code ingot licenses} (ING-49, docs/sbom.md): reports read from
 * {@code ingot.lock}, without contacting a git host or a Maven repository unless asked to.
 */
final class SbomCommand {
    /** {@code ingot licenses --policy}: the report is complete and the policy is violated. */
    static final int VIOLATION = 3;
    /** The JSON format of {@code ingot licenses --json}. */
    static final String LICENSES_SCHEMA = "ingot.licenses/1";

    private final PrintStream out;
    private final PrintStream err;
    private final Map<String, String> env;
    private final Path home;
    private final Function<Path, Workspace> workspaces;
    private final String version;

    SbomCommand(PrintStream out, PrintStream err, Map<String, String> env, Path home, Function<Path, Workspace> workspaces,
            String version) {
        this.out = out;
        this.err = err;
        this.env = env;
        this.home = home;
        this.workspaces = workspaces;
        this.version = version;
    }

    /** A usage error: Main prints it with the usage hint and exits with 2. */
    static final class Usage extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Usage(String message) {
            super(message);
        }
    }

    int sbom(Path dir, List<String> args) {
        List<String> rest = new ArrayList<>(args);
        String format = value(rest, "--format");
        String output = value(rest, "--output");
        String stamp = value(rest, "--timestamp");
        Set<String> options = new HashSet<>(rest);
        only(options, "sbom", "--refresh");
        format = format == null ? "cyclonedx" : format;
        if (!format.equals("cyclonedx") && !format.equals("spdx")) {
            throw new Usage("--format must be cyclonedx or spdx");
        }
        Instant time = timestamp(stamp);
        Inventory inv = inventory(dir, options.contains("--refresh"));
        String doc = format.equals("cyclonedx") ? Sbom.cycloneDx(inv, version, time) : Sbom.spdx(inv, version, time);
        if (output == null) {
            out.print(doc);
            return Main.OK;
        }
        Path file = dir.resolve(output).normalize();
        try {
            Files.writeString(file, doc, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
        }
        out.println("wrote " + output + " (" + (format.equals("cyclonedx") ? "CycloneDX " + Sbom.CYCLONEDX_VERSION : Sbom.SPDX_VERSION)
                + ", " + inv.components().size() + " " + (inv.components().size() == 1 ? "component" : "components") + ")");
        return Main.OK;
    }

    int licenses(Path dir, List<String> args) {
        List<String> rest = new ArrayList<>(args);
        String policyFile = value(rest, "--policy");
        Set<String> options = new HashSet<>(rest);
        only(options, "licenses", "--json", "--refresh");
        // Read the policy first: a broken policy fails before any work.
        LicensePolicy policy = policyFile == null ? null : LicensePolicy.read(dir.resolve(policyFile).normalize());
        Inventory inv = inventory(dir, options.contains("--refresh"));
        List<Inventory.Component> components = new ArrayList<>(inv.components());
        components.sort(Comparator.comparing(Inventory.Component::label).thenComparing(Inventory.Component::version));
        Map<Inventory.Component, LicensePolicy.Verdict> verdicts = new LinkedHashMap<>();
        if (policy != null) {
            components.forEach(c -> verdicts.put(c, policy.evaluate(c)));
        }
        long violations = verdicts.values().stream().filter(v -> v.outcome().violation()).count();
        List<LicensePolicy.Waiver> unused = policy == null ? List.of() : policy.unused(components);
        if (options.contains("--json")) {
            out.print(Json.write(json(components, verdicts, policy, violations, unused)));
        } else {
            table(components, verdicts);
            if (policy != null) {
                for (Inventory.Component c : components) {
                    LicensePolicy.Verdict v = verdicts.get(c);
                    if (v.outcome() == LicensePolicy.Outcome.EXCEPTED) {
                        out.println("excepted: " + c.label() + " " + c.version() + ": " + v.reason());
                    }
                }
                for (Inventory.Component c : components) {
                    LicensePolicy.Verdict v = verdicts.get(c);
                    if (v.outcome().violation()) {
                        out.println("violation: " + c.label() + " " + c.version() + ": " + v.reason());
                    }
                }
                out.println(violations == 0 ? "license policy: no violations"
                        : "license policy: " + violations + " " + (violations == 1 ? "violation" : "violations"));
            }
        }
        for (LicensePolicy.Waiver w : unused) {
            err.println("warning: the license policy has an exception for " + w.pkg() + (w.version().isEmpty() ? "" : " " + w.version())
                    + " that matches no package");
        }
        return violations > 0 ? VIOLATION : Main.OK;
    }

    private void table(List<Inventory.Component> components, Map<Inventory.Component, LicensePolicy.Verdict> verdicts) {
        List<String[]> rows = new ArrayList<>();
        boolean policy = !verdicts.isEmpty();
        rows.add(policy ? new String[] {"PACKAGE", "VERSION", "SCOPE", "LICENSE", "SOURCE", "POLICY"}
                : new String[] {"PACKAGE", "VERSION", "SCOPE", "LICENSE", "SOURCE"});
        for (Inventory.Component c : components) {
            String[] row = {c.label(), c.version(), c.scope().label(), c.license().describe(), c.license().source(),
                    policy ? verdicts.get(c).outcome().label() : null};
            rows.add(policy ? row : java.util.Arrays.copyOf(row, 5));
        }
        int[] widths = new int[rows.getFirst().length];
        for (String[] r : rows) {
            for (int i = 0; i < r.length; i++) {
                widths[i] = Math.max(widths[i], r[i].length());
            }
        }
        for (String[] r : rows) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < r.length; i++) {
                sb.append(i + 1 < r.length ? String.format("%-" + widths[i] + "s  ", r[i]) : r[i]);
            }
            out.println(sb.toString().stripTrailing());
        }
        long unknown = components.stream().filter(c -> c.license().status() == License.Status.UNKNOWN).count();
        long none = components.stream().filter(c -> c.license().status() == License.Status.NONE).count();
        out.println(components.size() + " " + (components.size() == 1 ? "package" : "packages") + ": "
                + (components.size() - unknown - none) + " with an SPDX license, " + unknown + " unknown, " + none + " without a license");
    }

    private static Map<String, Object> json(List<Inventory.Component> components, Map<Inventory.Component, LicensePolicy.Verdict> verdicts,
            LicensePolicy policy, long violations, List<LicensePolicy.Waiver> unused) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", LICENSES_SCHEMA);
        doc.put("licenseListVersion", SpdxLicenseList.get().version());
        List<Map<String, Object>> packages = new ArrayList<>();
        for (Inventory.Component c : components) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("package", c.label());
            p.put("version", c.version());
            p.put("kind", c.kind().label());
            p.put("scope", c.scope().label());
            p.put("purl", c.purl());
            p.put("status", c.license().status().label());
            p.put("license", c.license().status() == License.Status.SPDX ? c.license().spdx() : null);
            List<Map<String, Object>> declared = new ArrayList<>();
            for (License.Declared d : c.license().declared()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", d.name());
                m.put("url", d.url());
                declared.add(m);
            }
            p.put("declared", declared);
            p.put("source", c.license().source());
            p.put("verified", c.license().verified());
            if (!c.license().note().isEmpty()) {
                p.put("note", c.license().note());
            }
            LicensePolicy.Verdict v = verdicts.get(c);
            if (v != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("outcome", v.outcome().label());
                m.put("reason", v.reason());
                p.put("policy", m);
            }
            packages.add(p);
        }
        doc.put("packages", packages);
        if (policy != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("violations", violations);
            List<Map<String, Object>> stale = new ArrayList<>();
            for (LicensePolicy.Waiver w : unused) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("package", w.pkg());
                e.put("version", w.version());
                stale.add(e);
            }
            m.put("unusedExceptions", stale);
            doc.put("policy", m);
        }
        return doc;
    }

    private Inventory inventory(Path dir, boolean refresh) {
        Workspace ws = workspaces.apply(dir);
        Resolution res = ws.lockedResolution(refresh);
        Lockfile lock = ws.lockfile().orElseThrow();
        return Inventory.of(ws.manifest(), res, lock, poms());
    }

    /** Where POMs are read: Ingot's local repository, then Maven's, then Gradle's module cache. Never the network. */
    private PomLicenses poms() {
        List<Path> repositories = new ArrayList<>();
        repositories.add(home.resolve("maven").resolve("repository"));
        String m2 = env.get("INGOT_MAVEN_REPO");
        repositories.add(m2 != null && !m2.isBlank() ? Path.of(m2) : Path.of(System.getProperty("user.home"), ".m2", "repository"));
        String gradle = env.get("GRADLE_USER_HOME");
        Path gradleHome = gradle != null && !gradle.isBlank() ? Path.of(gradle) : Path.of(System.getProperty("user.home"), ".gradle");
        return new PomLicenses(repositories, gradleHome.resolve("caches").resolve("modules-2").resolve("files-2.1"));
    }

    /** {@code --timestamp}, else {@code SOURCE_DATE_EPOCH}, else now. */
    private Instant timestamp(String flag) {
        if (flag != null) {
            return instant(flag, "--timestamp");
        }
        String epoch = env.get("SOURCE_DATE_EPOCH");
        if (epoch != null && !epoch.isBlank()) {
            return instant(epoch.strip(), "SOURCE_DATE_EPOCH");
        }
        return Instant.now();
    }

    private static Instant instant(String value, String what) {
        try {
            if (value.chars().allMatch(Character::isDigit)) {
                return Instant.ofEpochSecond(Long.parseLong(value));
            }
            return Instant.parse(value);
        } catch (DateTimeParseException | NumberFormatException e) {
            throw new Usage(what + " must be seconds since 1970 or a UTC time such as 2026-12-01T00:00:00Z, not \"" + value + "\"");
        }
    }

    private static void only(Set<String> options, String command, String... allowed) {
        Set<String> rest = new HashSet<>(options);
        List.of(allowed).forEach(rest::remove);
        if (!rest.isEmpty()) {
            throw new Usage("unknown option " + rest.iterator().next() + " for " + command);
        }
    }

    /** Removes {@code flag} and its value from {@code args}; {@code null} when the flag is absent. */
    private static String value(List<String> args, String flag) {
        int i = args.indexOf(flag);
        if (i < 0) {
            return null;
        }
        if (i + 1 >= args.size() || args.get(i + 1).startsWith("-")) {
            throw new Usage(flag + " needs a value");
        }
        String v = args.get(i + 1);
        args.remove(i + 1);
        args.remove(i);
        if (args.contains(flag)) {
            throw new Usage(flag + " is given twice");
        }
        return v;
    }
}
