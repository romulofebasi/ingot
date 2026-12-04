package br.com.febasi.ingot.source;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The git URLs Ingot hands to git, and those it refuses (ING-71). */
class GitUrlTest {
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
}
