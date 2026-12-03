package br.com.febasi.ingot.sbom;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PurlTest {
    private static final String COMMIT = "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a";

    @Test
    void githubPackagesUseTheGithubType() {
        assertEquals("pkg:github/acme/money-java@1.4.2",
                Purl.git("github.com/Acme/Money-Java", "", "1.4.2", COMMIT, "https://github.com/Acme/Money-Java.git"));
        assertEquals("pkg:github/acme/mono@1.2.0#lib",
                Purl.git("github.com/acme/mono/lib", "lib", "1.2.0", COMMIT, "https://github.com/acme/mono.git"));
        assertEquals("pkg:github/acme/money-java@" + COMMIT,
                Purl.git("github.com/acme/money-java", "", "rev", COMMIT, "https://github.com/acme/money-java.git"), "a revision is its commit");
    }

    @Test
    void otherHostsAreGenericWithTheirSourceAndCommit() {
        assertEquals("pkg:generic/gitlab.com/acme/tools/money@2.0.0-rc.1%2Bbuild.5?vcs_url=git%2Bhttps:%2F%2Fgitlab.com%2Facme%2Ftools%2Fmoney.git%40"
                + COMMIT, Purl.git("gitlab.com/acme/tools/money", "", "2.0.0-rc.1+build.5", COMMIT, "https://gitlab.com/acme/tools/money.git"));
        assertEquals("pkg:generic/git.example.com/mono@1.0.0?vcs_url=git%2Bhttps:%2F%2Fgit.example.com%2Fmono.git%40" + COMMIT + "#libs/core",
                Purl.git("git.example.com/mono/libs/core", "libs/core", "1.0.0", COMMIT, "https://git.example.com/mono.git"));
    }

    @Test
    void mavenArtifacts() {
        assertEquals("pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.18.2",
                Purl.maven("com.fasterxml.jackson.core:jackson-databind", "2.18.2"));
        assertEquals("pkg:maven/org.example/native@1.0?classifier=linux-x86_64&type=zip", Purl.maven("org.example:native:zip:linux-x86_64", "1.0"));
        assertEquals("pkg:maven/org.example/bom@1.0?type=pom", Purl.maven("org.example:bom:pom", "1.0"));
    }
}
