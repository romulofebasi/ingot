package br.com.febasi.ingot.gradle;

import java.io.File;
import java.io.Serial;
import java.util.List;
import java.util.Map;
import org.gradle.api.IsolatedAction;
import org.gradle.api.Project;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.plugins.JavaLibraryPlugin;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * Runs before every project script. Every project gets the {@code ingot} extension and the
 * substitution of package coordinates and of the Maven coordinates packages provide; synthesized projects also become {@code java-library}
 * projects with their build directory outside the read-only source cache.
 *
 * <p>Its only state is strings, so it is isolated and safe for the configuration cache.
 */
final class ConfigureProject implements IsolatedAction<Project> {
    @Serial
    private static final long serialVersionUID = 1L;

    private final String encodedBuild;
    private final String buildRoot;

    /**
     * @param encodedBuild {@link IngotBuild#encode()}
     * @param buildRoot the directory that holds every synthesized build directory
     */
    ConfigureProject(String encodedBuild, String buildRoot) {
        this.encodedBuild = encodedBuild;
        this.buildRoot = buildRoot;
    }

    @Override
    public void execute(Project project) {
        IngotBuild build = IngotBuild.decode(encodedBuild);
        project.getExtensions().add(IngotDependencies.class, "ingot", new IngotDependencies(project.getDependencies(), build));
        substitute(project, build);
        for (IngotBuild.Package p : build.packages()) {
            if (build.projectPath(p.path()).equals(project.getPath())) {
                synthesize(project, build, p);
            }
        }
    }

    private static void substitute(Project project, IngotBuild build) {
        List<IngotBuild.Package> packages = build.packages();
        if (packages.isEmpty()) {
            return;
        }
        project.getConfigurations().configureEach(c -> c.getResolutionStrategy().dependencySubstitution(s -> {
            for (IngotBuild.Package p : packages) {
                s.substitute(s.module(IngotBuild.coordinate(p.path())))
                        .using(s.project(build.projectPath(p.path())))
                        .because("ingot: " + p.path() + " " + p.version() + " is built from source");
                for (String provided : p.provides()) {
                    s.substitute(s.module(provided))
                            .using(s.project(build.projectPath(p.path())))
                            .because("ingot: " + p.path() + " " + p.version() + " provides maven:" + provided);
                }
            }
        }));
    }

    private void synthesize(Project project, IngotBuild build, IngotBuild.Package p) {
        project.setGroup(IngotBuild.group(p.path()));
        project.setVersion(p.version());
        project.setDescription(p.path() + " " + p.version() + " (" + abbreviate(p.commit()) + "), from git by Ingot");
        project.getLayout().getBuildDirectory().set(new File(buildRoot, build.projectName(p.path())));
        project.getPluginManager().apply(JavaLibraryPlugin.class);

        // A dependency's own tests need its dev-dependencies, which consumers never inherit.
        project.getExtensions().getByType(JavaPluginExtension.class).getSourceSets().named("test", t -> {
            t.getJava().setSrcDirs(List.of());
            t.getResources().setSrcDirs(List.of());
        });
        int release = Integer.parseInt(p.java());
        project.getTasks().withType(JavaCompile.class).configureEach(t -> {
            t.getOptions().getRelease().set(release);
            t.getOptions().setEncoding("UTF-8");
        });

        // Packages have no api/implementation split: everything a package requires is part of
        // what its consumers compile against, as in the resolved graph.
        DependencyHandler deps = project.getDependencies();
        for (String dep : p.dependencies()) {
            deps.add(JavaPlugin.API_CONFIGURATION_NAME, deps.project(Map.of("path", build.projectPath(dep))));
        }
        for (String coordinate : p.maven()) {
            deps.add(JavaPlugin.API_CONFIGURATION_NAME, coordinate);
        }
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }
}
