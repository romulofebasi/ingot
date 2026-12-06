package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.output.CompileException;
import br.com.febasi.ingot.output.JavaSources;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.prebuilt.GitHubReleases;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

/**
 * Locks and materializes the build list through the core ({@link Workspace#lock}) and, in
 * binary mode, compiles into the machine-wide output cache what is missing there
 * ({@link OutputCache}, ING-32). It is a {@link ValueSource} so the configuration cache runs it
 * again on every build and reuses the cached configuration only when the result is unchanged:
 * a changed manifest, a stale lock or a tampered cache is detected even when configuration is
 * reused, and a pruned output is compiled again. When the lock already answers, the core reads
 * no tags (the lock fast path), so a moved tag is reported by the next build that consults the
 * hosts, for example with {@code ingot.refresh=true}. Git runs inside the core's {@link GitRunner}.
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

        /** Trust no verification record and hash every cached tree and compiled output again, as {@code --verify}. */
        Property<Boolean> getVerify();

        /** {@code build/ingot} under the root project: the directory of the {@code :ingot} project. */
        Property<String> getBuildRoot();

        /** {@code binary} or {@code source} ({@link IngotSettings#getMode()}). */
        Property<String> getMode();

        /** Packages built from source in binary mode ({@link IngotSettings#source}). */
        SetProperty<String> getSourcePackages();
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
        String mode = getParameters().getMode().get().strip();
        if (!mode.equals(IngotSettings.BINARY) && !mode.equals(IngotSettings.SOURCE)) {
            throw new GradleException("ingot: mode must be binary or source, not \"" + mode + "\" (docs/gradle-plugin.md#modes)");
        }
        Path root = Path.of(getParameters().getRootDirectory().get());
        boolean locked = getParameters().getLocked().get();
        if (!Files.isRegularFile(root.resolve(ManifestParser.FILE_NAME))) {
            throw new GradleException("ingot: there is no " + ManifestParser.FILE_NAME + " in " + root
                    + ". The br.com.febasi.ingot plugin reads it next to settings.gradle.kts; create one with `ingot init`.");
        }
        Path home = Path.of(getParameters().getHome().get()).toAbsolutePath();
        GitSource source = new GitSource(home, new GitRunner(), w -> LOGGER.warn("ingot: warning: " + w));
        boolean verify = getParameters().getVerify().get();
        if (verify) {
            source = source.verifying();
        }
        try {
            // One job: the configuration cache leaves untracked only the file system access of the
            // thread evaluating this value source, so the core must not hand work to other threads
            // here (docs/gradle-plugin.md, configuration).
            Workspace workspace = new Workspace(root, source, Parallel.jobs(1), w -> LOGGER.warn("ingot: warning: " + w));
            Workspace.LockResult r = workspace.lock(locked, !locked, getParameters().getRefresh().get());
            if (r.changed() && !locked) {
                LOGGER.lifecycle("ingot: wrote " + root.resolve("ingot.lock"));
            }
            providesNoPackageCoordinate(r.resolution());
            // ADR-0020: a package runs annotation processors only when the root manifest allows each one.
            Processors.requireAllowed(workspace.manifest(), r.resolution());
            Set<String> fromSource = new TreeSet<>(getParameters().getSourcePackages().get());
            for (String path : fromSource) {
                if (r.resolution().find(path).isEmpty()) {
                    List<String> known = r.resolution().packages().stream().map(ResolvedPackage::path).toList();
                    throw new GradleException("ingot: source(\"" + path + "\") names a package that is not in the build list ("
                            + String.join(", ", known) + ")");
                }
            }
            Binary binary = mode.equals(IngotSettings.BINARY)
                    ? new Binary(home, r, verify, workspace, ClasspathBindings.directory(home, root),
                            getParameters().getRefresh().get(), fromSource)
                    : null;
            List<IngotBuild.Package> packages = new ArrayList<>();
            for (ResolvedPackage p : r.resolution().packages()) {
                Materialized m = r.sources().get(p.path());
                if (Files.exists(m.directory().resolve(IngotSettingsPlugin.NO_BUILD_FILE))) {
                    throw new GradleException("ingot: " + p.path() + " contains " + IngotSettingsPlugin.NO_BUILD_FILE
                            + ", a file name reserved by Ingot");
                }
                // ING-111: in either mode, a package with nothing to compile would be an empty jar.
                JavaSources.require(p.path() + " " + p.version(), m.directory());
                List<String> maven = p.manifest().mavenDependencies().stream()
                        .map(d -> d.coordinate() + ":" + d.version()).toList();
                // ADR-0017: the kind of each edge, as the package's manifest declares it.
                List<String> kinds = new ArrayList<>();
                for (GitDependency d : p.manifest().gitDependencies()) {
                    if (d.kind() != DependencyKind.COMPILE) {
                        kinds.add(d.kind().label() + " " + d.path());
                    }
                }
                for (MavenDependency d : p.manifest().mavenDependencies()) {
                    if (d.kind() != DependencyKind.COMPILE) {
                        kinds.add(d.kind().label() + " " + d.coordinate() + ":" + d.version());
                    }
                }
                String consumed = IngotBuild.SOURCE;
                String repository = "";
                String output = "";
                if (binary != null && !fromSource.contains(p.path())) {
                    Output o = binary.plan.get(p.path());
                    Output available = binary.consumable(o);
                    if (available != null) {
                        consumed = IngotBuild.BINARY;
                        repository = binary.cache.repository(available).toString();
                        if (!o.maven().isEmpty()) {
                            // ING-74: ingotCheck resolves its class path again before anything compiles against it.
                            output = Base64.getEncoder().encodeToString(o.encode().getBytes(StandardCharsets.UTF_8)) + ":"
                                    + available.key();
                        }
                    } else {
                        consumed = IngotBuild.PENDING;
                        output = Base64.getEncoder().encodeToString(o.encode().getBytes(StandardCharsets.UTF_8));
                    }
                }
                List<String> processors = p.manifest().build().processors().stream().map(ap -> ap.gav()).toList();
                packages.add(new IngotBuild.Package(p.path(), p.manifest().pkg().name(), p.version(), p.commit(),
                        m.directory().toAbsolutePath().normalize().toString(), p.manifest().pkg().java(), p.dependencies(), maven,
                        p.manifest().pkg().provides(), consumed, repository, output, kinds, processors,
                        p.manifest().build().optionArguments()));
            }
            // Workspace members (ADR-0016) are projects of this build; the settings plugin finds or includes them.
            List<IngotBuild.Member> members = workspace.members().stream()
                    .map(m -> new IngotBuild.Member(m.path(), m.directory().toAbsolutePath().normalize().toString(), "")).toList();
            IngotBuild build = new IngotBuild(packages, members);

            if (!build.synthesized().isEmpty()) {
                Files.createDirectories(Path.of(getParameters().getBuildRoot().get()));
            }
            return build.encode();
        } catch (IOException e) {
            throw new GradleException("ingot: cannot create " + getParameters().getBuildRoot().get() + ": " + e.getMessage(), e);
        } catch (CompileException e) {
            throw new GradleException("ingot: " + e.getMessage() + "\nTo work on it with the IDE's errors, build it from source with"
                    + " ingot { source(\"" + e.path() + "\") } in settings.gradle.kts (docs/gradle-plugin.md#binary-mode).", e);
        } catch (IngotException e) {
            throw new GradleException("ingot: " + e.getMessage(), e);
        }
    }

    /**
     * The output cache of binary mode for one build. Compiles run here, in the thread that
     * evaluates the value source, so the files javac reads are not configuration inputs.
     */
    private static final class Binary {
        final OutputCache cache;
        final Map<String, Output> plan;
        private final boolean verify;
        private final Path bindings;
        private final boolean refresh;
        private final Set<String> fromSource;
        private final br.com.febasi.ingot.lock.Lockfile lock;
        private final Map<String, Optional<Output>> consumed = new HashMap<>();

        Binary(Path home, Workspace.LockResult r, boolean verify, Workspace workspace, Path bindings, boolean refresh,
                Set<String> fromSource) {
            this.cache = new OutputCache(home, w -> LOGGER.warn("ingot: warning: " + w));
            // ADR-0027: with [prebuilt] use = "signed", a missing output may come from a release asset
            // that a trusted signed tag vouches for; the core checks it, the plugin only passes it on.
            workspace.prebuilts(r.lockfile(), new GitHubReleases(), w -> LOGGER.warn("ingot: warning: " + w)).ifPresent(cache::prebuilt);
            this.plan = cache.plan(r.resolution(), r.sources(), r.lockfile());
            this.verify = verify;
            this.bindings = bindings;
            this.refresh = refresh;
            this.fromSource = fromSource;
            this.lock = r.lockfile();
        }

        /**
         * The output to consume {@code o} as a jar now, or {@code null} to build it as a project
         * whose {@code ingotCompile} stores it.
         */
        Output consumable(Output o) {
            Optional<Output> known = consumed.get(o.path());
            if (known == null) {
                known = Optional.ofNullable(find(o));
                consumed.put(o.path(), known);
            }
            return known.orElse(null);
        }

        private Output find(Output o) {
            if (o.maven().isEmpty()) {
                return available(o) ? o : null;
            }
            // ING-74: the output is keyed by the class path Gradle resolves for it, which only a task
            // knows. The key ingot.lock records ([[classpath]]) stands for it, unless this machine
            // recorded another class path for this checkout; ingotCheck checks either one against
            // what Gradle resolves before anything compiles against it. -Pingot.refresh=true
            // ignores this machine's records.
            Map<String, String> closure = new HashMap<>();
            for (String c : o.closure()) {
                Output d = fromSource.contains(c) ? null : consumable(plan.get(c));
                if (d != null) {
                    closure.put(plan.get(c).module(), d.key());
                } else if (!fromSource.contains(c)) {
                    return null;
                }
            }
            // A machine's record stands for the package only while ingot.lock records the same Maven
            // artifacts: never without [[classpath]] entries, never against a locked build's lock.
            Optional<Output> bound = refresh ? Optional.empty()
                    : ClasspathBindings.read(bindings, o).filter(e -> OutputCache.pinnedBy(e, lock));
            Optional<Output> chosen = bound.isPresent() ? bound : OutputCache.pinned(o, closure, lock);
            if (chosen.isEmpty()) {
                return null;
            }
            Output e = chosen.get();
            // Every package it was compiled against must be the output this build consumes, unless
            // the build compiles that package from source.
            Map<String, String> against;
            try {
                against = OutputCache.packageKeys(e);
            } catch (br.com.febasi.ingot.IngotException malformed) {
                return null;
            }
            for (Map.Entry<String, String> c : closure.entrySet()) {
                if (!c.getValue().equals(against.get(c.getKey()))) {
                    return null;
                }
            }
            return (verify ? cache.verify(e) : cache.present(e)) ? e : null;
        }

        /**
         * Whether {@code o}, whose class path the plan fixes, can be consumed as a jar now: it is in
         * the cache (checked against its record with {@code verify}), or Ingot compiles it here
         * because it needs no Maven artifact.
         */
        private boolean available(Output o) {
            if (verify ? cache.verify(o) : cache.present(o)) {
                return true;
            }
            if (!o.selfContained()) {
                return false;
            }
            if (verify) {
                for (String c : o.closure()) {
                    cache.verify(plan.get(c));
                }
            }
            cache.ensure(o, plan);
            return true;
        }
    }
}
