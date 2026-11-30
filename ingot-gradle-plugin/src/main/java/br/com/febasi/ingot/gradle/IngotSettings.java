package br.com.febasi.ingot.gradle;

import java.util.List;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;

/**
 * The {@code ingot} block of {@code settings.gradle.kts} (ADR-0009, docs/gradle-plugin.md#modes):
 *
 * <pre>{@code
 * ingot {
 *     mode = "binary"                       // the default; "source" builds every package from source
 *     source("github.com/acme/money-java")  // this package from source, the others binary
 * }
 * }</pre>
 *
 * <p>The Gradle property {@code ingot.mode} sets the default of {@link #getMode()}.
 */
public abstract class IngotSettings {
    /** The mode values. */
    static final String BINARY = "binary";
    static final String SOURCE = "source";

    /** {@code binary} (the default) or {@code source}. */
    public abstract Property<String> getMode();

    /** Package paths built from source in binary mode. */
    public abstract SetProperty<String> getSourcePackages();

    /** Builds these packages from source as projects of the build, in binary mode too. */
    public void source(String... paths) {
        getSourcePackages().addAll(List.of(paths));
    }
}
