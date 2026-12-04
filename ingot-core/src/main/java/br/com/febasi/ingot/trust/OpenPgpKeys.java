package br.com.febasi.ingot.trust;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * OpenPGP public key files as a trust policy names them: armored ({@code gpg --armor --export})
 * or binary. Ingot reads just enough of the packets (RFC 9580) to compute the fingerprint of
 * each primary key, so that a key file is bound to the fingerprint the policy states and the
 * policy can be checked without running gpg. Signatures are verified by gpg, through git.
 */
public final class OpenPgpKeys {
    /** A full fingerprint: 40 hex digits (version 4) or 64 (versions 5 and 6), upper case. */
    public static final Pattern FINGERPRINT = Pattern.compile("[0-9A-F]{40}|[0-9A-F]{64}");
    private static final String BEGIN = "-----BEGIN PGP PUBLIC KEY BLOCK-----";
    private static final String END = "-----END PGP PUBLIC KEY BLOCK-----";
    private static final int PUBLIC_KEY = 6;

    private OpenPgpKeys() {}

    /**
     * The binary packets of a key file: the file itself when it is binary, or the decoded body
     * of its one armored public key block.
     *
     * @throws IllegalArgumentException when the armor is malformed
     */
    public static byte[] binary(byte[] file) {
        String text = new String(file, StandardCharsets.ISO_8859_1);
        int begin = text.indexOf(BEGIN);
        if (begin < 0) {
            return file.clone();
        }
        if (text.indexOf(BEGIN, begin + 1) >= 0) {
            throw new IllegalArgumentException("the key file holds more than one armored key block");
        }
        String[] lines = text.substring(begin + BEGIN.length()).split("\r?\n", -1);
        int i = 1;
        // Armor headers (Version:, Comment:) end at the first blank line.
        while (i < lines.length && !lines[i].isBlank()) {
            if (!lines[i].contains(": ")) {
                break;
            }
            i++;
        }
        if (i < lines.length && lines[i].isBlank()) {
            i++;
        }
        StringBuilder body = new StringBuilder();
        boolean ended = false;
        for (; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.equals(END)) {
                ended = true;
                break;
            }
            if (line.startsWith("=") && line.length() == 5) {
                // The CRC-24 checksum; the fingerprint the policy states covers the key itself.
                continue;
            }
            body.append(line);
        }
        if (!ended) {
            throw new IllegalArgumentException("the armored key block has no end line");
        }
        try {
            return Base64.getDecoder().decode(body.toString());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("the armored key block is not base64", e);
        }
    }

    /**
     * The fingerprints of the primary keys in {@code packets}, in order, upper-case hex.
     *
     * @throws IllegalArgumentException when the packets are malformed or a key has a version Ingot does not read
     */
    public static List<String> primaryFingerprints(byte[] packets) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < packets.length) {
            int header = packets[i] & 0xff;
            if ((header & 0x80) == 0) {
                throw new IllegalArgumentException("the key file is not OpenPGP data");
            }
            int tag;
            long length;
            int start;
            if ((header & 0x40) != 0) {
                tag = header & 0x3f;
                if (i + 1 >= packets.length) {
                    throw truncated();
                }
                int o1 = packets[i + 1] & 0xff;
                if (o1 < 192) {
                    length = o1;
                    start = i + 2;
                } else if (o1 < 224) {
                    if (i + 2 >= packets.length) {
                        throw truncated();
                    }
                    length = ((long) (o1 - 192) << 8) + (packets[i + 2] & 0xff) + 192;
                    start = i + 3;
                } else if (o1 == 255) {
                    length = uint32(packets, i + 2);
                    start = i + 6;
                } else {
                    throw new IllegalArgumentException("the key file uses partial packet lengths, which key files never need");
                }
            } else {
                tag = (header >> 2) & 0x0f;
                int type = header & 0x03;
                if (type == 3) {
                    throw new IllegalArgumentException("the key file uses an indeterminate packet length");
                }
                int n = 1 << type;
                if (i + 1 + n > packets.length) {
                    throw truncated();
                }
                length = 0;
                for (int k = 0; k < n; k++) {
                    length = (length << 8) | (packets[i + 1 + k] & 0xff);
                }
                start = i + 1 + n;
            }
            if (length < 0 || start + length > packets.length) {
                throw truncated();
            }
            if (tag == PUBLIC_KEY) {
                out.add(fingerprint(packets, start, (int) length));
            }
            i = start + (int) length;
        }
        return List.copyOf(out);
    }

    private static String fingerprint(byte[] packets, int start, int length) {
        if (length < 1) {
            throw truncated();
        }
        int version = packets[start] & 0xff;
        try {
            MessageDigest d;
            ByteArrayOutputStream prefix = new ByteArrayOutputStream();
            switch (version) {
                case 4 -> {
                    d = MessageDigest.getInstance("SHA-1");
                    prefix.write(0x99);
                    prefix.write(length >> 8);
                    prefix.write(length);
                }
                case 5, 6 -> {
                    d = MessageDigest.getInstance("SHA-256");
                    prefix.write(version == 5 ? 0x9a : 0x9b);
                    prefix.write(length >>> 24);
                    prefix.write(length >> 16);
                    prefix.write(length >> 8);
                    prefix.write(length);
                }
                default -> throw new IllegalArgumentException("the key file holds a version " + version
                        + " key; Ingot reads versions 4, 5 and 6");
            }
            d.update(prefix.toByteArray());
            d.update(packets, start, length);
            return HexFormat.of().formatHex(d.digest()).toUpperCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-1 and SHA-256", e);
        }
    }

    private static long uint32(byte[] b, int at) {
        if (at + 4 > b.length) {
            throw truncated();
        }
        return ((long) (b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16) | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }

    private static IllegalArgumentException truncated() {
        return new IllegalArgumentException("the key file is truncated or malformed");
    }
}
