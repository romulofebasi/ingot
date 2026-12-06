package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.output.JavaSources;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import java.io.File;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import org.apache.maven.AbstractMavenLifecycleParticipant;
import org.apache.maven.MavenExecutionException;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.project.DefaultProjectBuildingRequest;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.ProjectBuilder;
import org.apache.maven.project.ProjectBuildingException;
import org.apache.maven.project.ProjectBuildingRequest;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Maven bridge of ADR-0001 in the source mode of ADR-0009 (docs/maven-extension.md).
 *
 * <p>When the session starts, before Maven reads any POM, it reads {@code ingot.toml} in the
 * root directory (the one that holds {@code .mvn}), locks and materializes the build list
 * through the core, and writes one module POM per package under {@code .ingot/maven}. After
 * Maven read the projects, it adds the package modules that are not already in the reactor
 * and points dependencies on a package coordinate, with any version, and on a provided Maven
 * coordinate at the selected module.
 *
 * <p>Properties ({@code -D}): {@code ingot.locked=true} fails instead of writing
 * {@code ingot.lock}; {@code ingot.refresh=true} asks the hosts even when the lock already
 * answers; {@code ingot.verify=true} hashes every cached source tree again instead of
 * trusting its verification record, as {@code --verify}; {@code ingot.home} overrides
 * {@code INGOT_HOME}.
 */
@Named("ingot")
@Singleton
public class IngotLifecycleParticipant extends AbstractMavenLifecycleParticipant {
    private static final Logger LOGGER = LoggerFactory.getLogger(IngotLifecycleParticipant.class);

    private final IngotReactor reactor;
    private final ProjectBuilder projectBuilder;
    private final RepositorySystem repositorySystem;
    private Map<String, Path> poms = Map.of();
    private Path root;
    private boolean locked;

    @Inject
    public IngotLifecycleParticipant(IngotReactor reactor, ProjectBuilder projectBuilder, RepositorySystem repositorySystem) {
        this.reactor = reactor;
        this.projectBuilder = projectBuilder;
        this.repositorySystem = repositorySystem;
    }

    @Override
    public void afterSessionStart(MavenSession session) throws MavenExecutionException {
        File rootFile = session.getRequest().getMultiModuleProjectDirectory();
        Path root = (rootFile == null ? Path.of(session.getRequest().getBaseDirectory()) : rootFile.toPath())
                .toAbsolutePath().normalize();
        Path modules = root.resolve(".ingot").resolve("maven");
        reactor.reset(modules, List.of());
        poms = Map.of();
        File manifest = root.resolve(ManifestParser.FILE_NAME).toFile();
        if (!manifest.isFile()) {
            throw new MavenExecutionException("ingot: there is no " + ManifestParser.FILE_NAME + " in " + root
                    + ". The Ingot extension reads it next to the .mvn directory; create one with `ingot init`.", manifest);
        }
        this.root = root;
        locked = flag(session, "ingot.locked");
        boolean refresh = flag(session, "ingot.refresh");
        GitSource source = new GitSource(home(session), new GitRunner(), w -> LOGGER.warn("ingot: warning: {}", w));
        if (flag(session, "ingot.verify")) {
            source = source.verifying();
        }
        try {
            Workspace workspace = new Workspace(root, source, Parallel.fromEnvironment(), w -> LOGGER.warn("ingot: warning: {}", w));
            Workspace.LockResult r = workspace.lock(locked, !locked, refresh);
            if (r.changed() && !locked) {
                LOGGER.info("ingot: wrote {}", root.resolve("ingot.lock"));
            }
            List<IngotReactor.Package> packages = new ArrayList<>();
            for (ResolvedPackage p : r.resolution().packages()) {
                Materialized m = r.sources().get(p.path());
                // ING-111: the module's sourceDirectory is src/main/java; with nothing to compile its jar would be empty.
                JavaSources.require(p.path() + " " + p.version(), m.directory());
                List<String> maven = p.manifest().mavenDependencies().stream()
                        .map(d -> d.coordinate() + ":" + d.version()).toList();
                // ADR-0017: the kind of each edge, as the package's manifest declares it.
                Map<String, DependencyKind> kinds = new HashMap<>();
                p.manifest().gitDependencies().forEach(d -> kinds.put(d.path(), d.kind()));
                p.manifest().mavenDependencies().forEach(d -> kinds.put(d.coordinate() + ":" + d.version(), d.kind()));
                packages.add(new IngotReactor.Package(p.path(), p.manifest().pkg().name(), p.version(), p.commit(),
                        m.directory().toAbsolutePath().normalize(), p.manifest().pkg().java(), p.dependencies(), maven,
                        p.manifest().pkg().provides(), kinds, p.manifest().build().processors().stream().map(ap -> ap.gav()).toList(),
                        p.manifest().build().optionArguments()));
            }
            providesNoPackageCoordinate(r.resolution());
            // ADR-0020: a package runs annotation processors only when the root manifest allows each one.
            Processors.requireAllowed(workspace.manifest(), r.resolution());
            List<IngotReactor.Member> members = workspace.members().stream()
                    .map(m -> new IngotReactor.Member(m.path(), m.directory().toAbsolutePath().normalize())).toList();
            reactor.reset(modules, packages, members);
            poms = SyntheticPoms.write(reactor);
        } catch (IngotException e) {
            throw new MavenExecutionException("ingot: " + e.getMessage(), manifest);
        } catch (UncheckedIOException e) {
            throw new MavenExecutionException(e.getMessage(), e.getCause());
        }
    }

    /**
     * The core unifies provides across the build list. Module coordinates are this
     * extension's mapping, so a package that provides another package's coordinate is
     * checked here: both would claim the same artifact.
     */
    private static void providesNoPackageCoordinate(Resolution resolution) {
        for (ResolvedPackage owner : resolution.packages()) {
            String coordinate = IngotReactor.coordinate(owner.path());
            resolution.providerOf(coordinate).filter(provider -> !provider.equals(owner.path())).ifPresent(provider -> {
                throw new IngotException(provider + " provides maven:" + coordinate
                        + ", which is the module coordinate of the package " + owner.path() + " in the same build."
                        + " Remove maven:" + coordinate + " from the provides of " + provider + ".");
            });
        }
    }

    @Override
    public void afterProjectsRead(MavenSession session) throws MavenExecutionException {
        redirectMembers(session);
        if (reactor.packages().isEmpty()) {
            return;
        }
        Map<String, MavenProject> inReactor = new HashMap<>();
        for (MavenProject p : session.getAllProjects()) {
            inReactor.put(p.getGroupId() + ":" + p.getArtifactId(), p);
        }
        MavenProject top = session.getTopLevelProject() != null ? session.getTopLevelProject() : session.getAllProjects().get(0);
        ProjectBuildingRequest request = new DefaultProjectBuildingRequest(session.getProjectBuildingRequest());
        request.setResolveDependencies(false);
        request.setProject(null);

        // A module the reactor already holds was listed by the user (the .ingot/maven
        // aggregator); the others are built here and added in front of the user's projects.
        Map<String, MavenProject> added = new LinkedHashMap<>();
        for (IngotReactor.Package p : reactor.packages()) {
            MavenProject existing = inReactor.get(p.coordinate());
            if (existing != null) {
                if (!existing.getVersion().equals(p.version())) {
                    throw new MavenExecutionException("ingot: the reactor holds " + p.coordinate() + ":" + existing.getVersion()
                            + " but ingot.lock selects " + p.version(), existing.getFile());
                }
                continue;
            }
            try {
                MavenProject project = build(poms.get(p.path()).toFile(), request);
                project.setExecutionRoot(false);
                // Repositories the top-level POM declares serve the package's Maven dependencies too.
                project.setRemoteArtifactRepositories(top.getRemoteArtifactRepositories());
                project.setPluginArtifactRepositories(top.getPluginArtifactRepositories());
                added.put(p.coordinate(), project);
            } catch (ProjectBuildingException e) {
                StringBuilder problems = new StringBuilder();
                if (e.getResults() != null) {
                    e.getResults().forEach(result -> result.getProblems().forEach(problem ->
                            problems.append("\n  ").append(problem.getMessage())));
                }
                throw new MavenExecutionException("ingot: cannot read the module of " + p.path() + ": " + e.getMessage()
                        + problems, poms.get(p.path()).toFile());
            }
        }

        for (MavenProject project : session.getAllProjects()) {
            for (Dependency d : project.getDependencies()) {
                redirect(d);
            }
        }

        verifyProcessors(session, top);

        if (!added.isEmpty()) {
            List<MavenProject> all = new ArrayList<>(added.values());
            all.addAll(session.getAllProjects());
            List<MavenProject> selected = new ArrayList<>(added.values());
            selected.addAll(session.getProjects());
            session.setAllProjects(all);
            session.setProjects(selected);
        }
        reactor.projects(added);
    }

    /**
     * ADR-0020: resolves the processor path of every package that declares processors with Maven's
     * repository system and the top-level project's repositories, as the compiler plugin resolves
     * its {@code annotationProcessorPaths}, and hands it to the core, which checks each jar against
     * {@code ingot.lock} and records the new ones, before any module is compiled.
     */
    private void verifyProcessors(MavenSession session, MavenProject top) throws MavenExecutionException {
        for (IngotReactor.Package p : reactor.packages()) {
            if (p.processors().isEmpty()) {
                continue;
            }
            CollectRequest collect = new CollectRequest();
            for (String gav : p.processors()) {
                String[] f = gav.split(":", 3);
                collect.addDependency(new org.eclipse.aether.graph.Dependency(new DefaultArtifact(f[0], f[1], "jar", f[2]),
                        "runtime"));
            }
            collect.setRepositories(top.getRemoteProjectRepositories());
            List<Processors.Jar> jars = new ArrayList<>();
            try {
                DependencyRequest request = new DependencyRequest(collect, null);
                for (ArtifactResult result : repositorySystem.resolveDependencies(session.getRepositorySession(), request)
                        .getArtifactResults()) {
                    Artifact a = result.getArtifact();
                    String artifact = a.getGroupId() + ":" + a.getArtifactId();
                    if (!a.getExtension().equals("jar") || !a.getClassifier().isEmpty()) {
                        artifact += ":" + a.getExtension() + (a.getClassifier().isEmpty() ? "" : ":" + a.getClassifier());
                    }
                    jars.add(new Processors.Jar(artifact, a.getVersion(), a.getFile().toPath()));
                }
                if (Processors.verify(root, p.path(), p.processors(), jars, locked)) {
                    LOGGER.info("ingot: pinned the annotation processor path of {} in {}", p.path(), root.resolve("ingot.lock"));
                }
            } catch (DependencyResolutionException e) {
                throw new MavenExecutionException("ingot: cannot resolve the annotation processors of " + p.path() + ": "
                        + e.getMessage(), e);
            } catch (IngotException e) {
                throw new MavenExecutionException("ingot: " + e.getMessage(), poms.get(p.path()).toFile());
            }
        }
    }

    /**
     * Points every dependency on a workspace member's coordinate (ADR-0016), with any version, at
     * the module of this build whose directory is the member's. A member is the user's own
     * module, listed in their POMs; a dependency on one that the reactor does not hold fails here
     * with the fix, instead of in dependency resolution.
     */
    private void redirectMembers(MavenSession session) throws MavenExecutionException {
        if (reactor.members().isEmpty()) {
            return;
        }
        Map<String, MavenProject> byDirectory = new HashMap<>();
        for (MavenProject p : session.getAllProjects()) {
            byDirectory.put(canonical(p.getBasedir().toPath()), p);
        }
        Map<String, IngotReactor.Member> byCoordinate = new HashMap<>();
        reactor.members().forEach(m -> byCoordinate.put(m.coordinate(), m));
        for (MavenProject project : session.getAllProjects()) {
            for (Dependency d : project.getDependencies()) {
                IngotReactor.Member m = byCoordinate.get(d.getGroupId() + ":" + d.getArtifactId());
                if (m == null) {
                    continue;
                }
                MavenProject module = byDirectory.get(canonical(m.directory()));
                if (module == null) {
                    throw new MavenExecutionException("ingot: " + project.getArtifactId() + " depends on " + m.path()
                            + ", a member of the workspace in ingot.toml, but no module of this build is in " + m.directory()
                            + ". List it as a <module> of the build.", project.getFile());
                }
                LOGGER.debug("ingot: {}:{} is the workspace member {}", d.getGroupId() + ":" + d.getArtifactId(), d.getVersion(), m.path());
                d.setGroupId(module.getGroupId());
                d.setArtifactId(module.getArtifactId());
                d.setVersion(module.getVersion());
            }
        }
    }

    private static String canonical(Path p) {
        try {
            return p.toRealPath().toString();
        } catch (java.io.IOException e) {
            return p.toAbsolutePath().normalize().toString();
        }
    }

    /**
     * Builds one module POM.
 The list form is the one Maven itself uses for the reactor; on
     * Maven 4 the single-file form does not see the packaging lifecycle mappings.
     */
    private MavenProject build(File pom, ProjectBuildingRequest request) throws ProjectBuildingException {
        return projectBuilder.build(List.of(pom), false, request).get(0).getProject();
    }

    /** Points a dependency on a package coordinate or on a provided artifact at the selected module. */
    private void redirect(Dependency d) {
        String coordinate = d.getGroupId() + ":" + d.getArtifactId();
        reactor.byCoordinate(coordinate).or(() -> reactor.providerOf(coordinate)).ifPresent(p -> {
            if (!p.version().equals(d.getVersion()) || !p.coordinate().equals(coordinate)) {
                LOGGER.debug("ingot: {}:{} is built from {} {}", coordinate, d.getVersion(), p.path(), p.version());
            }
            d.setGroupId(p.groupId());
            d.setArtifactId(p.artifactId());
            d.setVersion(p.version());
        });
    }

    private static boolean flag(MavenSession session, String name) {
        String v = property(session, name);
        return v != null && (v.isBlank() || Boolean.parseBoolean(v.strip()));
    }

    private static String property(MavenSession session, String name) {
        Properties user = session.getRequest().getUserProperties();
        if (user != null && user.getProperty(name) != null) {
            return user.getProperty(name);
        }
        Properties system = session.getRequest().getSystemProperties();
        return system == null ? null : system.getProperty(name);
    }

    private static Path home(MavenSession session) {
        String home = property(session, "ingot.home");
        if (home == null || home.isBlank()) {
            home = property(session, "env.INGOT_HOME");
        }
        if (home == null || home.isBlank()) {
            home = System.getenv("INGOT_HOME");
        }
        if (home == null || home.isBlank()) {
            home = System.getProperty("user.home") + File.separator + ".ingot";
        }
        return Path.of(home).toAbsolutePath().normalize();
    }
}
