package br.com.febasi.ingot.build;

import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.Manifest;
import java.nio.file.Path;
import java.util.Map;

/**
 * One package the standalone build compiles: the root package, or a workspace member
 * (ADR-0016). Its outputs live in {@code <directory>/build} (docs/standalone.md#layout).
 *
 * @param name the {@code [package]} name, which names its jar
 * @param path the member's package path, or {@code null} for the root
 * @param members the members it requires in {@code [dependencies]}, by package path, with their kinds
 * @param devMembers the members it requires in {@code [dev-dependencies]}
 */
record Unit(String name, String path, Path directory, Manifest manifest, Map<String, DependencyKind> members,
        java.util.Set<String> devMembers) {
    static final String BUILD = "build";

    /** How messages name it: the package name, and for a member its subdirectory. */
    String label() {
        return name;
    }

    Path src(String set, String kind) {
        return directory.resolve("src").resolve(set).resolve(kind);
    }

    Path build() {
        return directory.resolve(BUILD);
    }

    Path classes(String set) {
        return build().resolve("classes").resolve(set);
    }

    Path jar() {
        return build().resolve("libs").resolve(name + ".jar");
    }

    Path state(String set) {
        return build().resolve(".ingot").resolve(set + ".state");
    }

    String release() {
        return manifest.pkg().java();
    }

    String main() {
        return manifest.pkg().main();
    }
}
