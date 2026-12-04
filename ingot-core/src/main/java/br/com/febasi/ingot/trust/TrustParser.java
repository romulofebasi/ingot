package br.com.febasi.ingot.trust;

import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads trust declarations (docs/trust.md) from a root manifest and from an organization policy
 * file. Anything outside the documented shape is an error with its position: a policy is never
 * read with a meaning other than the one written.
 */
public final class TrustParser {
    /** The top-level tables of a manifest that declare trust. */
    public static final String TRUST = "trust";
    public static final String SIGNERS = "trust-signers";
    public static final String PACKAGES = "trust-packages";
    /** The value of a rule that exempts its packages from the check. */
    public static final String UNSIGNED = "unsigned";
    /** The value of {@code bind} that requires the signed tag message to name the package (ING-60). */
    public static final String BIND_MESSAGE = "message";
    private static final Set<String> RULE_KEYS = Set.of("signers", "bind");
    /** The format version a policy file declares in {@code trust-version}. */
    public static final long POLICY_VERSION = 1;

    private static final Set<String> TRUST_KEYS = Set.of("mode", "policy");
    private static final Set<String> POLICY_KEYS = Set.of("file", "hash");
    private static final Set<String> POLICY_FILE_KEYS = Set.of("trust-version", SIGNERS, PACKAGES);
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9._~-]+");
    private static final Pattern HASH = Pattern.compile("sha256:[0-9a-f]{64}");

    private TrustParser() {}

    /** The declarations of a root manifest; each table may be {@code null}. */
    public static TrustInfo manifest(TomlTable trust, TomlTable signers, TomlTable packages) {
        TrustMode mode = null;
        TrustInfo.PolicyFile policy = null;
        if (trust != null) {
            for (String key : trust.keys()) {
                if (!TRUST_KEYS.contains(key)) {
                    throw new TomlException(trust.entry(key).keyPosition(), "unknown key \"" + key
                            + "\" in [trust] (expected mode or policy)");
                }
            }
            TomlTable.Entry m = trust.entry("mode");
            if (m != null) {
                mode = m.value() instanceof String s ? TrustMode.of(s).orElse(null) : null;
                if (mode == null) {
                    throw new TomlException(m.valuePosition(), "mode must be \"off\", \"report\" or \"require\"");
                }
            }
            TomlTable.Entry p = trust.entry("policy");
            if (p != null) {
                policy = policyFile(p);
            }
        }
        return new TrustInfo(mode, policy, signers(signers), packages(packages));
    }

    /**
     * An organization policy file: {@code trust-version = 1}, {@code [trust-signers]} and
     * {@code [trust-packages]}, nothing else.
     */
    public static TrustInfo policy(String source, String text) {
        TomlTable root = TomlParser.parse(source, text);
        for (String key : root.keys()) {
            if (!POLICY_FILE_KEYS.contains(key)) {
                throw new TomlException(root.entry(key).keyPosition(), "unknown key \"" + key
                        + "\" in a trust policy file (expected trust-version, [" + SIGNERS + "] and [" + PACKAGES + "])");
            }
        }
        TomlTable.Entry v = root.entry("trust-version");
        if (v == null) {
            throw new TomlException(new Position(source, 1, 1), "a trust policy file starts with trust-version = " + POLICY_VERSION);
        }
        if (!(v.value() instanceof Long n) || n != POLICY_VERSION) {
            throw new TomlException(v.valuePosition(), "unsupported trust-version " + v.value() + "; this ingot reads version "
                    + POLICY_VERSION);
        }
        return new TrustInfo(null, null, signers(table(root, SIGNERS)), packages(table(root, PACKAGES)));
    }

    private static TrustInfo.PolicyFile policyFile(TomlTable.Entry p) {
        if (!(p.value() instanceof TomlTable t)) {
            throw new TomlException(p.valuePosition(), "policy must be an inline table { file = \"...\", hash = \"sha256:...\" }");
        }
        for (String key : t.keys()) {
            if (!POLICY_KEYS.contains(key)) {
                throw new TomlException(t.entry(key).keyPosition(), "unknown key \"" + key + "\" in policy (expected file and hash)");
            }
        }
        String file = string(t, "file", p.valuePosition());
        String hash = string(t, "hash", p.valuePosition());
        String problem = relativeFileProblem(file);
        if (problem != null) {
            throw new TomlException(t.entry("file").valuePosition(), "policy file: " + problem);
        }
        if (!HASH.matcher(hash).matches()) {
            throw new TomlException(t.entry("hash").valuePosition(),
                    "policy hash must be sha256: and 64 lower-case hex digits, the SHA-256 of the policy file");
        }
        return new TrustInfo.PolicyFile(file, hash);
    }

    private static Map<String, TrustInfo.Signer> signers(TomlTable t) {
        Map<String, TrustInfo.Signer> out = new LinkedHashMap<>();
        if (t == null) {
            return out;
        }
        for (String name : t.keys()) {
            TomlTable.Entry e = t.entry(name);
            if (!NAME.matcher(name).matches()) {
                throw new TomlException(e.keyPosition(), "signer name \"" + name
                        + "\" must be lower-case letters, digits, '.', '_' and '-', starting with a letter or digit");
            }
            if (!(e.value() instanceof TomlTable s)) {
                throw new TomlException(e.valuePosition(), "signer \"" + name
                        + "\" must be { ssh = \"<public key>\" } or { openpgp = \"<key file>\", fingerprint = \"<hex>\" }");
            }
            for (String key : s.keys()) {
                if (!Set.of("ssh", "openpgp", "fingerprint").contains(key)) {
                    throw new TomlException(s.entry(key).keyPosition(), "unknown key \"" + key + "\" in signer \"" + name
                            + "\" (expected ssh, or openpgp and fingerprint)");
                }
            }
            if (s.has("ssh") == s.has("openpgp")) {
                throw new TomlException(e.valuePosition(), "signer \"" + name + "\" needs exactly one of ssh and openpgp");
            }
            if (s.has("ssh")) {
                if (s.has("fingerprint")) {
                    throw new TomlException(s.entry("fingerprint").keyPosition(), "signer \"" + name
                            + "\": an SSH key is its own fingerprint; drop fingerprint");
                }
                String key = string(s, "ssh", e.valuePosition());
                try {
                    SshKeys.parse(key);
                } catch (IllegalArgumentException ex) {
                    throw new TomlException(s.entry("ssh").valuePosition(), "signer \"" + name + "\": " + ex.getMessage());
                }
                out.put(name, new TrustInfo.Signer(name, key.strip(), null, null));
            } else {
                String file = string(s, "openpgp", e.valuePosition());
                String problem = relativeFileProblem(file);
                if (problem != null) {
                    throw new TomlException(s.entry("openpgp").valuePosition(), "signer \"" + name + "\" key file: " + problem);
                }
                if (!s.has("fingerprint")) {
                    throw new TomlException(e.valuePosition(), "signer \"" + name
                            + "\" needs the fingerprint of its primary key, as `gpg --fingerprint` prints it");
                }
                String fpr = string(s, "fingerprint", e.valuePosition()).replace(" ", "").toUpperCase(Locale.ROOT);
                if (!OpenPgpKeys.FINGERPRINT.matcher(fpr).matches()) {
                    throw new TomlException(s.entry("fingerprint").valuePosition(), "signer \"" + name
                            + "\": fingerprint must be the full 40 or 64 hex digits of the primary key, not a key id");
                }
                out.put(name, new TrustInfo.Signer(name, null, file, fpr));
            }
        }
        return out;
    }

    private static Map<String, TrustInfo.Rule> packages(TomlTable t) {
        Map<String, TrustInfo.Rule> out = new LinkedHashMap<>();
        if (t == null) {
            return out;
        }
        for (String match : t.keys()) {
            TomlTable.Entry e = t.entry(match);
            String problem = matchProblem(match);
            if (problem != null) {
                throw new TomlException(e.keyPosition(), "[" + PACKAGES + "] \"" + match + "\": " + problem);
            }
            if (e.value() instanceof String s) {
                if (!s.equals(UNSIGNED)) {
                    throw new TomlException(e.valuePosition(), "[" + PACKAGES + "] \"" + match
                            + "\" must be an array of signer names or \"" + UNSIGNED + "\"");
                }
                out.put(match, new TrustInfo.Rule(match, List.of(), true));
                continue;
            }
            Object signers = e.value();
            Position at = e.valuePosition();
            boolean bound = false;
            if (e.value() instanceof TomlTable table) {
                // The table form (ING-60): { signers = [...], bind = "message" }.
                for (String key : table.keys()) {
                    if (!RULE_KEYS.contains(key)) {
                        throw new TomlException(table.entry(key).keyPosition(), "unknown key \"" + key + "\" in [" + PACKAGES + "] \"" + match
                                + "\" (expected signers and bind)");
                    }
                }
                TomlTable.Entry s = table.entry("signers");
                if (s == null) {
                    throw new TomlException(e.valuePosition(), "[" + PACKAGES + "] \"" + match
                            + "\" needs signers = [...]; to exempt it, write \"" + UNSIGNED + "\" instead of a table");
                }
                signers = s.value();
                at = s.valuePosition();
                TomlTable.Entry b = table.entry("bind");
                if (b != null) {
                    if (!(b.value() instanceof String v) || !v.equals(BIND_MESSAGE)) {
                        throw new TomlException(b.valuePosition(), "[" + PACKAGES + "] \"" + match + "\": bind must be \"" + BIND_MESSAGE
                                + "\", the only binding there is (docs/trust.md#binding-a-signature-to-the-package)");
                    }
                    bound = true;
                }
            }
            if (!(signers instanceof List<?> list) || list.isEmpty()) {
                throw new TomlException(at, "[" + PACKAGES + "] \"" + match
                        + "\" must be a non-empty array of signer names, a table { signers = [...], bind = \"" + BIND_MESSAGE
                        + "\" }, or \"" + UNSIGNED + "\" to exempt it");
            }
            List<String> names = new ArrayList<>();
            for (Object o : list) {
                if (!(o instanceof String n) || !NAME.matcher(n).matches() || names.contains(n)) {
                    throw new TomlException(at, "[" + PACKAGES + "] \"" + match
                            + "\" must list signer names, each once, found " + o);
                }
                names.add(n);
            }
            out.put(match, new TrustInfo.Rule(match, names, false, bound));
        }
        return out;
    }

    /**
     * Returns {@code null} when {@code match} is {@code *} or a package path or prefix: a host,
     * optionally followed by segments, without a trailing slash.
     */
    static String matchProblem(String match) {
        if (match.equals("*")) {
            return null;
        }
        String[] segments = match.split("/", -1);
        if (!segments[0].contains(".")) {
            return "a rule names a package path or a prefix of one, starting with a host such as github.com, or * for every package";
        }
        for (String s : segments) {
            if (s.isEmpty() || s.equals(".") || s.equals("..") || !SEGMENT.matcher(s).matches()) {
                return "invalid segment \"" + s + "\" (no empty, '.' or '..' segments, and no trailing '/')";
            }
        }
        return null;
    }

    /** Returns {@code null} when {@code file} is a relative path that stays inside its directory. */
    static String relativeFileProblem(String file) {
        if (file.isEmpty() || file.startsWith("/") || file.contains("\\") || file.contains(":")) {
            return "must be a path relative to the file that declares it, separated by '/'";
        }
        for (String s : file.split("/", -1)) {
            if (s.isEmpty() || s.equals(".") || s.equals("..")) {
                return "must not contain empty, '.' or '..' segments";
            }
        }
        return null;
    }

    private static String string(TomlTable t, String key, Position at) {
        TomlTable.Entry e = t.entry(key);
        if (e == null) {
            throw new TomlException(at, "missing " + key);
        }
        if (!(e.value() instanceof String s)) {
            throw new TomlException(e.valuePosition(), key + " must be a string");
        }
        return s;
    }

    private static TomlTable table(TomlTable root, String key) {
        TomlTable.Entry e = root.entry(key);
        if (e == null) {
            return null;
        }
        if (e.value() instanceof TomlTable t) {
            return t;
        }
        throw new TomlException(e.keyPosition(), "\"" + key + "\" must be a table, written [" + key + "]");
    }
}
