package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.HomeFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Records of tag signatures already verified, under {@code INGOT_HOME/signatures}: one small
 * file per repository URL, tag, commit and signer (docs/trust.md#verify-once). A command that
 * finds the record for a locked tag and its locked signer trusts it and runs no process for that
 * tag, as tree records spare hashing a tree (docs/lockfile.md, "Verify once"). A record that does
 * not match its key or its checksum is ignored, and the tag is verified again. Like tree records,
 * they protect against stale state, not against someone who can write to {@code INGOT_HOME}:
 * {@code --verify} ignores them.
 */
final class SignatureRecords {
    private static final String FORMAT = "ingot.signature/1";

    private final Path dir;

    SignatureRecords(Path home) {
        this.dir = home.resolve("signatures");
    }

    /**
     * Whether the tag {@code tag} of {@code url} at {@code commit} was verified as signed by
     * {@code signer}, with its message naming {@code binding} when that is not empty (ING-60). A
     * record written without a binding never answers for a check with one.
     */
    boolean has(String url, String tag, String commit, String signer, String binding) {
        String body = body(url, tag, commit, signer, binding);
        try {
            String text = Files.readString(file(body), StandardCharsets.UTF_8);
            return text.equals(body + "check " + sha256(body) + "\n");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Records a verified signature; a failure to write only costs a verification later. */
    void write(String url, String tag, String commit, String signer, String binding) {
        String body = body(url, tag, commit, signer, binding);
        Path target = file(body);
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            tmp = Files.createTempFile(dir, ".tmp-", "");
            Files.writeString(tmp, body + "check " + sha256(body) + "\n", StandardCharsets.UTF_8);
            HomeFiles.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            tmp = null;
        } catch (IOException | RuntimeException e) {
            // Best effort, as for tree records.
        } finally {
            if (tmp != null) {
                try {
                    HomeFiles.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Left for the next prune of temporary files.
                }
            }
        }
    }

    private static String body(String url, String tag, String commit, String signer, String binding) {
        // The binding line only for a bound check, so every record written before ING-60 keeps its key.
        return FORMAT + "\nurl " + escape(url) + "\ntag " + escape(tag) + "\ncommit " + commit + "\nsigner " + signer + "\n"
                + (binding.isEmpty() ? "" : "bind " + escape(binding) + "\n");
    }

    private Path file(String body) {
        return dir.resolve(sha256(body).substring(0, 32));
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n");
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
