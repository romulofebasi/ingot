package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.processor.Processors;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * {@code ingotProcessors} of a package that declares annotation processors (ADR-0020): hands the
 * {@code annotationProcessor} artifacts Gradle resolved to the core, which checks every jar
 * against its SHA-256 in {@code ingot.lock}, records the ones that are new unless the build is
 * locked, and refuses a jar whose bytes differ. {@code compileJava} and {@code ingotCompile}
 * depend on it, so no processor runs before its bytes are checked.
 *
 * <p>Its inputs are plain values and a provider of the resolved artifacts, so the configuration
 * cache stores it; it keeps no state and runs on every build.
 */
@DisableCachingByDefault(because = "it checks the processor path against ingot.lock on every build and produces no output")
public abstract class VerifyProcessors extends DefaultTask {
    /** Separates the fields of one {@link #getJars()} entry; a tab is never part of a coordinate. */
    private static final String FIELD = "\t";

    /** The package path whose processor path this is. */
    @Input
    public abstract Property<String> getPackagePath();

    /** The directory of {@code ingot.lock}. */
    @Input
    public abstract Property<String> getRootDirectory();

    /** Fail instead of writing {@code ingot.lock} ({@code ingot.locked}). */
    @Input
    public abstract Property<Boolean> getLocked();

    /** The processors the package declares ({@code group:artifact:version}), in order. */
    @Input
    public abstract ListProperty<String> getDeclared();

    /** {@code artifact<TAB>version<TAB>file} for each jar of the processor path ({@link #describe}). */
    @Input
    public abstract ListProperty<String> getJars();

    /**
     * The jars of a resolved processor path as {@link #getJars()} holds them: the artifact is
     * {@code group:artifact}, followed by {@code :extension[:classifier]} when the file is not
     * {@code <artifact>-<version>.jar}, the format of {@code ingot.lock}.
     */
    static List<String> describe(Collection<ResolvedArtifactResult> artifacts) {
        List<String> out = new ArrayList<>();
        for (ResolvedArtifactResult a : artifacts) {
            ComponentIdentifier id = a.getId().getComponentIdentifier();
            if (!(id instanceof ModuleComponentIdentifier m)) {
                throw new GradleException("ingot: the annotation processor path holds " + id.getDisplayName()
                        + ", which is not a published artifact; a processor path holds only Maven artifacts (ADR-0020)");
            }
            File file = a.getFile();
            out.add(artifact(m, file) + FIELD + m.getVersion() + FIELD + file.getAbsolutePath());
        }
        return out;
    }

    /**
     * The artifact of {@code file} as {@code ingot.lock} names it: {@code group:artifact}, followed
     * by {@code :extension[:classifier]} when the file is not {@code <artifact>-<version>.jar}.
     */
    static String artifact(ModuleComponentIdentifier m, File file) {
        String plain = m.getModule() + "-" + m.getVersion() + ".jar";
        String artifact = m.getGroup() + ":" + m.getModule();
        String name = file.getName();
        if (!name.equals(plain)) {
            int dot = name.lastIndexOf('.');
            String extension = dot < 0 ? "" : name.substring(dot + 1);
            String stem = dot < 0 ? name : name.substring(0, dot);
            String prefix = m.getModule() + "-" + m.getVersion();
            String classifier = stem.startsWith(prefix + "-") ? stem.substring(prefix.length() + 1) : "";
            artifact += ":" + extension + (classifier.isEmpty() ? "" : ":" + classifier);
        }
        return artifact;
    }

    @TaskAction
    void verify() {
        List<Processors.Jar> jars = new ArrayList<>();
        for (String j : getJars().get()) {
            String[] f = j.split(FIELD, 3);
            jars.add(new Processors.Jar(f[0], f[1], Path.of(f[2])));
        }
        try {
            if (Processors.verify(Path.of(getRootDirectory().get()), getPackagePath().get(), getDeclared().get(), jars,
                    getLocked().get())) {
                getLogger().lifecycle("ingot: pinned the annotation processor path of " + getPackagePath().get() + " in "
                        + Path.of(getRootDirectory().get()).resolve("ingot.lock"));
            }
        } catch (IngotException e) {
            throw new GradleException("ingot: " + e.getMessage(), e);
        }
    }
}
