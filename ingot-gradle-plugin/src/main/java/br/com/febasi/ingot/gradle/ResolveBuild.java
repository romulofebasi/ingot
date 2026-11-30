package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

/**
 * Locks and materializes the build list through the core ({@link Workspace#lock}). It is a
 * {@link ValueSource} so the configuration cache runs it again on every build and reuses the
 * cached configuration only when the result is unchanged: a changed manifest, a stale lock or
 * a tampered cache is detected even when configuration is reused. When the lock already
 * answers, the core reads no tags (the lock fast path), so a moved tag is reported by the
 * next build that consults the hosts, for example with {@code ingot.refresh=true}. Git runs inside the core's {@link GitRunner}.
 */
public abstract class ResolveBuild implements ValueSource<String, ResolveBuild.Params> {
    private static final Logger LOGGER = Logging.getLogger(ResolveBuild.class);

    /** Inputs of the resolution. */
    public interface Params extends ValueSourceParameters {
        /** The directory that holds {@code ingot.toml}: the settings directory. */
        Property<String> getRootDirectory();

        /** The Ingot cache, {@code INGOT_HOME}. */
        Property<String> getHome();

        /** Fail instead of writing {@code ingot.lock}, as {@code ingot lock --locked}. */
        Property<Boolean> getLocked();

        /** Ask the hosts even when the lock already answers, as {@code ingot lock --refresh}. */
        Property<Boolean> getRefresh();

        /** Trust no verification record and hash every cached tree again, as {@code --verify}. */
        Property<Boolean> getVerify();

        /** {@code build/ingot} under the root project: the directory of the {@code :ingot} project. */
        Property<String> getBuildRoot();
    }

    /**
     * The core unifies provides across the build list (one provider per coordinate). The module
     * coordinates of packages are this plugin's own mapping, so a package that provides the
     * coordinate of another package is checked here: both substitutions would claim it.
     */
    private static void providesNoPackageCoordinate(Resolution resolution) {
        for (ResolvedPackage owner : resolution.packages()) {
            String coordinate = IngotBuild.coordinate(owner.path());
            resolution.providerOf(coordinate).filter(provider -> !provider.equals(owner.path())).ifPresent(provider -> {
                throw new GradleException("ingot: " + provider + " provides maven:" + coordinate
                        + ", which is the module coordinate of the package " + owner.path() + " in the same build."
                        + " Remove maven:" + coordinate + " from the provides of " + provider + ".");
            });
        }
    }

    @Override
    public String obtain() {
        Path root = Path.of(getParameters().getRootDirectory().get());
        boolean locked = getParameters().getLocked().get();
        if (!Files.isRegularFile(root.resolve(ManifestParser.FILE_NAME))) {
            throw new GradleException("ingot: there is no " + ManifestParser.FILE_NAME + " in " + root
                    + ". The br.com.febasi.ingot plugin reads it next to settings.gradle.kts; create one with `ingot init`.");
        }
        GitSource source = new GitSource(Path.of(getParameters().getHome().get()).toAbsolutePath(), new GitRunner(),
                w -> LOGGER.warn("ingot: warning: " + w));
        if (getParameters().getVerify().get()) {
            source = source.verifying();
        }
        try {
            // One job: the configuration cache leaves untracked only the file system access of the
            // thread evaluating this value source, so the core must not hand work to other threads
            // here (docs/gradle-plugin.md, configuration).
            Workspace.LockResult r = new Workspace(root, source, Parallel.jobs(1), w -> LOGGER.warn("ingot: warning: " + w))
                    .lock(locked, !locked, getParameters().getRefresh().get());
            if (r.changed() && !locked) {
                LOGGER.lifecycle("ingot: wrote " + root.resolve("ingot.lock"));
            }
            List<IngotBuild.Package> packages = new ArrayList<>();
            for (ResolvedPackage p : r.resolution().packages()) {
                Materialized m = r.sources().get(p.path());
                if (Files.exists(m.directory().resolve(IngotSettingsPlugin.NO_BUILD_FILE))) {
                    throw new GradleException("ingot: " + p.path() + " contains " + IngotSettingsPlugin.NO_BUILD_FILE
                            + ", a file name reserved by Ingot");
                }
                List<String> maven = p.manifest().mavenDependencies().stream()
                        .map(d -> d.coordinate() + ":" + d.version()).toList();
                packages.add(new IngotBuild.Package(p.path(), p.manifest().pkg().name(), p.version(), p.commit(),
                        m.directory().toAbsolutePath().normalize().toString(), p.manifest().pkg().java(), p.dependencies(), maven,
                        p.manifest().pkg().provides()));
            }
            providesNoPackageCoordinate(r.resolution());
            if (!packages.isEmpty()) {
                Files.createDirectories(Path.of(getParameters().getBuildRoot().get()));
            }
            return new IngotBuild(packages).encode();
        } catch (IOException e) {
            throw new GradleException("ingot: cannot create " + getParameters().getBuildRoot().get() + ": " + e.getMessage(), e);
        } catch (IngotException e) {
            throw new GradleException("ingot: " + e.getMessage(), e);
        }
    }
}
