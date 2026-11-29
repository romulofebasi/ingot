package br.com.febasi.ingot.gradle;

import java.util.List;
import java.util.Map;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.artifacts.dsl.DependencyHandler;

/**
 * The {@code ingot} extension the plugin adds to every project. It turns a package path
 * from {@code ingot.toml} into a dependency on the synthesized project:
 *
 * <pre>{@code
 * dependencies {
 *     implementation(ingot("github.com/acme/money-java"))   // Kotlin DSL
 *     implementation ingot("github.com/acme/money-java")    // Groovy DSL
 * }
 * }</pre>
 *
 * <p>Kotlin calls {@link #invoke(String)} through the invoke operator and Groovy calls
 * {@link #call(String)}; both return the same project dependency.
 */
public class IngotDependencies {
    private final DependencyHandler dependencies;
    private final IngotBuild build;

    IngotDependencies(DependencyHandler dependencies, IngotBuild build) {
        this.dependencies = dependencies;
        this.build = build;
    }

    /** A dependency on the project of a package path, for {@code ingot("...")} in Kotlin. */
    public Dependency invoke(String path) {
        return dependency(path);
    }

    /** A dependency on the project of a package path, for {@code ingot("...")} in Groovy. */
    public Dependency call(String path) {
        return dependency(path);
    }

    /** A dependency on the project of a package path; fails when it is not in the build list. */
    public Dependency dependency(String path) {
        return dependencies.project(Map.of("path", projectPath(path)));
    }

    /** The Gradle project path of a package, such as {@code :ingot:money-java}. */
    public String projectPath(String path) {
        if (build.find(path).isEmpty()) {
            List<String> known = build.packages().stream().map(IngotBuild.Package::path).toList();
            throw new GradleException("ingot: " + path + " is not in the build list of ingot.toml"
                    + (known.isEmpty() ? " (it has no git packages)" : " (" + String.join(", ", known) + ")")
                    + ". Add it under [dependencies] in ingot.toml.");
        }
        return build.projectPath(path);
    }

    /**
     * The module coordinate that stands for a package, such as
     * {@code github.com.acme:money-java}. A dependency on it is substituted by the project.
     */
    public String coordinate(String path) {
        projectPath(path);
        return IngotBuild.coordinate(path);
    }

    /** The package paths of the build list, sorted. */
    public List<String> getPackages() {
        return build.packages().stream().map(IngotBuild.Package::path).toList();
    }
}
