package br.com.febasi.ingot.sbom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class LicenseExpressionTest {
    private static String render(String text) {
        return LicenseExpression.parse(text).orElseThrow().render();
    }

    @Test
    void identifiersAreMatchedWithoutCaseAndRenderedCanonically() {
        assertEquals("Apache-2.0", render("apache-2.0"));
        assertEquals("MIT OR Apache-2.0", render("mit or APACHE-2.0"));
        assertEquals("GPL-2.0-only WITH Classpath-exception-2.0", render("GPL-2.0-only with classpath-exception-2.0"));
        assertTrue(LicenseExpression.parse("MIT").orElseThrow().known());
    }

    @Test
    void andBindsTighterThanOr() {
        LicenseExpression e = LicenseExpression.parse("MIT OR Apache-2.0 AND BSD-3-Clause").orElseThrow();
        LicenseExpression.Or or = (LicenseExpression.Or) e;
        assertEquals(2, or.parts().size());
        assertTrue(or.parts().get(1) instanceof LicenseExpression.And);
        assertEquals("(MIT OR Apache-2.0) AND BSD-3-Clause", render("(MIT OR Apache-2.0) AND BSD-3-Clause"));
        assertEquals("MIT OR Apache-2.0 OR BSD-3-Clause", render("MIT OR (Apache-2.0 OR BSD-3-Clause)"));
    }

    @Test
    void licenseRefsAreKnownAndKeptAsWritten() {
        LicenseExpression e = LicenseExpression.parse("LicenseRef-Acme-Internal").orElseThrow();
        assertTrue(e.known());
        assertEquals("LicenseRef-Acme-Internal", e.render());
        assertTrue(LicenseExpression.parse("DocumentRef-other:LicenseRef-x").orElseThrow().known());
    }

    @Test
    void unlistedIdentifiersParseButAreNotKnown() {
        assertFalse(LicenseExpression.parse("Foo-1.0").orElseThrow().known());
        assertFalse(LicenseExpression.parse("MIT AND Foo-1.0").orElseThrow().known());
        assertFalse(LicenseExpression.parse("NOASSERTION").orElseThrow().known());
        assertFalse(LicenseExpression.parse("GPL-2.0-only WITH No-Such-Exception").orElseThrow().known());
        assertTrue(LicenseExpression.parse("GPL-2.0+").orElseThrow().known());
    }

    @Test
    void malformedTextIsNotAnExpression() {
        for (String bad : new String[] {"", "Apache 2.0", "MIT OR", "(MIT", "MIT)", "AND MIT", "MIT WITH", "Apache License, Version 2.0"}) {
            assertEquals(Optional.empty(), LicenseExpression.parse(bad), bad);
        }
    }
}
