package br.com.febasi.ingot.resolve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Version;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ResolverTest {
    /** Packages in memory: path to version to dependency lines. Commits are synthetic. */
    private static final class Universe implements PackageSource {
        private final Map<String, Map<String, String[]>> packages = new HashMap<>();
        private final List<String> manifestReads = java.util.Collections.synchronizedList(new ArrayList<>());
        private final boolean reverseTags;

        Universe(boolean reverseTags) {
            this.reverseTags = reverseTags;
        }

        Universe add(String path, String version, String... deps) {
            packages.computeIfAbsent(path, k -> new HashMap<>()).put(version, deps);
            return this;
        }

        static String commit(String path, String version) {
            String seed = Integer.toHexString((path + "@" + version).hashCode());
            return (seed + "0".repeat(40)).substring(0, 40);
        }

        @Override
        public List<TaggedVersion> versions(PackageRef ref) {
            List<TaggedVersion> out = new ArrayList<>();
            packages.getOrDefault(ref.path(), Map.of()).keySet().forEach(v ->
                    out.add(new TaggedVersion(Version.parse(v), "v" + v, commit(ref.path(), v))));
            out.sort(Comparator.comparing(TaggedVersion::version));
            if (reverseTags) {
                java.util.Collections.reverse(out);
            }
            return out;
        }

        @Override
        public String revision(PackageRef ref, String commit) {
            return commit;
        }

        @Override
        public Manifest manifest(PackageRef ref, String commit) {
            for (Map.Entry<String, String[]> e : packages.get(ref.path()).entrySet()) {
                if (commit(ref.path(), e.getKey()).equals(commit)) {
                    manifestReads.add(ref.path() + "@" + e.getKey());
                    return manifest(ref.path().substring(ref.path().lastIndexOf('/') + 1), e.getValue());
                }
            }
            // A revision: treat it as a package without dependencies.
            return manifest(ref.path().substring(ref.path().lastIndexOf('/') + 1));
        }

        @Override
        public Materialized materialize(PackageRef ref, String label, String commit) {
            throw new UnsupportedOperationException();
        }

        static Manifest manifest(String name, String... deps) {
            StringBuilder sb = new StringBuilder("[package]\nname = \"" + name + "\"\n[dependencies]\n");
            for (String d : deps) {
                sb.append(d).append('\n');
            }
            return ManifestParser.parse(name + "/ingot.toml", sb.toString());
        }
    }

    private static final String A = "example.com/acme/a";
    private static final String B = "example.com/acme/b";
    private static final String C = "example.com/acme/c";
    private static final String D = "example.com/acme/d";

    private static Map<String, String> versions(Resolution r) {
        Map<String, String> out = new java.util.TreeMap<>();
        r.packages().forEach(p -> out.put(p.path(), p.version()));
        return out;
    }

    private static Universe diamond(boolean reverse) {
        return new Universe(reverse)
                .add(A, "1.0.0", "\"" + C + "\" = \"1.1.0\"")
                .add(B, "1.0.0", "\"" + C + "\" = \"1.3.0\"")
                .add(C, "1.1.0").add(C, "1.3.0").add(C, "1.9.0");
    }

    @Test
    void diamondSelectsTheHighestMinimumNotTheLatestTag() {
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + B + "\" = \"1.0.0\"");
        Resolution r = new Resolver(diamond(false)).resolve(root);
        assertEquals(Map.of(A, "1.0.0", B, "1.0.0", C, "1.3.0"), versions(r));
        assertEquals(List.of(C), r.find(A).orElseThrow().dependencies());
    }

    @Test
    void resultDoesNotDependOnDeclarationOrTagOrder() {
        Manifest forward = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + B + "\" = \"1.0.0\"");
        Manifest backward = Universe.manifest("app", "\"" + B + "\" = \"1.0.0\"", "\"" + A + "\" = \"1.0.0\"");
        Map<String, String> one = versions(new Resolver(diamond(false)).resolve(forward));
        assertEquals(one, versions(new Resolver(diamond(true)).resolve(backward)));
    }

    @Test
    void requirementsOfOlderVisitedVersionsStillRaiseMinimums() {
        // a@1.0.0 needs d@1.2.0; b raises a to 1.1.0, which no longer needs d. MVS keeps d,
        // because the build list is computed over every reached requirement (Go's rule).
        Universe u = new Universe(false)
                .add(A, "1.0.0", "\"" + D + "\" = \"1.2.0\"").add(A, "1.1.0")
                .add(B, "1.0.0", "\"" + A + "\" = \"1.1.0\"")
                .add(D, "1.2.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + B + "\" = \"1.0.0\"");
        assertEquals(Map.of(A, "1.1.0", B, "1.0.0", D, "1.2.0"), versions(new Resolver(u).resolve(root)));
    }

    @Test
    void requirementsThroughNonTransitiveEdgesTakePartInSelection() {
        // ADR-0017: a is compiled in this build, so what it compiles against is resolved, whatever
        // the kind. a's compile-only c 1.3.0 raises the root's c 1.1.0, and d, reached only
        // through a's optional edge, is in the build list too: one version per package per build.
        Universe u = new Universe(false)
                .add(A, "1.0.0", "\"" + C + "\" = { version = \"1.3.0\", kind = \"compile-only\" }",
                        "\"" + D + "\" = { version = \"1.2.0\", optional = true }",
                        "\"" + B + "\" = { version = \"1.0.0\", kind = \"runtime-only\" }")
                .add(B, "1.0.0")
                .add(C, "1.1.0").add(C, "1.3.0").add(C, "1.9.0")
                .add(D, "1.2.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + C + "\" = \"1.1.0\"");
        Resolution r = new Resolver(u).resolve(root);
        assertEquals(Map.of(A, "1.0.0", B, "1.0.0", C, "1.3.0", D, "1.2.0"), versions(r));
        assertEquals(List.of(B, C, D), r.find(A).orElseThrow().dependencies(), "every edge of a, whatever its kind");
    }

    @Test
    void kindsNeverChangeTheBuildList() {
        Universe plain = new Universe(false)
                .add(A, "1.0.0", "\"" + C + "\" = \"1.3.0\"")
                .add(C, "1.1.0").add(C, "1.3.0");
        Universe kinds = new Universe(false)
                .add(A, "1.0.0", "\"" + C + "\" = { version = \"1.3.0\", kind = \"compile-only\" }")
                .add(C, "1.1.0").add(C, "1.3.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + C + "\" = \"1.1.0\"");
        Manifest rootKinds = Universe.manifest("app", "\"" + A + "\" = { version = \"1.0.0\", kind = \"runtime-only\" }",
                "\"" + C + "\" = { version = \"1.1.0\", optional = true }");
        assertEquals(versions(new Resolver(plain).resolve(root)), versions(new Resolver(kinds).resolve(rootKinds)));
    }

    @Test
    void twoMajorsFailWithBothPaths() {
        Universe u = new Universe(false)
                .add(A, "1.0.0", "\"" + C + "\" = \"1.0.0\"")
                .add(B, "1.0.0", "\"" + C + "\" = \"2.1.0\"")
                .add(C, "1.0.0").add(C, "2.1.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + B + "\" = \"1.0.0\"");
        MajorConflictException e = assertThrows(MajorConflictException.class, () -> new Resolver(u).resolve(root));
        assertEquals(C, e.path());
        assertEquals("two major versions of " + C + " are required, and the class path can hold only one:\n"
                + "  root -> " + A + "@1.0.0 -> " + C + "@1.0.0\n"
                + "  root -> " + B + "@1.0.0 -> " + C + "@2.1.0\n"
                + "Align the requirements on one major, or replace one of them.", e.getMessage());
    }

    @Test
    void cyclesTerminate() {
        Universe u = new Universe(false)
                .add(A, "1.0.0", "\"" + B + "\" = \"1.0.0\"")
                .add(B, "1.0.0", "\"" + A + "\" = \"1.0.0\"");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"");
        assertEquals(Map.of(A, "1.0.0", B, "1.0.0"), versions(new Resolver(u).resolve(root)));
        assertEquals(2, u.manifestReads.size());
    }

    @Test
    void missingVersionListsWhatExists() {
        Universe u = new Universe(false).add(A, "1.0.0").add(A, "1.2.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.1.0\"");
        IngotException e = assertThrows(IngotException.class, () -> new Resolver(u).resolve(root));
        assertEquals("root requires " + A + " 1.1.0, but tag v1.1.0 does not exist; available: 1.0.0, 1.2.0", e.getMessage());
    }

    @Test
    void rootRevisionOverridesVersionRequirements() {
        String rev = "f".repeat(40);
        Universe u = new Universe(false)
                .add(A, "1.0.0", "\"" + C + "\" = \"1.0.0\"")
                .add(C, "1.0.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + C + "\" = { rev = \"" + rev + "\" }");
        Resolution r = new Resolver(u).resolve(root);
        ResolvedPackage c = r.find(C).orElseThrow();
        assertEquals(ResolvedPackage.REVISION, c.version());
        assertEquals(rev, c.commit());
    }

    @Test
    void revisionsAreRejectedOutsideTheRoot() {
        Universe u = new Universe(false).add(A, "1.0.0", "\"" + C + "\" = { rev = \"" + "e".repeat(40) + "\" }");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"");
        IngotException e = assertThrows(IngotException.class, () -> new Resolver(u).resolve(root));
        assertEquals(A + "@1.0.0 requires " + C + " by rev; rev requirements are only allowed in the root manifest", e.getMessage());
    }

    @Test
    void onePackageHasOneSource() {
        Universe u = new Universe(false).add(A, "1.0.0", "\"" + C + "\" = { version = \"1.0.0\", git = \"file:///other\" }").add(C, "1.0.0");
        Manifest root = Universe.manifest("app", "\"" + A + "\" = \"1.0.0\"", "\"" + C + "\" = \"1.0.0\"");
        IngotException e = assertThrows(IngotException.class, () -> new Resolver(u).resolve(root));
        assertEquals(A + "@1.0.0 fetches " + C + " from file:///other, but it is also fetched from https://" + C
                + ".git; a package must have one source", e.getMessage());
    }
}
