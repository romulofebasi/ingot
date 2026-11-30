package br.com.febasi.ingot.maven;

import java.util.Set;

/**
 * A class path of the standalone build (ING-16), with the effective Maven scopes it holds, as
 * Maven builds them: compile with {@code compile} and {@code provided}, runtime with
 * {@code compile} and {@code runtime}, test with all of them.
 */
public enum MavenScope {
    COMPILE(Set.of("compile", "provided")),
    RUNTIME(Set.of("compile", "runtime")),
    TEST(Set.of("compile", "provided", "runtime", "test"));

    private final Set<String> scopes;

    MavenScope(Set<String> scopes) {
        this.scopes = scopes;
    }

    /** Whether an artifact of effective Maven scope {@code scope} is on this class path. */
    public boolean includes(String scope) {
        return scopes.contains(scope);
    }
}
