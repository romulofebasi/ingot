package br.com.febasi.ingot.manifest;

import java.util.List;

/**
 * The {@code [package]} table. Optional fields are {@code null} when absent.
 *
 * @param provides Maven coordinates ({@code group:artifact}, without the {@code maven:} prefix)
 *     this package replaces in a consumer's graph
 */
public record PackageInfo(String name, String module, String java, String description, String license, List<String> provides) {
    public static final String DEFAULT_JAVA = "25";

    public PackageInfo {
        provides = List.copyOf(provides);
    }
}
