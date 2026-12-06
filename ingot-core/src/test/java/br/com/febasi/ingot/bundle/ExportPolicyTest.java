package br.com.febasi.ingot.bundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.toml.TomlException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * ING-82: the export policy of a trusted worker that exports a pull request's lock before it
 * merges. It decides from the lock alone which repositories the worker may read.
 */
class ExportPolicyTest {
    private static final String C1 = "1111111111111111111111111111111111111111";
    private static final String C2 = "2222222222222222222222222222222222222222";
    private static final String HASH = "sha256:" + "a".repeat(64);
    private static final String MONEY = "example.com/acme/money";

    private static final String POLICY = """
            [[allow]]
            host = "github.com"
            prefix = "acme/"
            """;

    private static final String BASE_POLICY = "packages = \"base\"\n\n" + POLICY;

    private static LockEntry entry(String path, String version, String source, String commit) {
        return new LockEntry(path, version, source, version.equals("rev") ? "" : "v" + version, commit, HASH, List.of());
    }

    private static Lockfile lock(LockEntry... entries) {
        return new Lockfile(List.of(entries));
    }

    private static List<ExportPolicy.Violation> check(String policy, String url) {
        return ExportPolicy.parse("policy.toml", policy).check(lock(entry(MONEY, "1.4.0", url, C1)), Optional.empty(), Set.of());
    }

    private static String rule(String policy, String url) {
        List<ExportPolicy.Violation> v = check(policy, url);
        assertEquals(1, v.size(), url + ": " + v);
        assertEquals(MONEY, v.getFirst().pkg(), url);
        return v.getFirst().rule();
    }

    @Test
    void repositoriesUnderAnAllowedHostAndPrefixPass() {
        for (String url : List.of("https://github.com/acme/money.git", "https://github.com/acme/money", "git@github.com:acme/money.git",
                "ssh://git@github.com/acme/money.git", "https://GitHub.com/acme/money.git", "https://github.com/acme/platform/money.git")) {
            assertEquals(List.of(), check(POLICY, url), url);
        }
    }

    @Test
    void anotherHostIsRefused() {
        assertEquals("host", rule(POLICY, "https://gitlab.com/acme/money.git"));
        assertEquals("host", rule(POLICY, "https://github.com.evil.example/acme/money.git"));
        assertEquals("host", rule(POLICY, "git@evil.example:acme/money.git"));
        // An explicit port is another authority, never the policy's.
        assertEquals("host", rule(POLICY, "https://github.com:8443/acme/money.git"));
    }

    @Test
    void anotherPrefixIsRefusedOnWholeSegments() {
        assertEquals("prefix", rule(POLICY, "https://github.com/other/money.git"));
        assertEquals("prefix", rule(POLICY, "https://github.com/acmeevil/money.git"));
        assertEquals("prefix", rule(POLICY, "https://github.com/acme"));
    }

    @Test
    void aSchemeOutsideTheRuleIsRefused() {
        assertEquals("scheme", rule(POLICY, "git://github.com/acme/money.git"));
        String sshOnly = POLICY + "schemes = [\"ssh\"]\n";
        assertEquals("scheme", rule(sshOnly, "https://github.com/acme/money.git"));
        assertEquals(List.of(), check(sshOnly, "git@github.com:acme/money.git"));
    }

    @Test
    void encodedAndTrickyUrlsAreRefused() {
        List<String> tricky = List.of(
                "https://github.com/acme/%2e%2e/evil/money.git",
                "https://github.com/acme/../evil/money.git",
                "https://github.com/acme/./money.git",
                "https://github.com/acme//money.git",
                "https://github.com/acme/money.git/",
                "https://github.com/acme/money%2Fevil.git",
                "https://github.com/acme/money.git?ref=evil",
                "https://github.com/acme/money.git#evil",
                "https://github.com/acme/monеy.git",
                "https://github.com/acme\\..\\evil/money.git",
                "git@github.com:acme/../evil/money.git",
                "ssh://git@github.com/acme/%2e%2e/evil/money.git");
        for (String url : tricky) {
            assertEquals("url", rule(POLICY, url), url);
        }
    }

    @Test
    void localRepositoriesAreNeverAllowed() {
        assertEquals("local", rule(POLICY, "file:///home/runner/acme/money.git"));
        assertEquals("local", rule(POLICY, "/home/runner/acme/money.git"));
    }

    @Test
    void aUrlGitWouldRefuseIsRefusedByThePolicyToo() {
        // Defense in depth: an entry built without the lock parser is still checked.
        assertEquals("url", rule(POLICY, "ext::sh -c touch% /tmp/pwned"));
        assertEquals("url", rule(POLICY, "https://token@github.com/acme/money.git"));
    }

    @Test
    void everyViolationIsReportedNamingThePackageAndTheRule() {
        ExportPolicy policy = ExportPolicy.parse("policy.toml", POLICY);
        Lockfile lock = lock(entry("example.com/acme/a", "1.0.0", "https://evil.example/acme/a.git", C1),
                entry("example.com/acme/b", "1.0.0", "https://github.com/acme/b.git", C1),
                entry("example.com/acme/c", "1.0.0", "https://github.com/other/c.git", C1));
        IngotException e = assertThrows(IngotException.class, () -> policy.enforce(lock, Optional.empty(), Set.of()));
        assertTrue(e.getMessage().contains("example.com/acme/a") && e.getMessage().contains("rule host"), e.getMessage());
        assertTrue(e.getMessage().contains("example.com/acme/c") && e.getMessage().contains("rule prefix"), e.getMessage());
        assertTrue(!e.getMessage().contains("example.com/acme/b"), e.getMessage());
    }

    private static List<String> rules(String policy, Lockfile pr, Lockfile base, Set<String> allowNew) {
        List<String> out = new ArrayList<>();
        for (ExportPolicy.Violation v : ExportPolicy.parse("policy.toml", policy).check(pr, Optional.of(base), allowNew)) {
            out.add(v.pkg() + " " + v.rule());
        }
        return out;
    }

    private static final String URL = "https://github.com/acme/money.git";
    private static final Lockfile BASE = lock(entry(MONEY, "1.4.0", URL, C1));

    @Test
    void inBaseModeARaisedVersionPassesAndAnUnchangedOneToo() {
        assertEquals(List.of(), rules(BASE_POLICY, lock(entry(MONEY, "1.5.0", URL, C2)), BASE, Set.of()));
        assertEquals(List.of(), rules(BASE_POLICY, lock(entry(MONEY, "1.4.0", URL, C1)), BASE, Set.of()));
    }

    @Test
    void inBaseModeANewPackageIsRefusedUnlessExplicitlyAllowed() {
        Lockfile pr = lock(entry(MONEY, "1.4.0", URL, C1), entry("example.com/acme/decimal", "0.9.1", "https://github.com/acme/decimal.git", C2));
        assertEquals(List.of("example.com/acme/decimal new-package"), rules(BASE_POLICY, pr, BASE, Set.of()));
        assertEquals(List.of(), rules(BASE_POLICY, pr, BASE, Set.of("example.com/acme/decimal")));
    }

    @Test
    void anExplicitlyAllowedNewPackageStillNeedsAnAllowedRepository() {
        Lockfile pr = lock(entry(MONEY, "1.4.0", URL, C1), entry("example.com/acme/decimal", "0.9.1", "https://evil.example/decimal.git", C2));
        assertEquals(List.of("example.com/acme/decimal host"), rules(BASE_POLICY, pr, BASE, Set.of("example.com/acme/decimal")));
    }

    @Test
    void inBaseModeADowngradeAMovedVersionOrAnotherSourceIsRefused() {
        assertEquals(List.of(MONEY + " raised-version"), rules(BASE_POLICY, lock(entry(MONEY, "1.3.0", URL, C2)), BASE, Set.of()));
        assertEquals(List.of(MONEY + " same-version"), rules(BASE_POLICY, lock(entry(MONEY, "1.4.0", URL, C2)), BASE, Set.of()));
        assertEquals(List.of(MONEY + " revision"), rules(BASE_POLICY, lock(entry(MONEY, "rev", URL, C2)), BASE, Set.of()));
        assertEquals(List.of(MONEY + " source"),
                rules(BASE_POLICY, lock(entry(MONEY, "1.5.0", "https://github.com/acme/money-fork.git", C2)), BASE, Set.of()));
    }

    @Test
    void aRevisionPassesOnlyUnchangedFromTheBaseLock() {
        // No tag vouches for the commit of a rev entry, so a reviewer cannot tell what it is.
        List<ExportPolicy.Violation> any = ExportPolicy.parse("policy.toml", POLICY)
                .check(lock(entry(MONEY, "rev", URL, C1)), Optional.empty(), Set.of());
        assertEquals(List.of("revision"), any.stream().map(ExportPolicy.Violation::rule).toList());
        Lockfile baseRev = lock(entry(MONEY, "rev", URL, C1));
        assertEquals(List.of(), rules(BASE_POLICY, lock(entry(MONEY, "rev", URL, C1)), baseRev, Set.of()));
        assertEquals(List.of(MONEY + " revision"), rules(BASE_POLICY, lock(entry(MONEY, "rev", URL, C2)), baseRev, Set.of()));
        assertEquals(List.of(MONEY + " revision"), rules(BASE_POLICY, lock(entry(MONEY, "rev", URL, C2)), baseRev, Set.of(MONEY)));
    }

    @Test
    void baseModeNeedsTheBaseLockAndAllowNewNeedsBaseMode() {
        Lockfile pr = lock(entry(MONEY, "1.4.0", URL, C1));
        ExportPolicy base = ExportPolicy.parse("policy.toml", BASE_POLICY);
        IngotException missing = assertThrows(IngotException.class, () -> base.enforce(pr, Optional.empty(), Set.of()));
        assertTrue(missing.getMessage().contains("base lock"), missing.getMessage());
        ExportPolicy any = ExportPolicy.parse("policy.toml", POLICY);
        IngotException allowNew = assertThrows(IngotException.class, () -> any.enforce(pr, Optional.empty(), Set.of(MONEY)));
        assertTrue(allowNew.getMessage().contains("packages = \"base\""), allowNew.getMessage());
        IngotException baseLock = assertThrows(IngotException.class, () -> any.enforce(pr, Optional.of(BASE), Set.of()));
        assertTrue(baseLock.getMessage().contains("packages = \"base\""), baseLock.getMessage());
        IngotException unknown = assertThrows(IngotException.class,
                () -> base.enforce(pr, Optional.of(BASE), Set.of("example.com/acme/typo")));
        assertTrue(unknown.getMessage().contains("example.com/acme/typo"), unknown.getMessage());
    }

    @Test
    void malformedPoliciesAreRefused() {
        for (String bad : List.of(
                "",
                "packages = \"some\"\n" + POLICY,
                "unknown = 1\n" + POLICY,
                "[[allow]]\nprefix = \"acme/\"\n",
                "[[allow]]\nhost = \"github.com\"\n",
                "[[allow]]\nhost = \"github.com\"\nprefix = \"\"\n",
                "[[allow]]\nhost = \"github.com\"\nprefix = \"acme/../\"\n",
                "[[allow]]\nhost = \"github.com\"\nprefix = \"%61cme/\"\n",
                "[[allow]]\nhost = \"github.com/acme\"\nprefix = \"acme/\"\n",
                "[[allow]]\nhost = \"user@github.com\"\nprefix = \"acme/\"\n",
                "[[allow]]\nhost = \"github.com\"\nprefix = \"acme/\"\nschemes = [\"file\"]\n",
                "[[allow]]\nhost = \"github.com\"\nprefix = \"acme/\"\nschemes = []\n",
                "[[allow]]\nhost = \"github.com\"\nprefix = \"acme/\"\nother = 1\n")) {
            assertThrows(TomlException.class, () -> ExportPolicy.parse("policy.toml", bad), bad);
        }
    }
}
