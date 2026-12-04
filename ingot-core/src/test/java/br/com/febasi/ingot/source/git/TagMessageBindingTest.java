package br.com.febasi.ingot.source.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ING-60: exactly which signed tag messages name a package. */
class TagMessageBindingTest {
    private static final String PATH = "example.com/acme/money";
    private static final String HEADERS = "object " + "a".repeat(40) + "\ntype commit\ntag v1.0.0\ntagger T <t@example.invalid> 0 +0000\n\n";
    private static final String SIGNATURE_TEXT = "-----BEGIN SSH SIGNATURE-----\nU1NIU0lH\n-----END SSH SIGNATURE-----\n";
    private static final String SIGNATURE = SIGNATURE_TEXT;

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
    void aCleanSignatureBlockIsReadAsGitReadsIt() {
        TagVerifier.TagObject t = tag("money 1.0.0\n\ningot-package: " + PATH + "\n");
        assertEquals(TagVerifier.Kind.SSH, t.signature());
        assertEquals("money 1.0.0\n\ningot-package: " + PATH + "\n", t.message());
    }

    /** Anything that could make Ingot and git disagree on where the signature starts is refused (review of #129). */
    @ParameterizedTest
    @ValueSource(strings = {
        // The bypass: text after the END line, ending with an indented armor line git ignores.
        "release\n" + SIGNATURE_TEXT + "ingot-package: " + PATH + "\n -----BEGIN SSH SIGNATURE-----\n",
        "release\n" + SIGNATURE_TEXT + "ingot-package: " + PATH + "\n",
        "release\n" + SIGNATURE_TEXT + "\n",
        "release\n -----BEGIN SSH SIGNATURE-----\nU1NIU0lH\n-----END SSH SIGNATURE-----\n",
        "release\n-----BEGIN SSH SIGNATURE-----\r\nU1NIU0lH\n-----END SSH SIGNATURE-----\n",
        "release\n-----BEGIN SSH SIGNATURE----- x\nU1NIU0lH\n-----END SSH SIGNATURE-----\n",
        "release\n" + SIGNATURE_TEXT + SIGNATURE_TEXT,
        "release\n-----BEGIN PGP SIGNATURE-----\nabc\n-----END SSH SIGNATURE-----\n",
        "release\n-----BEGIN SSH SIGNATURE-----\nU1NIU0lH\n",
    })
    void anAmbiguousSignatureBlockIsRefused(String raw) {
        TagVerifier.TagObject t = TagVerifier.parse((HEADERS + raw).getBytes(StandardCharsets.UTF_8));
        assertEquals(TagVerifier.Kind.AMBIGUOUS, t.signature(), t.problem());
        assertFalse(t.names(PATH));
    }

    @Test
    void theApiGivesThePayloadGitVerifiesAndTheSignedMessageOrFailsClosed() {
        String message = "money 1.0.0 \u00e9\n\ningot-package: " + PATH + "\n";
        byte[] raw = (HEADERS + message + SIGNATURE_TEXT).getBytes(StandardCharsets.UTF_8);
        TagVerifier.TagObject t = TagVerifier.parse(raw);
        assertEquals(HEADERS + message, new String(t.payload(), StandardCharsets.UTF_8));
        assertEquals(message, t.signedMessage());
        assertEquals("v1.0.0", t.tag());

        TagVerifier.TagObject unsigned = TagVerifier.parse((HEADERS + message).getBytes(StandardCharsets.UTF_8));
        assertEquals(HEADERS + message, new String(unsigned.payload(), StandardCharsets.UTF_8));
        assertThrows(IngotException.class, unsigned::signedMessage);

        TagVerifier.TagObject ambiguous = TagVerifier.parse((HEADERS + message + SIGNATURE_TEXT + "ingot-prebuilt: x\n")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(0, ambiguous.payload().length);
        assertThrows(IngotException.class, ambiguous::signedMessage);
    }
}
