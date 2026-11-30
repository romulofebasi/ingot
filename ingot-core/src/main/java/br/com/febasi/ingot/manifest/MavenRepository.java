package br.com.febasi.ingot.manifest;

import java.util.List;

/**
 * A Maven repository of {@code [maven-repositories]} (docs/manifest.md), used only by the
 * standalone resolution of {@code maven:} coordinates (ingot-maven-resolver, ING-34). The core
 * reads and validates it and never contacts it. Credentials are never part of it.
 *
 * @param id the key, which names the repository in credentials ({@value #CENTRAL} replaces Maven Central)
 * @param url an {@code https} URL, or {@code http} when {@code allowHttp} is set
 * @param allowHttp whether plain {@code http} is accepted for this repository
 * @param groups group ids pinned to this repository: an artifact whose group is one of them, or
 *     below one of them ({@code com.acme} covers {@code com.acme.billing}), is requested from this
 *     repository only, never from Maven Central or another repository
 */
public record MavenRepository(String id, String url, boolean allowHttp, List<String> groups) {
    /** The id of Maven Central; declaring it replaces the default URL, for a mirror or a proxy. */
    public static final String CENTRAL = "central";
    /** Maven Central, used when the root manifest does not declare {@value #CENTRAL}. */
    public static final String CENTRAL_URL = "https://repo.maven.apache.org/maven2/";

    public MavenRepository {
        groups = groups == null ? List.of() : List.copyOf(groups);
    }

    /** A repository without pinned groups. */
    public MavenRepository(String id, String url, boolean allowHttp) {
        this(id, url, allowHttp, List.of());
    }

    /** Whether {@code group} is pinned to this repository. */
    public boolean pins(String group) {
        for (String g : groups) {
            if (group.equals(g) || group.startsWith(g + ".")) {
                return true;
            }
        }
        return false;
    }
}
