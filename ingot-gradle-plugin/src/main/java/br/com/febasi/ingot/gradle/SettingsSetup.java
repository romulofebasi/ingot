package br.com.febasi.ingot.gradle;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import org.gradle.api.initialization.ProjectDescriptor;
import org.gradle.api.initialization.Settings;
import org.gradle.api.initialization.resolve.RepositoriesMode;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;

/**
 * What {@link IngotSettingsPlugin} does once it knows the Gradle is new enough: it uses
 * {@code Gradle.getLifecycle()}, new in 8.8, so it lives apart from the plugin class.
 */
final class SettingsSetup {
    private SettingsSetup() {
    }

    static void apply(Settings settings) {
        ProviderFactory providers = settings.getProviders();
        IngotSettings extension = settings.getExtensions().create("ingot", IngotSettings.class);
        extension.getMode().convention(providers.gradleProperty("ingot.mode").orElse(IngotSettings.BINARY));
        // The ingot block runs after the plugin is applied, so the build is set up once the
        // settings script is evaluated.
        settings.getGradle().settingsEvaluated(s -> configure(s, extension));
    }

    private static void configure(Settings settings, IngotSettings extension) {
        File rootDir = settings.getSettingsDir();
        ProviderFactory providers = settings.getProviders();
        Provider<Boolean> locked = flag(providers, "ingot.locked");
        Provider<Boolean> refresh = flag(providers, "ingot.refresh");
        Provider<Boolean> verify = flag(providers, "ingot.verify");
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
            spec.getParameters().getMode().set(extension.getMode());
            spec.getParameters().getSourcePackages().set(extension.getSourcePackages());
        }).get();
        IngotBuild build = members(settings, IngotBuild.decode(encoded));
        encoded = build.encode();

        if (!build.synthesized().isEmpty()) {
            // ResolveBuild created buildRoot: checking it here would make it a configuration cache input.
            settings.include(IngotBuild.GROUP_PROJECT);
            settings.project(IngotBuild.GROUP_PROJECT).setProjectDir(buildRoot);
        }
        for (IngotBuild.Package p : build.synthesized()) {
            String path = build.projectPath(p.path());
            settings.include(path);
            ProjectDescriptor d = settings.project(path);
            d.setProjectDir(new File(p.directory()));
            d.setBuildFileName(IngotSettingsPlugin.NO_BUILD_FILE);
        }
        ConfigureProject.repositories(settings.getDependencyResolutionManagement().getRepositories(), build);
        boolean preferProject = settings.getDependencyResolutionManagement().getRepositoriesMode().get()
                == RepositoriesMode.PREFER_PROJECT;
        settings.getGradle().getLifecycle().beforeProject(
                new ConfigureProject(encoded, buildRoot.getAbsolutePath(), home.get(), preferProject, rootDir.getAbsolutePath(),
                        locked.get()));
    }

    /**
     * Makes every workspace member (ADR-0016) a project of the build: the project the settings
     * script already includes for the member's directory, or a new one named after its
     * subdirectory ({@code lib} is {@code :lib}, {@code tools/cli} is {@code :tools:cli}). A
     * member keeps its own build script: it is this repository's code, not a dependency.
     */
    private static IngotBuild members(Settings settings, IngotBuild build) {
        if (build.members().isEmpty()) {
            return build;
        }
        Map<String, String> projects = new HashMap<>();
        for (IngotBuild.Member m : build.members()) {
            File dir = new File(m.directory());
            String path = find(settings.getRootProject(), canonical(dir));
            if (path == null) {
                String relative = settings.getSettingsDir().toPath().toAbsolutePath().normalize()
                        .relativize(dir.toPath().toAbsolutePath().normalize()).toString().replace(File.separatorChar, '/');
                path = ":" + relative.replace('/', ':');
                settings.include(path);
                settings.project(path).setProjectDir(dir);
            }
            projects.put(m.path(), path);
        }
        return build.withMemberProjects(projects);
    }

    /** The path of the project whose directory is {@code dir}, or {@code null}. */
    private static String find(ProjectDescriptor project, File dir) {
        if (canonical(project.getProjectDir()).equals(dir)) {
            return project.getPath();
        }
        for (ProjectDescriptor child : project.getChildren()) {
            String found = find(child, dir);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static File canonical(File f) {
        try {
            return f.getCanonicalFile();
        } catch (IOException e) {
            return f.getAbsoluteFile();
        }
    }

    private static Provider<Boolean> flag(ProviderFactory providers, String name) {
        return providers.gradleProperty(name).map(v -> v.isBlank() || Boolean.parseBoolean(v.strip())).orElse(false);
    }
}
