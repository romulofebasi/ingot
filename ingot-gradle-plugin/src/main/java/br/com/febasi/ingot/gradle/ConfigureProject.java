package br.com.febasi.ingot.gradle;

import java.io.File;
import java.io.Serial;
import java.util.List;
import br.com.febasi.ingot.manifest.DependencyKind;
import java.util.Map;
import org.gradle.api.IsolatedAction;
import org.gradle.api.Project;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.artifacts.repositories.ArtifactRepository;
import org.gradle.api.plugins.JavaLibraryPlugin;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * Runs before every project script. Every project gets the {@code ingot} extension and the
 * substitution of package coordinates and of the Maven coordinates packages provide;
 * synthesized projects also become {@code java-library} projects with their build directory
 * outside the read-only source cache.
 *
 * <p>Its only state is strings and a flag, so it is isolated and safe for the configuration cache.
 */
final class ConfigureProject implements IsolatedAction<Project> {
    @Serial
    private static final long serialVersionUID = 1L;

    /** The task of a {@link IngotBuild#PENDING} package that stores Ingot's compile of it. */
    static final String STORE_TASK = "ingotCompile";

    /** The name prefix of the repositories of compiled packages. */
    static final String REPOSITORY_PREFIX = "ingot ";

    private final String encodedBuild;
    private final String buildRoot;
    private final String home;
    private final boolean projectRepositories;

    /**
     * @param encodedBuild {@link IngotBuild#encode()}
     * @param buildRoot the directory that holds every synthesized build directory
     * @param home {@code INGOT_HOME}
     * @param projectRepositories whether a project that declares repositories ignores the
     *     settings ones (Gradle's {@code PREFER_PROJECT}): such a project gets the repositories of
     *     compiled packages too
     */
    ConfigureProject(String encodedBuild, String buildRoot, String home, boolean projectRepositories) {
        this.encodedBuild = encodedBuild;
        this.buildRoot = buildRoot;
        this.home = home;
        this.projectRepositories = projectRepositories;
    }

    @Override
    public void execute(Project project) {
        IngotBuild build = IngotBuild.decode(encodedBuild);
        project.getExtensions().add(IngotDependencies.class, "ingot", new IngotDependencies(project.getDependencies(), build));
        substitute(project, build);
        if (projectRepositories && build.packages().stream().anyMatch(p -> !p.project())) {
            project.afterEvaluate(p -> {
                RepositoryHandler repositories = p.getRepositories();
                boolean own = repositories.stream().anyMatch(r -> !r.getName().startsWith(REPOSITORY_PREFIX));
                if (own) {
                    repositories(repositories, build);
                }
            });
        }
        for (IngotBuild.Package p : build.projects()) {
            if (build.projectPath(p.path()).equals(project.getPath())) {
                synthesize(project, build, p);
            }
        }
    }

    /**
     * One file repository per compiled package, the only place that module is looked up and
     * serving nothing else.
     */
    static void repositories(RepositoryHandler repositories, IngotBuild build) {
        for (IngotBuild.Package p : build.packages()) {
            if (p.project()) {
                continue;
            }
            String coordinate = IngotBuild.coordinate(p.path());
            int colon = coordinate.indexOf(':');
            repositories.exclusiveContent(e -> e
                    .forRepository(() -> {
                        ArtifactRepository r = repositories.maven(m -> {
                            m.setName(REPOSITORY_PREFIX + p.path());
                            m.setUrl(new File(p.repository()).toURI());
                        });
                        return r;
                    })
                    .filter(f -> f.includeModule(coordinate.substring(0, colon), coordinate.substring(colon + 1))));
        }
    }

    private static void substitute(Project project, IngotBuild build) {
        List<IngotBuild.Package> packages = build.packages();
        List<IngotBuild.Member> members = build.members();
        if (packages.isEmpty() && members.isEmpty()) {
            return;
        }
        project.getConfigurations().configureEach(c -> c.getResolutionStrategy().dependencySubstitution(s -> {
            for (IngotBuild.Member m : members) {
                s.substitute(s.module(IngotBuild.coordinate(m.path())))
                        .using(s.project(m.projectPath()))
                        .because("ingot: " + m.path() + " is a member of this workspace");
            }

            for (IngotBuild.Package p : packages) {
                var target = p.project() ? s.project(build.projectPath(p.path())) : s.module(p.module());
                String how = p.project() ? " is built from source" : " is compiled by Ingot";
                s.substitute(s.module(IngotBuild.coordinate(p.path())))
                        .using(target)
                        .because("ingot: " + p.path() + " " + p.version() + how);
                for (String provided : p.provides()) {
                    s.substitute(s.module(provided))
                            .using(target)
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
        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        java.getSourceSets().named("test", t -> {
            t.getJava().setSrcDirs(List.of());
            t.getResources().setSrcDirs(List.of());
        });
        int release = Integer.parseInt(p.java());
        project.getTasks().withType(JavaCompile.class).configureEach(t -> {
            t.getOptions().getRelease().set(release);
            t.getOptions().setEncoding("UTF-8");
        });

        // Packages have no api/implementation split: a compile dependency is part of what its
        // consumers compile against, as in the resolved graph. The other kinds map to Gradle's
        // own configurations (ADR-0017). A package compiled by Ingot is a module from its
        // repository; the substitution would map it either way.
        DependencyHandler deps = project.getDependencies();
        for (String dep : p.dependencies()) {
            IngotBuild.Package d = build.find(dep).orElseThrow();
            deps.add(configuration(p.kindOf(dep)), d.project()
                    ? deps.project(Map.of("path", build.projectPath(dep)))
                    : d.module());
        }
        for (String coordinate : p.maven()) {
            deps.add(configuration(p.kindOf(coordinate)), coordinate);
        }

        if (IngotBuild.PENDING.equals(p.mode())) {
            var store = project.getTasks().register(STORE_TASK, StoreOutput.class, t -> {
                t.setDescription("Compiles " + p.path() + " " + p.version() + " into Ingot's machine-wide output cache.");
                t.doNotTrackState("it writes Ingot's machine-wide output cache, where an entry is complete or absent");
                t.getOutput().set(p.output());
                t.getHome().set(home);
                t.getClasspath().from(java.getSourceSets().getByName("main").getCompileClasspath());
            });
            project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, t -> t.finalizedBy(store));
        }
    }

    /**
     * The configuration of a synthesized project that a dependency of this kind goes to:
     * {@code api} for compile, {@code compileOnly} for compile-only and optional (neither reaches
     * consumers), {@code runtimeOnly} for runtime-only.
     */
    static String configuration(DependencyKind kind) {
        return switch (kind) {
            case COMPILE -> JavaPlugin.API_CONFIGURATION_NAME;
            case COMPILE_ONLY, OPTIONAL -> JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME;
            case RUNTIME_ONLY -> JavaPlugin.RUNTIME_ONLY_CONFIGURATION_NAME;
        };
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }
}
