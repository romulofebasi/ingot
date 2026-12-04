package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ING-60: exactly which signed tag messages name a package. */
class TagMessageBindingTest {
    private static final String PATH = "example.com/acme/money";
    private static final String HEADERS = "object " + "a".repeat(40) + "\ntype commit\ntag v1.0.0\ntagger T <t@example.invalid> 0 +0000\n\n";
    private static final String SIGNATURE = "-----BEGIN SSH SIGNATURE-----\nU1NIU0lH\n-----END SSH SIGNATURE-----\n";

    private static TagVerifier.TagObject tag(String message) {
        return TagVerifier.parse((HEADERS + message + SIGNATURE).getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ingot-package: example.com/acme/money\n",
        "money 1.0.0\n\ningot-package: example.com/acme/money\n",
        "ingot-package: example.com/acme/money   \n",
        "ingot-package: example.com/acme/money\t\r\n",
        "ingot-package: example.com/acme/other\ningot-package: example.com/acme/money\n",
    })
    void theseMessagesNameThePackage(String message) {
        assertTrue(tag(message).names(PATH), message);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "release v1.0.0\n",
        " ingot-package: example.com/acme/money\n",
        "Ingot-Package: example.com/acme/money\n",
        "ingot-package:example.com/acme/money\n",
        "ingot-package:  example.com/acme/money\n",
        "ingot-package: example.com/acme/moneyx\n",
        "ingot-package: example.com/acme/money/lib\n",
        "ingot-package: example.com/acme\n",
        "ingot-package: EXAMPLE.com/acme/money\n",
        "see ingot-package: example.com/acme/money\n",
    })
    void theseDoNot(String message) {
        assertFalse(tag(message).names(PATH), message);
    }

    @Test
    void textAfterTheSignatureIsNotSignedAndNeverCounts() {
        byte[] raw = (HEADERS + "release\n" + SIGNATURE + "ingot-package: " + PATH + "\n").getBytes(StandardCharsets.UTF_8);
        TagVerifier.TagObject t = TagVerifier.parse(raw);
        assertEquals(TagVerifier.Kind.SSH, t.signature());
        assertFalse(t.names(PATH));
    }
}
