package br.com.febasi.ingot.manifest;

/**
 * A Maven repository of {@code [maven-repositories]} (docs/manifest.md), used only by the
 * standalone resolution of {@code maven:} coordinates (ingot-maven-resolver, ING-34). The core
 * reads and validates it and never contacts it. Credentials are never part of it.
 *
 * @param id the key, which names the repository in credentials ({@value #CENTRAL} replaces Maven Central)
 * @param url an {@code https} URL, or {@code http} when {@code allowHttp} is set
 * @param allowHttp whether plain {@code http} is accepted for this repository
 */
public record MavenRepository(String id, String url, boolean allowHttp) {
    /** The id of Maven Central; declaring it replaces the default URL, for a mirror or a proxy. */
    public static final String CENTRAL = "central";
    /** Maven Central, used when the root manifest does not declare {@value #CENTRAL}. */
    public static final String CENTRAL_URL = "https://repo.maven.apache.org/maven2/";
}
