package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.output.ClasspathPins;
import br.com.febasi.ingot.output.CompileClasspath;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * {@code ingotCompile} and {@code ingotCheck} of a package that needs Maven artifacts to compile
 * (ING-32, ING-74, ADR-0032).
 *
 * <p>{@code ingotCompile} runs in a build that compiles the package as a source project: Ingot
 * does not resolve Maven artifacts, so it compiles the package once more with Ingot's recipe
 * against the class path Gradle resolved, into the machine-wide output cache under the key of
 * that effective class path, and records the class path: in {@code ingot.lock}
 * ({@code [[classpath]]}, unless the build is locked) and for this checkout in the Ingot home
 * ({@link ClasspathBindings}). The next build consumes the jar; another checkout of the same lock
 * finds it at once.
 *
 * <p>{@code ingotCheck} runs in a build that consumes the jar, before any {@code JavaCompile} of
 * the build's own projects: it resolves the class path the same way and fails when its key is not
 * the key of the output consumed, after compiling and recording the output of the class path
 * Gradle resolves now, so the next build consumes that one. No build compiles against, or runs,
 * bytecode compiled against another class path than the one it resolves.
 */
@DisableCachingByDefault(because = "It writes into the machine-wide output cache, which is complete or absent per key")
public abstract class StoreOutput extends DefaultTask {
    /** Separates the fields of one {@link #getClasspathEntries()} entry; a tab is never part of a coordinate or path. */
    private static final String FIELD = "\t";

    /** The Base64 of the encoded planned {@link Output}. */
    @Input
    public abstract Property<String> getOutput();

    /** For {@code ingotCheck}: the key of the output the build consumes. Empty for {@code ingotCompile}. */
    @Input
    public abstract Property<String> getConsumedKey();

    /** {@code INGOT_HOME}. */
    @Input
    public abstract Property<String> getHome();

    /** The directory of {@code ingot.lock}. */
    @Input
    public abstract Property<String> getRootDirectory();

    /** Whether the build may not change {@code ingot.lock} ({@code ingot.locked}). */
    @Input
    public abstract Property<Boolean> getLocked();

    /** Where this machine records the class paths of this checkout ({@link ClasspathBindings}). */
    @Input
    public abstract Property<String> getBindings();

    /** The package's compile class path, as Gradle resolved it; it also carries the tasks that build it. */
    @Classpath
    public abstract ConfigurableFileCollection getClasspath();

    /** {@code kind<TAB>artifact<TAB>version<TAB>file} for each resolved artifact of the compile class path, in order ({@link #classpathEntries}). */
    @Input
    public abstract ListProperty<String> getClasspathEntries();

    /**
     * The packages of the closure that are projects of this build with their own
     * {@code ingotCompile}: project path to the Base64 of their planned {@link Output}. This task
     * runs after theirs and compiles against their stored output instead of the project's classes.
     */
    @Input
    public abstract MapProperty<String, String> getPackageProjects();

    /**
     * The package's annotation processor path, as Gradle resolved it and {@code ingotProcessors}
     * checked against {@code ingot.lock} (ADR-0020); empty without processors.
     */
    @Classpath
    public abstract ConfigurableFileCollection getProcessorPath();

    /** For {@code ingotCheck}: written when the class path matched, so an unchanged class path is not checked again. */
    @org.gradle.api.tasks.Optional
    @OutputFile
    public abstract RegularFileProperty getChecked();

    /**
     * The resolved compile class path as {@link #getClasspathEntries()} holds it: a module by its
     * artifact as {@code ingot.lock} writes it ({@link VerifyProcessors#artifact}) and its version.
     */
    static List<String> classpathEntries(Collection<ResolvedArtifactResult> artifacts) {
        List<String> out = new ArrayList<>();
        for (ResolvedArtifactResult a : artifacts) {
            ComponentIdentifier id = a.getId().getComponentIdentifier();
            String file = a.getFile().getAbsolutePath();
            if (id instanceof ModuleComponentIdentifier m) {
                out.add(String.join(FIELD, "module", VerifyProcessors.artifact(m, a.getFile()), m.getVersion(), file));
            } else if (id instanceof ProjectComponentIdentifier p) {
                out.add(String.join(FIELD, "project", p.getProjectPath(), "", file));
            } else {
                out.add(String.join(FIELD, "file", "", "", file));
            }
        }
        return out;
    }

    @TaskAction
    void store() {
        Output o = decode(getOutput().get());
        List<Path> processorPath = getProcessorPath().getFiles().stream().map(File::toPath).toList();
        Path bindings = Path.of(getBindings().get());
        String consumed = getConsumedKey().getOrElse("");
        try {
            OutputCache cache = new OutputCache(Path.of(getHome().get()), w -> getLogger().warn("ingot: warning: " + w));
            CompileClasspath classpath = classpath(cache, bindings);
            Output actual = OutputCache.effective(o, classpath.lines());
            Lockfile lock = Lockfile.read(Path.of(getRootDirectory().get())).orElse(new Lockfile(List.of()));
            if (getLocked().get() && !lock.classpath(o.path()).isEmpty() && !OutputCache.pinnedBy(actual, lock)) {
                throw new GradleException("ingot: ingot.lock records another class path for " + o.path() + " " + o.version()
                        + " than the one Gradle resolves now (" + lock.classpath(o.path()).stream().map(e -> e.artifact() + ":"
                        + e.version()).toList() + " recorded, " + OutputCache.pins(actual).stream().map(e -> e.artifact() + ":"
                        + e.version()).toList() + " resolved). Nothing compiled against its output. The lock is out of date:"
                        + " update ingot.lock by building once without -Pingot.locked=true, then review and commit its"
                        + " [[classpath]] entries (docs/lockfile.md#class-paths-of-compiled-packages).");
            }
            if (!consumed.isEmpty() && actual.key().equals(consumed)) {
                record(actual, bindings);
                mark();
                return;
            }
            Optional<Output> stored = cache.store(o, classpath, processorPath);
            if (stored.isPresent()) {
                record(stored.get(), bindings);
            }
            if (!consumed.isEmpty()) {
                throw new GradleException("ingot: the class path of " + o.path() + " " + o.version() + " changed since this build"
                        + " chose its compiled output: Gradle resolves another class path for it than the one its output was"
                        + " compiled against (a platform, a constraint or a repository changed, or ingot.lock records another one)."
                        + " Nothing compiled against the old output. Ingot compiled it for the class path Gradle resolves now and"
                        + " recorded that class path; run the build again (docs/gradle-plugin.md#binary-mode).");
            }
        } catch (IngotException e) {
            throw new GradleException("ingot: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new GradleException("ingot: cannot record the class path of " + o.path() + " in " + bindings + ": " + e.getMessage(), e);
        }
    }

    /** The class path Gradle resolved, every file of it, as the core names it. */
    private CompileClasspath classpath(OutputCache cache, Path bindings) {
        CompileClasspath classpath = new CompileClasspath();
        Map<String, String> projects = getPackageProjects().get();
        for (String e : getClasspathEntries().get()) {
            String[] f = e.split(FIELD, 4);
            Path file = Path.of(f[3]);
            switch (f[0]) {
                case "module" -> classpath.module(f[1], f[2], file, cache.root());
                case "project" -> {
                    Optional<Output> stored = projects.containsKey(f[1])
                            ? ClasspathBindings.read(bindings, decode(projects.get(f[1]))).filter(cache::present)
                            : Optional.empty();
                    if (stored.isPresent()) {
                        classpath.output(stored.get(), cache.jar(stored.get()));
                    } else {
                        classpath.file(file);
                    }
                }
                default -> classpath.file(file);
            }
        }
        // Files added to the class path by hand, outside any configuration, are part of the compile too.
        for (File f : getClasspath().getFiles()) {
            if (!classpath.contains(f.toPath()) && getClasspathEntries().get().stream().noneMatch(e -> e.endsWith(FIELD + f.getAbsolutePath()))) {
                classpath.file(f.toPath());
            }
        }
        return classpath;
    }

    /**
     * Records the class path of {@code effective}: in {@code ingot.lock} unless locked, and for this
     * checkout in the Ingot home only while the lock records the same Maven artifacts (ADR-0032
     * rule 5), so a locked build of a package the lock records nothing for writes no record.
     */
    private void record(Output effective, Path bindings) throws IOException {
        Path root = Path.of(getRootDirectory().get());
        if (!getLocked().get() && ClasspathPins.record(root, effective)) {
            getLogger().lifecycle("ingot: recorded the class path of " + effective.path() + " in " + root.resolve("ingot.lock"));
        }
        if (!effective.classpath().isEmpty() && Lockfile.read(root).filter(l -> OutputCache.pinnedBy(effective, l)).isPresent()) {
            Output planned = decode(getOutput().get());
            ClasspathBindings.write(bindings, planned, effective.classpath());
        }
    }

    private void mark() throws IOException {
        if (getChecked().isPresent()) {
            Path marker = getChecked().get().getAsFile().toPath();
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, getConsumedKey().get() + "\n");
        }
    }

    private static Output decode(String base64) {
        return Output.decode(new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8));
    }
}
