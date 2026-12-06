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
}
