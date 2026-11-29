package br.com.febasi.ingot.gradle;

import java.io.File;
import org.gradle.api.Plugin;
import org.gradle.api.initialization.ProjectDescriptor;
import org.gradle.api.initialization.Settings;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;

/**
 * The {@code br.com.febasi.ingot} settings plugin (ADR-0001, ADR-0009 bridge mode).
 *
 * <p>It reads {@code ingot.toml} next to the settings script, locks and materializes the
 * build list through the core, and includes each git package as a project
 * {@code :ingot:<name>} whose directory is the read-only cached source tree and whose build
 * directory is {@code build/ingot/<name>} under the root project. See docs/gradle-plugin.md.
 *
 * <p>Gradle properties: {@code ingot.locked=true} fails instead of writing
 * {@code ingot.lock} (use it in CI); {@code ingot.refresh=true} asks the hosts even when the
 * lock already answers, as {@code ingot lock --refresh}; {@code ingot.verify=true} hashes every
 * cached source tree again instead of trusting its verification record, as
 * {@code --verify}; {@code ingot.home} overrides
 * {@code INGOT_HOME}.
 */
public class IngotSettingsPlugin implements Plugin<Settings> {
    /**
     * The build file name of synthesized projects. No such file exists in a package, so
     * Gradle never evaluates a build script that a dependency ships: packages cannot run
     * code at build time (docs/architecture.md, Integrity).
     */
    static final String NO_BUILD_FILE = "ingot-synthesized-project-has-no-build-script.gradle.kts";

    @Override
    public void apply(Settings settings) {
        File rootDir = settings.getSettingsDir();
        ProviderFactory providers = settings.getProviders();
        Provider<Boolean> locked = providers.gradleProperty("ingot.locked")
                .map(v -> v.isBlank() || Boolean.parseBoolean(v.strip()))
                .orElse(false);
        Provider<Boolean> refresh = providers.gradleProperty("ingot.refresh")
                .map(v -> v.isBlank() || Boolean.parseBoolean(v.strip()))
                .orElse(false);
        Provider<Boolean> verify = providers.gradleProperty("ingot.verify")
                .map(v -> v.isBlank() || Boolean.parseBoolean(v.strip()))
                .orElse(false);
        Provider<String> home = providers.gradleProperty("ingot.home")
                .orElse(providers.environmentVariable("INGOT_HOME"))
                .orElse(providers.systemProperty("user.home").map(h -> h + File.separator + ".ingot"));

        File buildRoot = new File(new File(rootDir, "build"), "ingot");
        String encoded = providers.of(ResolveBuild.class, spec -> {
            spec.getParameters().getRootDirectory().set(rootDir.getAbsolutePath());
            spec.getParameters().getHome().set(home);
            spec.getParameters().getLocked().set(locked);
            spec.getParameters().getRefresh().set(refresh);
            spec.getParameters().getVerify().set(verify);
            spec.getParameters().getBuildRoot().set(buildRoot.getAbsolutePath());
        }).get();
        IngotBuild build = IngotBuild.decode(encoded);

        if (!build.packages().isEmpty()) {
            // ResolveBuild created buildRoot: checking it here would make it a configuration cache input.
            settings.include(IngotBuild.GROUP_PROJECT);
            settings.project(IngotBuild.GROUP_PROJECT).setProjectDir(buildRoot);
        }
        for (IngotBuild.Package p : build.packages()) {
            String path = build.projectPath(p.path());
            settings.include(path);
            ProjectDescriptor d = settings.project(path);
            d.setProjectDir(new File(p.directory()));
            d.setBuildFileName(NO_BUILD_FILE);
        }
        settings.getGradle().getLifecycle().beforeProject(new ConfigureProject(encoded, buildRoot.getAbsolutePath()));
    }
}
