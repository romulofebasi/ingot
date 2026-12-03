package br.com.febasi.ingot.sbom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.util.List;
import org.junit.jupiter.api.Test;

class LicensePolicyTest {
    private static Inventory.Component component(String label, String version, License license) {
        return component(label, version, license, Inventory.Scope.REQUIRED);
    }

    private static Inventory.Component component(String label, String version, License license, Inventory.Scope scope) {
        return new Inventory.Component("pkg:generic/" + label + "@" + version, Inventory.Kind.GIT, label, "", label, version,
                "pkg:generic/" + label + "@" + version, "", scope, license, null, "", List.of());
    }

    private static LicensePolicy.Outcome outcome(String policy, String license) {
        return LicensePolicy.parse("policy.toml", policy).evaluate(component("example.com/x", "1.0.0", License.fromManifest(license))).outcome();
    }

    private static final String POLICY = """
            allow = ["Apache-2.0", "MIT", "GPL-2.0-only WITH Classpath-exception-2.0"]
            deny = ["GPL-3.0-only", "AGPL-3.0-only"]
            """;

    @Test
    void anExpressionPassesWhenSomeChoiceIsAcceptable() {
        assertEquals(LicensePolicy.Outcome.ALLOWED, outcome(POLICY, "MIT"));
        assertEquals(LicensePolicy.Outcome.ALLOWED, outcome(POLICY, "GPL-3.0-only OR MIT"), "the licensee picks MIT");
        assertEquals(LicensePolicy.Outcome.DENIED, outcome(POLICY, "MIT AND GPL-3.0-only"), "both apply");
        assertEquals(LicensePolicy.Outcome.DENIED, outcome(POLICY, "GPL-3.0-only OR AGPL-3.0-only"));
        assertEquals(LicensePolicy.Outcome.NOT_ALLOWED, outcome(POLICY, "BSD-3-Clause"));
        assertEquals(LicensePolicy.Outcome.NOT_ALLOWED, outcome(POLICY, "BSD-3-Clause OR GPL-2.0-only"));
    }

    @Test
    void withExceptionsAndOrLaterMatchTheirBase() {
        assertEquals(LicensePolicy.Outcome.ALLOWED, outcome(POLICY, "GPL-2.0-only WITH Classpath-exception-2.0"));
        assertEquals(LicensePolicy.Outcome.NOT_ALLOWED, outcome(POLICY, "GPL-2.0-only"), "only the exception form is allowed");
        assertEquals(LicensePolicy.Outcome.ALLOWED, outcome(POLICY, "MIT WITH Classpath-exception-2.0"), "an exception only adds permissions");
        assertEquals(LicensePolicy.Outcome.DENIED, outcome(POLICY, "GPL-3.0-only WITH GCC-exception-3.1"));
    }

    @Test
    void anEmptyAllowListAllowsWhatIsNotDenied() {
        assertEquals(LicensePolicy.Outcome.ALLOWED, outcome("deny = [\"GPL-3.0-only\"]", "BSD-3-Clause"));
        assertEquals(LicensePolicy.Outcome.DENIED, outcome("deny = [\"GPL-3.0-only\"]", "GPL-3.0-only"));
    }

    @Test
    void unknownLicensesFailUnlessAllowed() {
        assertEquals(LicensePolicy.Outcome.UNKNOWN, outcome(POLICY, "Apache 2"));
        assertEquals(LicensePolicy.Outcome.UNKNOWN, outcome(POLICY, ""), "no license at all");
        assertEquals(LicensePolicy.Outcome.ALLOWED, outcome(POLICY + "unknown = \"allow\"\n", "Apache 2"));
        assertTrue(LicensePolicy.Outcome.UNKNOWN.violation());
    }

    @Test
    void exceptionsMatchAPackageAndOptionallyAVersion() {
        LicensePolicy p = LicensePolicy.parse("policy.toml", POLICY + """
                [[exception]]
                package = "example.com/x"
                version = "1.0.0"
                reason = "approved"
                """);
        License gpl = License.fromManifest("GPL-3.0-only");
        LicensePolicy.Verdict v = p.evaluate(component("example.com/x", "1.0.0", gpl));
        assertEquals(LicensePolicy.Outcome.EXCEPTED, v.outcome());
        assertEquals("approved", v.reason());
        assertEquals(LicensePolicy.Outcome.DENIED, p.evaluate(component("example.com/x", "1.1.0", gpl)).outcome());
        assertEquals(List.of(), p.unused(List.of(component("example.com/x", "1.0.0", gpl))));
    }

    @Test
    void skippedScopesAreNotChecked() {
        LicensePolicy p = LicensePolicy.parse("policy.toml", POLICY + "skip-scopes = [\"excluded\"]\n");
        License gpl = License.fromManifest("GPL-3.0-only");
        LicensePolicy.Verdict skipped = p.evaluate(component("example.com/tool", "1.0.0", gpl, Inventory.Scope.EXCLUDED));
        assertEquals(LicensePolicy.Outcome.SKIPPED, skipped.outcome());
        assertEquals(false, skipped.outcome().violation());
        assertEquals(LicensePolicy.Outcome.DENIED, p.evaluate(component("example.com/tool", "1.0.0", gpl, Inventory.Scope.OPTIONAL)).outcome());
        assertEquals(LicensePolicy.Outcome.DENIED, LicensePolicy.parse("policy.toml", POLICY)
                .evaluate(component("example.com/tool", "1.0.0", gpl, Inventory.Scope.EXCLUDED)).outcome(), "nothing is skipped by default");
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "skip-scopes = [\"test\"]"));
    }

    @Test
    void aPolicyIsCheckedWhenRead() {
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "allow = [\"Apache 2\"]"));
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "allow = [\"MIT OR Apache-2.0\"]"));
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "allow = [\"MIT\"]\ndeny = [\"mit\"]"));
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "unknown = \"warn\""));
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "alow = [\"MIT\"]"));
        assertThrows(IngotException.class, () -> LicensePolicy.parse("p", "[[exception]]\npackage = \"x\"\nreason = \" \""));
    }
}
