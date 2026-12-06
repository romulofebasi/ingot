package br.com.febasi.ingot.gradle;

import java.io.File;
import java.io.Serial;
import java.nio.file.Path;
import java.util.List;
import br.com.febasi.ingot.manifest.DependencyKind;
import java.util.Map;
import org.gradle.api.IsolatedAction;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.artifacts.repositories.ArtifactRepository;
import org.gradle.api.plugins.JavaLibraryPlugin;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.Task;
import org.gradle.api.tasks.Copy;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.Sync;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.AbstractCompile;
import org.gradle.api.tasks.testing.Test;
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

    /**
     * The task of a binary package that needs Maven artifacts which checks, before any
     * {@code JavaCompile} of the build's own projects, that the output consumed was compiled
     * against the class path Gradle resolves (ING-74).
     */
    static final String CHECK_TASK = "ingotCheck";

    /** The task of a package with annotation processors that checks their path against {@code ingot.lock} (ADR-0020). */
    static final String VERIFY_TASK = "ingotProcessors";

    /** The name prefix of the repositories of compiled packages. */
    static final String REPOSITORY_PREFIX = "ingot ";

    private final String encodedBuild;
    private final String buildRoot;
    private final String home;
    private final boolean projectRepositories;
    private final String rootDirectory;
    private final boolean locked;

    /**
     * @param encodedBuild {@link IngotBuild#encode()}
     * @param buildRoot the directory that holds every synthesized build directory
     * @param home {@code INGOT_HOME}
     * @param projectRepositories whether a project that declares repositories ignores the
     *     settings ones (Gradle's {@code PREFER_PROJECT}): such a project gets the repositories of
     *     compiled packages too
     * @param rootDirectory the directory of {@code ingot.toml} and {@code ingot.lock}
     * @param locked whether the build may not change {@code ingot.lock} ({@code ingot.locked})
     */
    ConfigureProject(String encodedBuild, String buildRoot, String home, boolean projectRepositories, String rootDirectory,
            boolean locked) {
        this.encodedBuild = encodedBuild;
        this.buildRoot = buildRoot;
        this.home = home;
        this.projectRepositories = projectRepositories;
        this.rootDirectory = rootDirectory;
        this.locked = locked;
    }

    @Override
    public void execute(Project project) {
        IngotBuild build = IngotBuild.decode(encodedBuild);
        project.getExtensions().add(IngotDependencies.class, "ingot", new IngotDependencies(project.getDependencies(), build));
        substitute(project, build);
        // Copy covers processResources; installDist is a Sync, which is not a Copy (ING-89).
        project.getTasks().withType(Copy.class).configureEach(t -> t.eachFile(new WritableCopies(home)));
        project.getTasks().withType(Sync.class).configureEach(t -> t.eachFile(new WritableCopies(home)));
        if (projectRepositories && build.packages().stream().anyMatch(p -> !p.project())) {
            project.afterEvaluate(p -> {
                RepositoryHandler repositories = p.getRepositories();
                boolean own = repositories.stream().anyMatch(r -> !r.getName().startsWith(REPOSITORY_PREFIX));
                if (own) {
                    repositories(repositories, build);
                }
            });
        }
        boolean synthesized = false;
        for (IngotBuild.Package p : build.synthesized()) {
            if (build.projectPath(p.path()).equals(project.getPath())) {
                synthesize(project, build, p);
                synthesized = true;
            }
        }
        if (!synthesized && !project.getPath().equals(IngotBuild.GROUP_PROJECT)) {
            checkedFirst(project, build);
        }
    }

    /**
     * ING-74: every task of the build's own projects that compiles or runs against the packages
     * ({@link #compilesOrRuns}) runs after the {@code ingotCheck} of every binary package compiled
     * against a class path Gradle resolves, so nothing compiles against, or runs, an output whose
     * class path changed. A workspace member skips only the checks of the packages that compile
     * against it, since those checks need its classes.
     */
    private static void checkedFirst(Project project, IngotBuild build) {
        java.util.Optional<String> member = build.members().stream().filter(m -> m.projectPath().equals(project.getPath()))
                .map(IngotBuild.Member::path).findFirst();
        List<String> checks = build.packages().stream().filter(IngotBuild.Package::checked)
                .filter(p -> member.isEmpty() || !closure(p).contains(member.get()))
                .map(p -> build.projectPath(p.path()) + ":" + CHECK_TASK).toList();
        if (checks.isEmpty()) {
            return;
        }
        project.getTasks().configureEach(t -> {
            if (compilesOrRuns(t)) {
                t.dependsOn(checks);
            }
        });
    }

    /**
     * Whether {@code task} compiles or runs against its class path: any {@link AbstractCompile}
     * (Java, Groovy, Scala), a Kotlin compile task, matched by its type name so the plugin does not
     * depend on the Kotlin plugin, a {@link Test} or a {@link JavaExec}.
     */
    static boolean compilesOrRuns(Task task) {
        if (task instanceof AbstractCompile || task instanceof Test || task instanceof JavaExec) {
            return true;
        }
        for (Class<?> c = task.getClass(); c != null; c = c.getSuperclass()) {
            String name = c.getSimpleName();
            if (name.contains("KotlinCompile") || name.contains("KotlinJvmCompile")) {
                return true;
            }
        }
        return false;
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
        boolean synthesized = build.synthesized().stream().anyMatch(p -> build.projectPath(p.path()).equals(project.getPath()));
        project.getConfigurations().configureEach(c -> {
            // ADR-0020: a package's processor path is its own graph, never the build list's.
            if (synthesized && c.getName().equals(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME)) {
                return;
            }
            substitute(c, packages, members, build);
        });
    }

    private static void substitute(Configuration c, List<IngotBuild.Package> packages, List<IngotBuild.Member> members,
            IngotBuild build) {
        c.getResolutionStrategy().dependencySubstitution(s -> {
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
        });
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
        if (p.checked()) {
            // Consumed as a jar: the project only resolves the package's class path for ingotCheck.
            java.getSourceSets().named("main", t -> {
                t.getJava().setSrcDirs(List.of());
                t.getResources().setSrcDirs(List.of());
            });
            for (String task : List.of(JavaPlugin.JAR_TASK_NAME, JavaPlugin.TEST_TASK_NAME, "assemble")) {
                project.getTasks().named(task, t -> t.setEnabled(false));
            }
        }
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

        TaskProvider<VerifyProcessors> verify = p.processors().isEmpty() ? null : processors(project, p);

        if (IngotBuild.PENDING.equals(p.mode())) {
            var store = project.getTasks().register(STORE_TASK, StoreOutput.class, t -> {
                t.setDescription("Compiles " + p.path() + " " + p.version() + " into Ingot's machine-wide output cache.");
                t.doNotTrackState("it writes Ingot's machine-wide output cache, where an entry is complete or absent");
                configure(t, project, java, build, p, verify);
            });
            project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, t -> t.finalizedBy(store));
        } else if (p.checked()) {
            project.getTasks().register(CHECK_TASK, StoreOutput.class, t -> {
                t.setDescription("Checks that the compiled output of " + p.path() + " " + p.version()
                        + " this build consumes was compiled against the class path Gradle resolves.");
                configure(t, project, java, build, p, verify);
                t.getConsumedKey().set(p.consumedKey());
                t.getChecked().set(project.getLayout().getBuildDirectory().file("ingot-check"));
            });
        }
    }

    /** The inputs of {@code ingotCompile} and {@code ingotCheck}: the package and the class path Gradle resolves for it. */
    private void configure(StoreOutput t, Project project, JavaPluginExtension java, IngotBuild build, IngotBuild.Package p,
            TaskProvider<VerifyProcessors> verify) {
        t.getOutput().set(p.plannedOutput());
        t.getConsumedKey().convention("");
        t.getHome().set(home);
        t.getRootDirectory().set(rootDirectory);
        t.getLocked().set(locked);
        t.getClasspath().from(java.getSourceSets().getByName("main").getCompileClasspath());
        // ING-74: the identity of every entry, so the output is keyed by the class path Gradle resolved.
        Configuration compile = project.getConfigurations()
                .getByName(java.getSourceSets().getByName("main").getCompileClasspathConfigurationName());
        t.getClasspathEntries().set(compile.getIncoming().getArtifacts().getResolvedArtifacts().map(StoreOutput::classpathEntries));
        t.getBindings().set(ClasspathBindings.directory(Path.of(home), Path.of(rootDirectory)).toString());
        // A package of the closure stored by its own ingotCompile is compiled against here as
        // that stored output, so this output is the same whether it was pending or binary.
        for (String c : closure(p)) {
            build.find(c).filter(d -> IngotBuild.PENDING.equals(d.mode())).ifPresent(d -> {
                t.getPackageProjects().put(build.projectPath(c), d.plannedOutput());
                t.dependsOn(build.projectPath(c) + ":" + STORE_TASK);
            });
        }
        if (verify != null) {
            t.getProcessorPath().from(project.getConfigurations().named(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME));
            t.dependsOn(verify);
        }
    }

    /** The package paths {@code p}'s planned output compiles against. */
    private static List<String> closure(IngotBuild.Package p) {
        String text = new String(java.util.Base64.getDecoder().decode(p.plannedOutput()), java.nio.charset.StandardCharsets.UTF_8);
        return br.com.febasi.ingot.output.Output.decode(text).closure();
    }

    /**
     * ADR-0020: the package's declared processors become its {@code annotationProcessor}
     * dependencies and its options compiler arguments; {@code ingotProcessors} hands the resolved
     * processor path to the core, which checks it against {@code ingot.lock} before
     * {@code compileJava} runs any of it.
     */
    private TaskProvider<VerifyProcessors> processors(Project project, IngotBuild.Package p) {
        DependencyHandler deps = project.getDependencies();
        for (String processor : p.processors()) {
            deps.add(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME, processor);
        }
        Configuration path = project.getConfigurations().getByName(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME);
        TaskProvider<VerifyProcessors> verify = project.getTasks().register(VERIFY_TASK, VerifyProcessors.class, t -> {
            t.setDescription("Checks the annotation processor path of " + p.path() + " against ingot.lock.");
            t.doNotTrackState("it checks the processor path against ingot.lock on every build");
            t.getPackagePath().set(p.path());
            t.getDeclared().set(p.processors());
            t.getRootDirectory().set(rootDirectory);
            t.getLocked().set(locked);
            t.getJars().set(path.getIncoming().getArtifacts().getResolvedArtifacts().map(VerifyProcessors::describe));
        });
        project.getTasks().withType(JavaCompile.class).named(JavaPlugin.COMPILE_JAVA_TASK_NAME, t -> {
            t.dependsOn(verify);
            p.processorOptions().forEach(o -> t.getOptions().getCompilerArgs().add("-A" + o));
        });
        return verify;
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
