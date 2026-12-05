package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.output.CompileClasspath;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * {@code ingotCompile} of a package that needs Maven artifacts to compile (ING-32): Ingot does
 * not resolve Maven artifacts, so the first build that needs such a package builds it as a
 * source project, and this task compiles it once more with Ingot's recipe against the class
 * path Gradle resolved, into the machine-wide output cache under the key of that effective class
 * path (ING-74), and records the class path for this build ({@link ClasspathBindings}). The next
 * build of this project consumes the jar; another project whose class path is the same finds the
 * same entry and compiles nothing with Ingot (docs/gradle-plugin.md#binary-mode).
 *
 * <p>It writes outside the project, into a cache that is complete or absent per key, so Gradle
 * tracks no state for it; it compiles nothing when the entry exists.
 */
@DisableCachingByDefault(because = "It writes into the machine-wide output cache, which is complete or absent per key")
public abstract class StoreOutput extends DefaultTask {
    /** Separates the fields of one {@link #getClasspathEntries()} entry; a tab is never part of a coordinate or path. */
    private static final String FIELD = "\t";

    /** The Base64 of the encoded planned {@link Output}. */
    @Input
    public abstract Property<String> getOutput();

    /** {@code INGOT_HOME}. */
    @Input
    public abstract Property<String> getHome();

    /** Where this build records effective class paths ({@link ClasspathBindings}). */
    @Input
    public abstract Property<String> getBindings();

    /** The package's compile class path, as Gradle resolved it; it also carries the tasks that build it. */
    @Classpath
    public abstract ConfigurableFileCollection getClasspath();

    /** {@code kind<TAB>id<TAB>file} for each entry of the compile class path, in order ({@link #classpathEntries}). */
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

    /** The resolved compile class path as {@link #getClasspathEntries()} holds it. */
    static List<String> classpathEntries(Collection<ResolvedArtifactResult> artifacts) {
        List<String> out = new ArrayList<>();
        for (ResolvedArtifactResult a : artifacts) {
            ComponentIdentifier id = a.getId().getComponentIdentifier();
            String file = a.getFile().getAbsolutePath();
            if (id instanceof ModuleComponentIdentifier m) {
                out.add(String.join(FIELD, "module", m.getGroup() + ":" + m.getModule() + ":" + m.getVersion(), file));
            } else if (id instanceof ProjectComponentIdentifier p) {
                out.add(String.join(FIELD, "project", p.getProjectPath(), file));
            } else {
                out.add(String.join(FIELD, "file", id.getDisplayName().replace(FIELD, " "), file));
            }
        }
        return out;
    }

    @TaskAction
    void store() {
        Output o = decode(getOutput().get());
        List<Path> processorPath = getProcessorPath().getFiles().stream().map(File::toPath).toList();
        Path bindings = Path.of(getBindings().get());
        try {
            OutputCache cache = new OutputCache(Path.of(getHome().get()), w -> getLogger().warn("ingot: warning: " + w));
            CompileClasspath classpath = new CompileClasspath();
            Map<String, String> projects = getPackageProjects().get();
            for (String e : getClasspathEntries().get()) {
                String[] f = e.split(FIELD, 3);
                Path file = Path.of(f[2]);
                switch (f[0]) {
                    case "module" -> classpath.module(f[1], file, cache.root());
                    case "project" -> {
                        Optional<Output> stored = projects.containsKey(f[1])
                                ? ClasspathBindings.read(bindings, decode(projects.get(f[1]))).filter(cache::present)
                                : Optional.empty();
                        if (stored.isPresent()) {
                            classpath.output(stored.get(), cache.jar(stored.get()));
                        } else {
                            classpath.file("project:" + f[1], file);
                        }
                    }
                    default -> classpath.file(f[1], file);
                }
            }
            Optional<Output> stored = cache.store(o, classpath, processorPath);
            if (stored.isPresent()) {
                ClasspathBindings.write(bindings, o, classpath.lines());
            }
        } catch (IngotException e) {
            throw new GradleException("ingot: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new GradleException("ingot: cannot record the class path of " + o.path() + " in " + bindings + ": " + e.getMessage(), e);
        }
    }

    private static Output decode(String base64) {
        return Output.decode(new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8));
    }
}
