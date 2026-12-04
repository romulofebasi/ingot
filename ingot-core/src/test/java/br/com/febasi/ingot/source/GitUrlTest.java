package br.com.febasi.ingot.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The git URLs Ingot hands to git, and those it refuses (ING-71, ING-72, ING-73). */
class GitUrlTest {
    /** A synthetic value shaped like a token; it is not a credential anywhere. */
    private static final String TOKEN = "ingot-synthetic-token-0000";

    @ParameterizedTest
    @ValueSource(strings = {
        "https://github.com/acme/money-java.git",
        "https://git.example.com:8443/team/lib.git",
        "https://[::1]/acme/lib.git",
        "ssh://git@github.com/acme/money-java.git",
        "ssh://git@git.example.com:2222/acme/lib.git",
        "git@github.com:acme/money-java.git",
        "git@gitlab.com:group/sub/lib.git",
        "github.com:acme/lib.git",
        "git://127.0.0.1:9418/acme/lib",
        "file:///tmp/repos/lib",
        "file:///C:/repos/lib",
        "/srv/git/lib.git",
        "C:/repos/lib",
        "C:\\repos\\lib",
    })
    void acceptsEveryDocumentedForm(String url) {
        assertNull(GitUrl.problem(url), url);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            --upload-pack=x                            | begins with a dash
            -c                                         | begins with a dash
            ext::sh -c x                               | whitespace
            ext::sh%20-c%20x                           | remote helper
            fd::7                                      | remote helper
            anyhelper::https://example.com/a.git       | remote helper
            http://example.com/acme/lib.git            | not supported
            ftp://example.com/acme/lib.git             | not supported
            git+ssh://example.com/acme/lib.git         | not supported
            ssh://-oProxyCommand=x/acme/lib            | begins with a dash
            ssh://git@-oProxyCommand=x/acme/lib        | begins with a dash
            https:///acme/lib.git                      | no host
            file://relative/lib                        | absolute path
            -oProxyCommand=x@example.com:a.git         | begins with a dash
            -host:acme/lib.git                         | begins with a dash
            git@-oProxyCommand=x:acme/lib.git          | host
            -user@example.com:acme/lib.git             | begins with a dash
            git@example.com:--upload-pack=x            | path
            git@example.com:                           | path
            relative/path/lib                          | is not
            """)
    void refusesOptionsHelpersAndUnknownForms(String url, String why) {
        String problem = GitUrl.problem(url);
        assertNotNull(problem, url);
        assertTrue(problem.contains(why), url + ": " + problem);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com/a\n.git", "https://example.com/a\t.git", "https://example.com/a .git",
        "https://example.com/a\u0000.git", "https://example.com/a\u001b[0m.git", "https://example.com/a\u2028.git",
        "https://example.com/a\u00a0.git", ""})
    void refusesWhitespaceControlCharactersAndEmpty(String url) {
        assertNotNull(GitUrl.problem(url), url);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://user:" + TOKEN + "@example.com/acme/lib.git",
        "https://" + TOKEN + "@example.com/acme/lib.git",
        "https://" + TOKEN + ":x-oauth-basic@example.com/acme/lib.git",
        "https://@example.com/acme/lib.git",
        "HTTPS://user:" + TOKEN + "@example.com/acme/lib.git",
        "https://user:" + TOKEN + "@example.com",
        "git://user:" + TOKEN + "@example.com/acme/lib.git",
        "http://user:" + TOKEN + "@example.com/acme/lib.git",
        "ssh://git:" + TOKEN + "@example.com/acme/lib.git",
        "user:" + TOKEN + "@example.com:acme/lib.git",
    })
    void refusesUserInformationWithoutEchoingIt(String url) {
        String problem = GitUrl.problem(url);
        assertNotNull(problem, url);
        assertTrue(problem.contains("credentials"), url + ": " + problem);
        assertFalse(problem.contains(TOKEN), problem);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ssh://git@example.com/acme/lib.git",
        "ssh://deploy@example.com:2222/acme/lib.git",
        "git@example.com:acme/lib.git",
        "deploy@example.com:acme/lib.git",
        "https://example.com/acme/lib@2.git",
    })
    void acceptsAnSshUserAndAnAtInThePath(String url) {
        assertNull(GitUrl.problem(url), url);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ssh://-oProxyCommand=x/acme/lib",
        "ssh://git@-oProxyCommand=x/acme/lib",
        "ssh://%2doProxyCommand=x/acme/lib",
        "ssh://git@%2DoProxyCommand=x/acme/lib",
        "ssh://%2duser@example.com/acme/lib",
        "ssh://git@[-oProxyCommand=x]/acme/lib",
        "ssh://[-user]@example.com/acme/lib",
        "ssh://git@ex%61mple.com/acme/lib",
        "ssh://git@[::1]/acme/lib",
        "ssh://git@example.com]/acme/lib",
    })
    void refusesAnEncodedOrBracketedSshHostOrUserLikeAPlainDash(String url) {
        assertEquals(GitUrl.problem("ssh://-oProxyCommand=x/acme/lib"), GitUrl.problem(url), url);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
            fatal: unable to access 'https://user:SECRET@example.com/a.git/': 403 | fatal: unable to access 'https://<redacted>@example.com/a.git/': 403
            https://SECRET@example.com/a.git and git://u:SECRET@h/x                | https://<redacted>@example.com/a.git and git://<redacted>@h/x
            https://a@b:SECRET@example.com/a.git                                   | https://<redacted>@example.com/a.git
            ssh://git:SECRET@example.com/a.git                                     | ssh://<redacted>@example.com/a.git
            ssh://git@example.com/a.git                                            | ssh://git@example.com/a.git
            git@example.com:acme/a.git                                             | git@example.com:acme/a.git
            user:SECRET@example.com:acme/a.git                                     | <redacted>@example.com:acme/a.git
            no url here                                                            | no url here
            https://example.com/acme/a@2.git                                       | https://example.com/acme/a@2.git
            """)
    void redactsUserInformationAndKeepsTheRest(String text, String redacted) {
        assertEquals(redacted, GitUrl.redact(text));
    }
}
