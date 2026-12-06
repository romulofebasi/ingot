package br.com.febasi.ingot.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** ING-110: the names a module descriptor requires, which decide what goes on the module path. */
class ModulePathTest {
    @Test
    void requiresReadsEveryModifierAndSkipsCommentsAndLiterals() {
        String descriptor = """
                /* requires not.this; */
                @Deprecated(since = "requires nor.this;")
                open module com.acme.app {
                    // requires commented.out;
                    requires transitive com.acme.api;
                    requires static com.acme . annotations;
                    requires static transitive com.acme.both;
                    requires java.sql;
                    exports com.acme.app;
                    uses com.acme.requires.Service;
                }
                """;
        assertEquals(List.of("com.acme.api", "com.acme.annotations", "com.acme.both", "java.sql"), ModulePath.requires(descriptor));
    }

    @Test
    void aLongRunWithoutASemicolonIsReadInLinearTime() {
        // The review of ING-110: a lazy pattern over whitespace backtracked quadratically here.
        String descriptor = "module m {\n    requires a" + " ".repeat(200_000) + "b\n" + " ".repeat(200_000) + "}";
        List<String> found = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> ModulePath.requires(descriptor));
        assertEquals(List.of(), found, "no requires ends with a semicolon");
    }
}
