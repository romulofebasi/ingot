package br.com.febasi.ingot.trust;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The trust policy that applies to a project (ADR-0022, docs/trust.md): its mode and, for each
 * package, the rule that names the signers its tags must be signed by.
 *
 * <p>Rules come from the root manifest ({@code [trust-packages]}) and from the organization
 * policy file it pins by hash. For a package, the most specific rule that matches wins: an
 * exact package path, then the longest path prefix (whole segments), then {@code *}. When the
 * manifest and the policy file have a rule with the same key, the manifest's applies, because
 * the manifest is the file that chose the policy in the first place. A malformed policy, a
 * policy file that does not match its pinned hash, a key file that does not match its
 * fingerprint and a rule that names an unknown signer all fail: nothing is skipped.
 */
public final class TrustPolicy {
    /** How a signer's key is verified. Sigstore (gitsign) is the reserved extension point, not implemented. */
    public enum Kind {
        SSH, OPENPGP
    }

    /**
     * A signer the policy trusts.
     *
     * @param id what ingot.lock records: {@code ssh:SHA256:...} or {@code openpgp:<fingerprint>}
     * @param key for SSH the line {@code <type> <base64>}, for OpenPGP the binary key packets
     * @param origin the file that declares it, for messages
     */
    public record Signer(String name, Kind kind, String id, byte[] key, String origin) {}

    /**
     * The rule for some packages: the signers one of which must have signed the tag, or
     * {@code unsigned} when the packages are exempt. With {@code bound}, the signed tag message
     * must name the package too (ING-60).
     */
    public record Rule(String match, List<Signer> signers, boolean unsigned, String origin, boolean bound) {
        public Rule {
            signers = List.copyOf(signers);
        }

        /** Whether {@code id} is one of this rule's signers. */
        public boolean trusts(String id) {
            return signers.stream().anyMatch(s -> s.id().equals(id));
        }

        /** {@code "<match>" (<origin>)}, for messages. */
        public String describe() {
            return "the trust rule \"" + match + "\" (" + origin + ")";
        }

        /** The signers, as {@code name (id)}, for messages. */
        public String signerList() {
            return String.join(", ", signers.stream().map(s -> s.name() + " (" + s.id() + ")").toList());
        }
    }

    /** No trust policy: tags are not checked. */
    public static final TrustPolicy OFF = new TrustPolicy(TrustMode.OFF, Map.of());

    private final TrustMode mode;
    private final Map<String, Rule> rules;

    private TrustPolicy(TrustMode mode, Map<String, Rule> rules) {
        this.mode = mode;
        this.rules = rules;
    }

    public TrustMode mode() {
        return mode;
    }

    /** The rule that applies to the package {@code path}, if any. */
    public Optional<Rule> rule(String path) {
        Rule best = null;
        int bestScore = -2;
        for (Rule r : rules.values()) {
            int score = r.match().equals("*") ? -1
                    : path.equals(r.match()) || path.startsWith(r.match() + "/") ? r.match().length() : -2;
            if (score > bestScore) {
                best = r;
                bestScore = score;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * The policy {@code declared} in the root manifest of the project in {@code projectDir}, with
     * its policy file and key files read and checked.
     *
     * @throws IngotException when anything about it is wrong
     */
    public static TrustPolicy load(TrustInfo declared, Path projectDir) {
        TrustMode mode = declared.effectiveMode();
        if (mode == TrustMode.OFF) {
            return OFF;
        }
        Path root = projectDir.toAbsolutePath().normalize();
        String manifest = "ingot.toml";
        Map<String, Signer> signers = new LinkedHashMap<>();
        Map<String, Rule> rules = new LinkedHashMap<>();
        if (declared.policy() != null) {
            String file = declared.policy().file();
            Path path = inside(root, root, file, "the trust policy file");
            byte[] bytes = read(path, "the trust policy file " + file);
            String hash = "sha256:" + sha256(bytes);
            if (!hash.equals(declared.policy().hash())) {
                throw new IngotException("the trust policy file " + file + " has hash " + hash + ", but ingot.toml pins "
                        + declared.policy().hash() + ". If the new policy is intended, update the hash in [trust] so the change"
                        + " is visible in review.");
            }
            TrustInfo policy = TrustParser.policy(file, new String(bytes, StandardCharsets.UTF_8));
            Path base = path.getParent();
            policy.signers().values().forEach(s -> signers.put(s.name(), signer(s, root, base, file)));
            for (TrustInfo.Rule r : policy.packages().values()) {
                rules.put(r.match(), rule(r, signers, file, file));
            }
        }
        Map<String, Signer> all = new LinkedHashMap<>(signers);
        for (TrustInfo.Signer s : declared.signers().values()) {
            if (all.containsKey(s.name())) {
                throw new IngotException("the signer \"" + s.name() + "\" is declared both in ingot.toml and in the trust policy file "
                        + declared.policy().file() + "; give one of them another name");
            }
            all.put(s.name(), signer(s, root, root, manifest));
        }
        for (TrustInfo.Rule r : declared.packages().values()) {
            rules.put(r.match(), rule(r, all, manifest, manifest));
        }
        return new TrustPolicy(mode, Map.copyOf(rules));
    }

    private static Rule rule(TrustInfo.Rule r, Map<String, Signer> known, String origin, String where) {
        List<Signer> out = new ArrayList<>();
        for (String name : r.signers()) {
            Signer s = known.get(name);
            if (s == null) {
                throw new IngotException(where + ": [" + TrustParser.PACKAGES + "] \"" + r.match() + "\" names the signer \"" + name
                        + "\", which is not declared in [" + TrustParser.SIGNERS + "]" + (where.equals("ingot.toml")
                                ? " of ingot.toml or of the trust policy file" : " of the same file"));
            }
            out.add(s);
        }
        return new Rule(r.match(), out, r.unsigned(), origin, r.bound());
    }

    private static Signer signer(TrustInfo.Signer s, Path root, Path base, String origin) {
        if (s.ssh() != null) {
            SshKeys.Key key = SshKeys.parse(s.ssh());
            return new Signer(s.name(), Kind.SSH, "ssh:" + key.fingerprint(), key.line().getBytes(StandardCharsets.US_ASCII), origin);
        }
        Path file = inside(root, base, s.openpgp(), "the key file of the signer \"" + s.name() + "\"");
        byte[] packets;
        List<String> primary;
        try {
            packets = OpenPgpKeys.binary(read(file, "the key file " + s.openpgp() + " of the signer \"" + s.name() + "\""));
            primary = OpenPgpKeys.primaryFingerprints(packets);
        } catch (IllegalArgumentException e) {
            throw new IngotException(origin + ": the key file " + s.openpgp() + " of the signer \"" + s.name() + "\" cannot be read: "
                    + e.getMessage());
        }
        if (primary.size() != 1) {
            throw new IngotException(origin + ": the key file " + s.openpgp() + " of the signer \"" + s.name() + "\" holds "
                    + primary.size() + " primary keys; export exactly one, with gpg --export <fingerprint>");
        }
        if (!primary.get(0).equals(s.fingerprint())) {
            throw new IngotException(origin + ": the key file " + s.openpgp() + " of the signer \"" + s.name() + "\" holds the key "
                    + primary.get(0) + ", not the fingerprint " + s.fingerprint() + " the policy states");
        }
        return new Signer(s.name(), Kind.OPENPGP, "openpgp:" + s.fingerprint(), packets, origin);
    }

    /** {@code base/relative}, which must stay inside {@code root}. */
    private static Path inside(Path root, Path base, String relative, String what) {
        Path p = base.resolve(relative).normalize();
        if (!p.startsWith(root)) {
            throw new IngotException(what + " " + relative + " is outside the project " + root);
        }
        return p;
    }

    private static byte[] read(Path file, String what) {
        try {
            return Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            throw new IngotException(what + " does not exist (" + file + ")");
        } catch (IOException e) {
            throw new IngotException("cannot read " + what + " (" + file + "): " + e.getMessage(), e);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
