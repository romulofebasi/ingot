package br.com.febasi.ingot.manifest;

import java.util.List;

/**
 * The {@code [package]} table. Optional fields are {@code null} when absent.
 *
 * @param provides Maven coordinates ({@code group:artifact}, without the {@code maven:} prefix)
 *     this package replaces in a consumer's graph
 * @param transport where a project may read its locked sources from besides git: {@value #GIT}
 *     (the default), {@value #VENDOR} or {@value #IMPORT} (docs/manifest.md). Only the root manifest's value is
 *     used. It is an explicit opt-in so that a change of transport shows in the manifest diff.
 */
public record PackageInfo(String name, String module, String java, String description, String license, List<String> provides,
        String transport) {
    public static final String DEFAULT_JAVA = "25";
    public static final String GIT = "git";
    public static final String VENDOR = "vendor";
    public static final String IMPORT = "import";

    public PackageInfo {
        provides = List.copyOf(provides);
        transport = transport == null ? GIT : transport;
    }

    /** A package with the default transport, {@value #GIT}. */
    public PackageInfo(String name, String module, String java, String description, String license, List<String> provides) {
        this(name, module, java, description, license, provides, GIT);
    }
}
