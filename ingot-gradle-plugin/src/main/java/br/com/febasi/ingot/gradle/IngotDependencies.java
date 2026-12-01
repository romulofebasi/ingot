package br.com.febasi.ingot.gradle;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.ModuleDependency;
import org.gradle.api.artifacts.dsl.DependencyHandler;

/**
 * The {@code ingot} extension the plugin adds to every project. It turns a package path
 * from {@code ingot.toml} into a dependency on the package: its compiled module in binary
 * mode, its synthesized project in source mode:
 *
 * <pre>{@code
 * dependencies {
 *     implementation(ingot("github.com/acme/money-java"))   // Kotlin DSL
 *     implementation ingot("github.com/acme/money-java")    // Groovy DSL
 * }
 * }</pre>
 *
 * <p>A member of the workspace at the root (ADR-0016) is a project of the build: a dependency
 * on its package path is a dependency on that project.
 *
 * <p>Kotlin calls {@link #invoke(String)} through the invoke operator and Groovy calls

 * {@link #call(String)}; both return the same dependency.
 */
public class IngotDependencies {
    private final DependencyHandler dependencies;
    private final IngotBuild build;

    IngotDependencies(DependencyHandler dependencies, IngotBuild build) {
        this.dependencies = dependencies;
        this.build = build;
    }

    /** {@link #dependency(String)}, for {@code ingot("...")} in Kotlin. */
    public ModuleDependency invoke(String path) {
        return dependency(path);
    }

    /** {@link #dependency(String)}, for {@code ingot("...")} in Groovy. */
    public ModuleDependency call(String path) {
        return dependency(path);
    }

    /**
     * A dependency on a package: its project when it is built from source, its module with the
     * selected version when it is compiled in binary mode. Fails when it is not in the build list.
     *
     * <p>Either way it is a {@link ModuleDependency}, so the Kotlin DSL accepts a configuration
     * block such as {@code implementation(ingot("...")) { exclude(group = "...", module = "...") }}.
     */
    public ModuleDependency dependency(String path) {
        Optional<IngotBuild.Member> member = build.member(path);
        if (member.isPresent()) {
            return (ModuleDependency) dependencies.project(Map.of("path", member.get().projectPath()));
        }
        IngotBuild.Package p = known(path);
        return (ModuleDependency) (p.project()
                ? dependencies.project(Map.of("path", build.projectPath(path)))
                : dependencies.create(p.module()));
    }

    /**
     * The Gradle project path of a package, such as {@code :ingot:money-java}. Fails for a
     * package compiled in binary mode, which is not a project of the build.
     */
    public String projectPath(String path) {
        Optional<IngotBuild.Member> member = build.member(path);
        if (member.isPresent()) {
            return member.get().projectPath();
        }
        if (!known(path).project()) {
            throw new GradleException("ingot: " + path + " is compiled in binary mode and is not a project of the build;"
                    + " use ingot(\"" + path + "\") as a dependency, or build it from source with ingot { source(\"" + path
                    + "\") } in settings.gradle.kts");
        }
        return build.projectPath(path);
    }

    private IngotBuild.Package known(String path) {
        return build.find(path).orElseThrow(() -> {
            List<String> known = build.packages().stream().map(IngotBuild.Package::path).toList();
            return new GradleException("ingot: " + path + " is not in the build list of ingot.toml"
                    + (known.isEmpty() ? " (it has no git packages)" : " (" + String.join(", ", known) + ")")
                    + ". Add it under [dependencies] in ingot.toml.");
        });
    }

    /**
     * The module coordinate that stands for a package, such as
     * {@code github.com.acme:money-java}. A dependency on it, with any version, is substituted
     * by the package's project or by its compiled module with the selected version.
     */
    public String coordinate(String path) {
        if (build.member(path).isEmpty()) {
            known(path);
        }
        return IngotBuild.coordinate(path);
    }

    /** The package paths of the build list, sorted. */
    public List<String> getPackages() {
        return build.packages().stream().map(IngotBuild.Package::path).toList();
    }
}
