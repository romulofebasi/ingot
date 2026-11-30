package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * {@code ingotCompile} of a package that needs Maven artifacts to compile (ING-32): Ingot does
 * not resolve Maven artifacts, so the first build that needs such a package builds it as a
 * source project, and this task compiles it once more with Ingot's recipe against the class
 * path Gradle resolved, into the machine-wide output cache. The next build, in this project or
 * any other, consumes the jar (docs/gradle-plugin.md#binary-mode).
 *
 * <p>It writes outside the project, into a cache that is complete or absent per key, so Gradle
 * tracks no state for it; it does nothing when the entry exists.
 */
@DisableCachingByDefault(because = "It writes into the machine-wide output cache, which is complete or absent per key")
public abstract class StoreOutput extends DefaultTask {
    /** The Base64 of the encoded {@link Output}. */
    @Input
    public abstract Property<String> getOutput();

    /** {@code INGOT_HOME}. */
    @Input
    public abstract Property<String> getHome();

    /** The package's compile class path, as Gradle resolved it. */
    @Classpath
    public abstract ConfigurableFileCollection getClasspath();

    /**
     * The package's annotation processor path, as Gradle resolved it and {@code ingotProcessors}
     * checked against {@code ingot.lock} (ADR-0020); empty without processors.
     */
    @Classpath
    public abstract ConfigurableFileCollection getProcessorPath();

    @TaskAction
    void store() {
        Output o = Output.decode(new String(Base64.getDecoder().decode(getOutput().get()), StandardCharsets.UTF_8));
        List<Path> classpath = getClasspath().getFiles().stream().map(File::toPath).toList();
        List<Path> processorPath = getProcessorPath().getFiles().stream().map(File::toPath).toList();
        try {
            new OutputCache(Path.of(getHome().get()), w -> getLogger().warn("ingot: warning: " + w)).store(o, classpath, processorPath);
        } catch (IngotException e) {
            throw new GradleException("ingot: " + e.getMessage(), e);
        }
    }
}
