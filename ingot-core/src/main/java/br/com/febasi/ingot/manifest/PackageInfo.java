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
 * @param main the fully qualified main class that {@code ingot run} starts and the standalone
 *     jar names in its manifest (ING-16, docs/standalone.md), or {@code null}
 */
public record PackageInfo(String name, String module, String java, String description, String license, List<String> provides,
        String transport, String main) {
    // ING-76 spike: a package without `java` compiles for the bridge baseline, so a Java 21 build can compile and consume it.
    public static final String DEFAULT_JAVA = "17";
    public static final String GIT = "git";
    public static final String VENDOR = "vendor";
    public static final String IMPORT = "import";

    public PackageInfo {
        provides = List.copyOf(provides);
        transport = transport == null ? GIT : transport;
    }

    /** A package without a main class. */
    public PackageInfo(String name, String module, String java, String description, String license, List<String> provides,
            String transport) {
        this(name, module, java, description, license, provides, transport, null);
    }

    /** A package with the default transport, {@value #GIT}. */
    public PackageInfo(String name, String module, String java, String description, String license, List<String> provides) {
        this(name, module, java, description, license, provides, GIT);
    }
}
