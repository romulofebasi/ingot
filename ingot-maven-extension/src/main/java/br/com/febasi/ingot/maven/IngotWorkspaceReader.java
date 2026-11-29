package br.com.febasi.ingot.maven;

import java.io.File;
import java.util.List;
import java.util.Optional;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import org.apache.maven.model.Model;
import org.apache.maven.project.MavenProject;
import org.apache.maven.repository.internal.MavenWorkspaceReader;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.repository.WorkspaceRepository;

/**
 * Serves git packages to Maven's dependency resolution. Maven consults it right after the
 * reactor, before any local or remote repository (the {@code ide} workspace reader of
 * Maven's repository session).
 *
 * <ul>
 *   <li>The selected version of a package module the extension added to the reactor: its
 *       POM, and its jar or compiled classes, as the reactor serves its own modules.
 *   <li>Any other version of a package coordinate, and any version of a coordinate a
 *       package {@code provides}: a relocation POM to the selected module, so even a
 *       published artifact's transitive dependency lands on the package.
 * </ul>
 */
@Named("ide")
@Singleton
public class IngotWorkspaceReader implements MavenWorkspaceReader {
    private static final WorkspaceRepository REPOSITORY = new WorkspaceRepository("ingot");

    private final IngotReactor reactor;

    @Inject
    public IngotWorkspaceReader(IngotReactor reactor) {
        this.reactor = reactor;
    }

    @Override
    public WorkspaceRepository getRepository() {
        return REPOSITORY;
    }

    @Override
    public File findArtifact(Artifact artifact) {
        String coordinate = artifact.getGroupId() + ":" + artifact.getArtifactId();
        Optional<IngotReactor.Package> own = reactor.byCoordinate(coordinate);
        if (own.isPresent() && own.get().version().equals(artifact.getVersion())) {
            return reactor.project(coordinate).map(p -> find(p, artifact)).orElse(null);
        }
        if (!"pom".equals(artifact.getExtension()) || !artifact.getClassifier().isEmpty()) {
            return null;
        }
        if (own.isPresent()) {
            return SyntheticPoms.relocation(reactor, artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion(),
                    own.get(), "ingot.lock selects " + own.get().path() + " " + own.get().version()).toFile();
        }
        return reactor.providerOf(coordinate)
                .map(p -> SyntheticPoms.relocation(reactor, artifact.getGroupId(), artifact.getArtifactId(),
                        artifact.getVersion(), p, p.path() + " " + p.version() + " provides maven:" + coordinate).toFile())
                .orElse(null);
    }

    @Override
    public List<String> findVersions(Artifact artifact) {
        String coordinate = artifact.getGroupId() + ":" + artifact.getArtifactId();
        return reactor.byCoordinate(coordinate).map(p -> List.of(p.version())).orElse(List.of());
    }

    @Override
    public Model findModel(Artifact artifact) {
        String coordinate = artifact.getGroupId() + ":" + artifact.getArtifactId();
        // A relocation must be read from its POM file, so only the selected module answers here.
        return reactor.byCoordinate(coordinate)
                .filter(p -> p.version().equals(artifact.getVersion()))
                .flatMap(p -> reactor.project(coordinate))
                .map(MavenProject::getModel)
                .orElse(null);
    }

    /** The same answer the reactor gives for its own modules: POM, packaged jar, or compiled classes. */
    private static File find(MavenProject project, Artifact artifact) {
        if ("pom".equals(artifact.getExtension())) {
            return project.getFile();
        }
        if (!artifact.getClassifier().isEmpty() || !"jar".equals(artifact.getExtension())) {
            return null;
        }
        File packaged = project.getArtifact() == null ? null : project.getArtifact().getFile();
        if (packaged != null && packaged.isFile()) {
            return packaged;
        }
        File classes = new File(project.getBuild().getOutputDirectory());
        return project.hasLifecyclePhase("compile") ? classes : null;
    }
}
