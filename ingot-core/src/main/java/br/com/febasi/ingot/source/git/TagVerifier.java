package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.OwnerOnly;
import br.com.febasi.ingot.source.TagSignature;
import br.com.febasi.ingot.trust.OpenPgpKeys;
import br.com.febasi.ingot.trust.TrustInfo;
import br.com.febasi.ingot.trust.TrustPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Verifies the signature of a tag object with {@code git verify-tag --raw} against the signers
 * of a trust rule, and nothing else (ADR-0022, docs/trust.md#how-a-tag-is-verified).
 *
 * <p>Each check runs in a private temporary directory, readable by its owner only, holding:
 * an empty bare repository whose configuration Ingot writes (the programs to run, the allowed
 * signers file, the minimum trust level), an allowed signers file with the rule's SSH keys, and
 * a GnuPG home whose keyring holds the rule's OpenPGP keys only. git reads the objects of the
 * mirror through {@code GIT_OBJECT_DIRECTORY}, never its configuration; the user's and the
 * system's git configuration and every inherited {@code GIT_*} variable are left out
 * ({@link GitRunner#runIsolated}), and so are the user's keyring and allowed signers. The
 * directory is deleted afterwards.
 */
final class TagVerifier {
    /** The kind of signature a tag object carries, from its armor line. */
    enum Kind {
        NONE, OPENPGP, SSH, X509,
        /**
         * Where the signature starts is not certain: Ingot and git could read different signed
         * messages, so the tag is refused (review of #129). {@link TagObject#problem()} says why.
         */
        AMBIGUOUS
    }

    /**
     * A tag object as git reads it, from {@link #parse}: the one place in Ingot that splits a tag
     * object into its signed part and its signature. Every reader of a tag message uses it, so
     * Ingot never reads as signed a line that git does not verify (ING-60, review of #129).
     *
     * @param object the {@code object} header
     * @param type the {@code type} header
     * @param tag the {@code tag} header
     * @param signature the kind of signature, {@link Kind#NONE} for an unsigned tag, or
     *     {@link Kind#AMBIGUOUS} when where it starts is not certain
     * @param payload the bytes git verifies the signature over: the object up to the line where the
     *     signature starts, or the whole object when it has none; empty when ambiguous
     * @param message the message within {@code payload}, after the headers, as UTF-8; empty when ambiguous
     * @param problem why the signature is ambiguous, or empty
     */
    record TagObject(String object, String type, String tag, Kind signature, byte[] payload, String message, String problem) {
        /**
         * The signed message, failing closed: the message of a signed tag, never anything after its
         * signature.
         *
         * @throws IngotException when the tag is unsigned or its signature block is ambiguous
         */
        String signedMessage() {
            if (signature == Kind.AMBIGUOUS) {
                throw new IngotException("the tag " + tag + " has an ambiguous signature block (" + problem + "); it is refused");
            }
            if (signature == Kind.NONE) {
                throw new IngotException("the tag " + tag + " is not signed, so its message proves nothing");
            }
            return message;
        }

        /**
         * Whether the message names {@code path} (ING-60, docs/trust.md#binding-a-signature-to-the-package):
         * a line that is exactly {@code ingot-package: <path>}, with nothing before it, one space
         * after the colon, the path as the lock records it (case-sensitive), and only spaces, tabs or
         * a carriage return after it. Other {@code ingot-package:} lines may name other packages.
         */
        boolean names(String path) {
            String expected = TrustInfo.PACKAGE_LINE + path;
            for (String line : message.split("\n", -1)) {
                if (stripTrailing(line).equals(expected)) {
                    return true;
                }
            }
            return false;
        }

        private static String stripTrailing(String line) {
            int end = line.length();
            while (end > 0 && (line.charAt(end - 1) == ' ' || line.charAt(end - 1) == '\t' || line.charAt(end - 1) == '\r')) {
                end--;
            }
            return line.substring(0, end);
        }
    }

    private static final Map<String, Kind> ARMOR = new LinkedHashMap<>();

    static {
        ARMOR.put("-----BEGIN PGP SIGNATURE-----", Kind.OPENPGP);
        ARMOR.put("-----BEGIN PGP MESSAGE-----", Kind.OPENPGP);
        ARMOR.put("-----BEGIN SSH SIGNATURE-----", Kind.SSH);
        ARMOR.put("-----BEGIN SIGNED MESSAGE-----", Kind.X509);
    }

    /** The kind of the armor header {@code line} starts with, as git matches it (a prefix), or {@code null}. */
    private static Kind armor(String line) {
        for (Map.Entry<String, Kind> e : ARMOR.entrySet()) {
            if (line.startsWith(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String printable(String line) {
        String s = line.replace("\r", "\\r").replace("\t", "\\t");
        return "\"" + (s.length() > 80 ? s.substring(0, 80) + "..." : s) + "\"";
    }

    private static final Pattern HEX = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern SSH_GOOD = Pattern.compile("Good \"git\" signature for (\\S+) with \\S+ key (SHA256:[A-Za-z0-9+/]{43})");
    private static final Pattern SSH_KEY = Pattern.compile("key (SHA256:[A-Za-z0-9+/]{43})");

    private TagVerifier() {}

    /**
     * Parses a raw tag object as git does. The signature starts at the last line of the whole
     * object that starts with an armor header (git's {@code parse_signed_buffer}), matched as
     * written, never trimmed. The tag is {@link Kind#AMBIGUOUS}, and must be refused, when an armor
     * line is indented or padded or carries more than its header, when there is more than one
     * signature block, when a block starts in the headers, or when a block has no END line or is
     * followed by anything but a final newline.
     *
     * @throws IngotException when the object lacks its object, type or tag header
     */
    static TagObject parse(byte[] content) {
        // One char per byte, so offsets are byte offsets; headers and armor are ASCII.
        String text = new String(content, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\n\n");
        String headers = end < 0 ? text : text.substring(0, end);
        String body = end < 0 ? "" : text.substring(end + 2);
        String object = null;
        String type = null;
        String tag = null;
        for (String line : headers.split("\n", -1)) {
            if (line.startsWith("object ") && object == null) {
                object = utf8(line.substring(7));
            } else if (line.startsWith("type ") && type == null) {
                type = utf8(line.substring(5));
            } else if (line.startsWith("tag ") && tag == null) {
                tag = utf8(line.substring(4));
            }
        }
        if (object == null || type == null || tag == null) {
            throw new IngotException("a tag object is malformed: it lacks its object, type or tag header");
        }
        // The signature starts where git says it does (parse_signed_buffer): at the last line of the
        // whole object that starts with an armor header, as it is, never stripped. Anything that could
        // make Ingot and git disagree is refused (review of #129).
        int bodyStart = end < 0 ? text.length() : end + 2;
        int start = -1;
        int begins = 0;
        Kind kind = Kind.NONE;
        String problem = null;
        int at = 0;
        for (String line : text.split("\n", -1)) {
            Kind raw = armor(line);
            if (raw != null) {
                begins++;
                start = at;
                kind = raw;
                if (!ARMOR.containsKey(line)) {
                    problem = "an armor line carries more than its header: " + printable(line);
                }
            } else if (armor(line.strip()) != null) {
                problem = "an armor line is indented or padded, which git does not read as a signature: " + printable(line);
            }
            at += line.length() + 1;
        }
        if (problem == null && begins > 1) {
            problem = "it holds " + begins + " signature blocks";
        }
        if (problem == null && start >= 0 && start < bodyStart) {
            problem = "a signature block starts in the headers";
        }
        if (problem == null && start >= 0) {
            String begin = text.substring(start, text.indexOf('\n', start) < 0 ? text.length() : text.indexOf('\n', start));
            String endLine = "-----END " + begin.substring("-----BEGIN ".length());
            int endAt = text.indexOf("\n" + endLine, start);
            String rest = endAt < 0 ? null : text.substring(endAt + 1 + endLine.length());
            if (rest == null) {
                problem = "the signature block has no " + endLine + " line";
            } else if (!rest.isEmpty() && !rest.equals("\n")) {
                problem = "text follows the end of the signature block";
            }
        }
        if (problem != null) {
            return new TagObject(object, type, tag, Kind.AMBIGUOUS, new byte[0], "", problem);
        }
        int signed = start < 0 ? content.length : start;
        int from = Math.min(bodyStart, signed);
        return new TagObject(object, type, tag, kind, Arrays.copyOf(content, signed),
                new String(content, from, signed - from, StandardCharsets.UTF_8), "");
    }

    private static String utf8(String latin1) {
        return new String(latin1.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    /** The programs git runs to check a signature; tests replace them. */
    record Programs(String gpg, String ssh) {
        static final Programs DEFAULT = new Programs("gpg", "ssh-keygen");
    }

    /** How long one check may take before it is killed and the tag is refused. */
    static final Duration TIMEOUT = Duration.ofSeconds(60);

    /**
     * Verifies the tag object {@code oid} of {@code mirror} against {@code allowed}, in a private
     * directory created in {@code scratch}, a directory of {@code INGOT_HOME}.
     */
    static TagSignature verify(GitRunner git, Path scratch, Path mirror, String oid, Kind kind, List<TrustPolicy.Signer> allowed) {
        return verify(git, scratch, mirror, oid, kind, allowed, Programs.DEFAULT, TIMEOUT);
    }

    /** Runs after the private directory is made and before anything is written in it; tests plant entries here. */
    static volatile java.util.function.Consumer<Path> beforeWrites = dir -> {};

    /**
     * {@link #verify(GitRunner, Path, Path, String, Kind, List)} with {@code programs}, killed after
     * {@code timeout}: a verifier that hangs (a gpg waiting for an agent, a stuck ssh-keygen) never
     * holds up a command, and the tag is refused.
     */
    static TagSignature verify(GitRunner git, Path scratch, Path mirror, String oid, Kind kind, List<TrustPolicy.Signer> allowed,
            Programs programs, Duration timeout) {
        if (!HEX.matcher(oid).matches()) {
            throw new IllegalArgumentException("not an object id: " + oid);
        }
        Path tmp;
        try {
            // Private to the current user: mode 0700, or an ACL with only that user on Windows, inside
            // INGOT_HOME rather than a shared temporary directory, and empty when it is used (ING-65).
            tmp = OwnerOnly.createDirectory(scratch, "tag-");
        } catch (IOException e) {
            throw new IngotException("cannot create a directory to verify tag signatures in: " + e.getMessage(), e);
        }
        try {
            Path repo = tmp.resolve("repo");
            Path gnupg = tmp.resolve("gnupg");
            Path signers = tmp.resolve("allowed_signers");
            Path global = tmp.resolve("empty-config");
            beforeWrites.accept(tmp);
            // Every entry is new: one that exists was put there by someone else, and fails the check.
            Files.createDirectory(repo);
            Files.createDirectory(repo.resolve("objects"));
            Files.createDirectory(repo.resolve("refs"));
            Files.createDirectory(gnupg);
            writeNew(repo.resolve("HEAD"), "ref: refs/heads/main\n".getBytes(StandardCharsets.UTF_8));
            writeNew(global, new byte[0]);
            writeNew(repo.resolve("config"), config(oid.length() == 64, signers, programs).getBytes(StandardCharsets.UTF_8));
            StringBuilder lines = new StringBuilder();
            ByteArrayOutputStream keyring = new ByteArrayOutputStream();
            for (TrustPolicy.Signer s : allowed) {
                if (s.kind() == TrustPolicy.Kind.SSH) {
                    // The name is the principal; names are restricted to [a-z0-9._-], so never a pattern.
                    lines.append(s.name()).append(" namespaces=\"git\" ").append(new String(s.key(), StandardCharsets.US_ASCII))
                            .append('\n');
                } else {
                    keyring.write(s.key());
                }
            }
            writeNew(signers, lines.toString().getBytes(StandardCharsets.UTF_8));
            if (keyring.size() > 0) {
                // A keyring in the legacy format: gpg uses pubring.gpg when there is no pubring.kbx.
                writeNew(gnupg.resolve("pubring.gpg"), keyring.toByteArray());
            }
            Map<String, String> env = new LinkedHashMap<>();
            env.put("GIT_DIR", repo.toString());
            env.put("GIT_OBJECT_DIRECTORY", mirror.resolve("objects").toAbsolutePath().toString());
            env.put("GIT_CONFIG_NOSYSTEM", "1");
            env.put("GIT_CONFIG_GLOBAL", global.toString());
            // Relative to the directory git and gpg run in: the gpg of Git for Windows reads only its own
            // form of an absolute path (/c/...), Gpg4win only C:\..., and both read a relative one (ING-65).
            env.put("GNUPGHOME", tmp.relativize(gnupg).toString());
            Optional<GitRunner.Result> done = git.runIsolated(tmp, List.of("verify-tag", "--raw", oid), env, timeout);
            if (done.isEmpty()) {
                return TagSignature.of(TagSignature.Status.UNTRUSTED, "", "git verify-tag timed out after " + timeout.toSeconds()
                        + " s and was stopped");
            }
            GitRunner.Result r = done.get();
            String output = r.out() + "\n" + r.stderr();
            return interpret(r.exitCode(), output, kind, allowed);
        } catch (IOException e) {
            throw new IngotException("cannot prepare the verification of a tag signature in " + tmp + ": " + e.getMessage(), e);
        } finally {
            deleteQuietly(tmp);
        }
    }

    private static void writeNew(Path file, byte[] content) throws IOException {
        Files.write(file, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    /** The configuration of the temporary repository: the only configuration git reads for the check. */
    private static String config(boolean sha256, Path signers, Programs programs) {
        return "[core]\n\trepositoryformatversion = " + (sha256 ? 1 : 0) + "\n\tbare = true\n"
                + (sha256 ? "[extensions]\n\tobjectformat = sha256\n" : "")
                + "[gpg]\n\tprogram = " + quote(programs.gpg()) + "\n\tminTrustLevel = undefined\n"
                + "[gpg \"openpgp\"]\n\tprogram = " + quote(programs.gpg()) + "\n"
                + "[gpg \"ssh\"]\n\tprogram = " + quote(programs.ssh()) + "\n\tallowedSignersFile = " + quote(signers.toString())
                + "\n";
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /**
     * What the output of {@code git verify-tag --raw} says. Success needs exit code 0 and the
     * verifier's own success line naming a key; the key must be one of {@code allowed}.
     */
    static TagSignature interpret(int exitCode, String output, Kind kind, List<TrustPolicy.Signer> allowed) {
        if (kind == Kind.SSH) {
            Matcher good = SSH_GOOD.matcher(output);
            if (exitCode == 0 && good.find()) {
                String principal = good.group(1);
                String id = "ssh:" + good.group(2);
                for (TrustPolicy.Signer s : allowed) {
                    if (s.kind() == TrustPolicy.Kind.SSH && s.name().equals(principal) && s.id().equals(id)) {
                        return TagSignature.verified(id, id);
                    }
                }
                return TagSignature.of(TagSignature.Status.UNTRUSTED, id, "the key is not one of the rule's signers");
            }
            Matcher key = SSH_KEY.matcher(output);
            String found = key.find() ? "ssh:" + key.group(1) : "";
            return TagSignature.of(TagSignature.Status.UNTRUSTED, found, sshReason(output));
        }
        String validsig = status(output, "VALIDSIG");
        if (exitCode == 0 && status(output, "GOODSIG") != null && validsig != null) {
            String[] f = validsig.split(" ");
            String primary = f[f.length - 1];
            String id = "openpgp:" + primary;
            if (OpenPgpKeys.FINGERPRINT.matcher(primary).matches()) {
                for (TrustPolicy.Signer s : allowed) {
                    if (s.kind() == TrustPolicy.Kind.OPENPGP && s.id().equals(id)) {
                        return TagSignature.verified(id, id);
                    }
                }
            }
            return TagSignature.of(TagSignature.Status.UNTRUSTED, id, "the key is not one of the rule's signers");
        }
        String errsig = status(output, "ERRSIG");
        if (errsig != null) {
            String[] f = errsig.split(" ");
            String key = f.length >= 7 && OpenPgpKeys.FINGERPRINT.matcher(f[6]).matches() ? f[6] : f[0];
            return TagSignature.of(TagSignature.Status.UNTRUSTED, "openpgp:" + key,
                    status(output, "NO_PUBKEY") != null ? "the key is not one of the rule's signers" : "gpg cannot check the signature");
        }
        for (String bad : List.of("BADSIG", "EXPKEYSIG", "REVKEYSIG", "EXPSIG")) {
            String line = status(output, bad);
            if (line != null) {
                String reason = switch (bad) {
                    case "BADSIG" -> "the signature does not match the tag";
                    case "EXPKEYSIG" -> "the key has expired";
                    case "REVKEYSIG" -> "the key is revoked";
                    default -> "the signature has expired";
                };
                return TagSignature.of(TagSignature.Status.UNTRUSTED, "openpgp:" + line.split(" ")[0], reason);
            }
        }
        return TagSignature.of(TagSignature.Status.UNTRUSTED, "", "git verify-tag failed: " + firstLine(output));
    }

    private static String sshReason(String output) {
        if (output.contains("No principal matched")) {
            return "the key is not one of the rule's signers";
        }
        if (output.contains("Signature verification failed") || output.contains("incorrect signature")) {
            return "the signature does not match the tag";
        }
        return "git verify-tag failed: " + firstLine(output);
    }

    /** The arguments of the first {@code [GNUPG:] <keyword>} status line, or {@code null}. */
    private static String status(String output, String keyword) {
        String prefix = "[GNUPG:] " + keyword + " ";
        for (String line : output.split("\n")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).strip();
            }
        }
        return null;
    }

    private static String firstLine(String output) {
        for (String line : output.split("\n")) {
            if (!line.isBlank() && !line.startsWith("[GNUPG:]")) {
                String s = line.strip();
                return s.length() > 200 ? s.substring(0, 200) : s;
            }
        }
        return "no output";
    }

    private static void deleteQuietly(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best effort: a leftover holds public keys only.
                }
            });
        } catch (IOException ignored) {
            // Same as above.
        }
    }
}
