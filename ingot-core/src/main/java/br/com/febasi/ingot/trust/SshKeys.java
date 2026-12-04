package br.com.febasi.ingot.trust;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SSH public keys as a trust policy declares them: one line of an {@code authorized_keys} or
 * {@code .pub} file, {@code <type> <base64> [comment]}. Only the type and the key are kept, so
 * nothing from a comment reaches the allowed signers file git reads.
 */
public final class SshKeys {
    /** The key types {@code ssh-keygen -Y verify} accepts for signatures. */
    static final Set<String> TYPES = Set.of("ssh-ed25519", "ssh-rsa", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384",
            "ecdsa-sha2-nistp521", "sk-ssh-ed25519@openssh.com", "sk-ecdsa-sha2-nistp256@openssh.com");
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]+={0,2}");
    /** The form of an SSH key fingerprint as {@code ssh-keygen -l} prints it. */
    public static final Pattern FINGERPRINT = Pattern.compile("SHA256:[A-Za-z0-9+/]{43}");

    private SshKeys() {}

    /**
     * A parsed public key.
     *
     * @param type the key type, such as {@code ssh-ed25519}
     * @param blob the key in the SSH wire format, which starts with its type again
     */
    public record Key(String type, byte[] blob) {
        /** {@code <type> <base64>}, without a comment. */
        public String line() {
            return type + " " + Base64.getEncoder().encodeToString(blob);
        }

        /** {@code SHA256:} and the unpadded base64 of the SHA-256 of the key, as {@code ssh-keygen -l} prints it. */
        public String fingerprint() {
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(blob);
                return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(d);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("every JDK provides SHA-256", e);
            }
        }
    }

    /**
     * Parses {@code line}.
     *
     * @throws IllegalArgumentException with the reason when it is not a public key of a supported type
     */
    public static Key parse(String line) {
        String[] f = line.strip().split("[ \\t]+", 3);
        if (f.length < 2) {
            throw new IllegalArgumentException("an SSH public key is written \"<type> <base64>\", such as the line of a .pub file");
        }
        if (!TYPES.contains(f[0])) {
            throw new IllegalArgumentException("unsupported SSH key type \"" + f[0] + "\" (expected one of "
                    + String.join(", ", TYPES.stream().sorted().toList()) + ")");
        }
        if (!BASE64.matcher(f[1]).matches()) {
            throw new IllegalArgumentException("the SSH public key is not base64");
        }
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(f[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("the SSH public key is not base64", e);
        }
        if (!f[0].equals(innerType(blob))) {
            throw new IllegalArgumentException("the SSH public key does not hold a " + f[0] + " key");
        }
        return new Key(f[0], blob);
    }

    /** The type string a wire-format key starts with, or {@code null} when it is malformed. */
    private static String innerType(byte[] blob) {
        if (blob.length < 4) {
            return null;
        }
        int n = ByteBuffer.wrap(blob, 0, 4).getInt();
        if (n <= 0 || n > 64 || 4 + n > blob.length) {
            return null;
        }
        return new String(blob, 4, n, StandardCharsets.US_ASCII);
    }
}
