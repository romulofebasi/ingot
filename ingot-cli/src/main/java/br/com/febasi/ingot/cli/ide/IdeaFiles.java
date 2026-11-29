package br.com.febasi.ingot.cli.ide;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The IntelliJ IDEA project files. The root is a module; every git package is a module of its
 * own (named {@code ingot.<id>}, so IntelliJ groups them under {@code ingot}) whose content root
 * is its read-only tree in the Ingot cache, as the Gradle bridge presents them. Module and
 * library dependencies follow the model's graph and are exported, so a dependency's API types
 * reach its consumers. Passed-through Maven artifacts are project libraries.
 */
final class IdeaFiles {
    static final String MODULES = ".idea/modules.xml";
    static final String MISC = ".idea/misc.xml";
    /** Directory of the package modules; every {@code .iml} in it belongs to Ingot. */
    static final String PACKAGE_DIR = ".idea/ingot";
    static final String LIBRARY_DIR = ".idea/libraries";
    /** File name prefix of the libraries Ingot writes in {@link #LIBRARY_DIR}. */
    static final String LIBRARY_PREFIX = "ingot_";

    private IdeaFiles() {}

    static String moduleName(IdeLayout.Unit u) {
        return "ingot." + u.id();
    }

    static String libraryName(IdeLayout.Library lib) {
        return "Ingot: " + lib.label();
    }

    static String libraryFile(IdeLayout.Library lib) {
        return LIBRARY_DIR + "/" + LIBRARY_PREFIX + lib.label().replaceAll("[^A-Za-z0-9]", "_") + ".xml";
    }

    static String rootModuleFile(IdeLayout layout) {
        return layout.model.root().name() + ".iml";
    }

    static String packageModuleFile(IdeLayout.Unit u) {
        return PACKAGE_DIR + "/" + moduleName(u) + ".iml";
    }

    /** File contents by path relative to the root. */
    static Map<String, String> render(IdeLayout layout) {
        Map<String, String> files = new TreeMap<>();
        files.put(MISC, misc(layout.model.root().java()));
        files.put(MODULES, modules(layout));
        files.put(rootModuleFile(layout), rootModule(layout));
        for (IdeLayout.Unit u : layout.units) {
            files.put(packageModuleFile(u), packageModule(layout, u));
        }
        for (IdeLayout.Library lib : layout.libraries.values()) {
            files.put(libraryFile(lib), library(lib));
        }
        return files;
    }

    private static String level(String java) {
        return "JDK_" + java;
    }

    private static String misc(String java) {
        return new Xml("  ").open("project", "version", "4")
                .open("component", "name", "ProjectRootManager", "version", "2", "languageLevel", level(java),
                        "project-jdk-name", java, "project-jdk-type", "JavaSDK")
                .empty("output", "url", "file://$PROJECT_DIR$/out")
                .close("component").close("project").toString();
    }

    private static String modules(IdeLayout layout) {
        List<String> files = new ArrayList<>();
        files.add(rootModuleFile(layout));
        layout.units.forEach(u -> files.add(packageModuleFile(u)));
        Xml x = new Xml("  ").open("project", "version", "4").open("component", "name", "ProjectModuleManager").open("modules");
        for (String f : files) {
            x.empty("module", "fileurl", "file://$PROJECT_DIR$/" + f, "filepath", "$PROJECT_DIR$/" + f);
        }
        return x.close("modules").close("component").close("project").toString();
    }

    private static String rootModule(IdeLayout layout) {
        IdeModel.Root root = layout.model.root();
        Xml x = start(root.java()).open("content", "url", "file://$MODULE_DIR$");
        for (IdeLayout.Folder f : layout.rootFolders) {
            folder(x, "file://$MODULE_DIR$/" + f.path(), f);
        }
        x.empty("excludeFolder", "url", "file://$MODULE_DIR$/bin").empty("excludeFolder", "url", "file://$MODULE_DIR$/out")
                .close("content");
        x.empty("orderEntry", "type", "inheritedJdk").empty("orderEntry", "type", "sourceFolder", "forTests", "false");

        // Module dependencies by package path; a test scope only when no main use exists.
        Map<String, Boolean> modules = new TreeMap<>();
        root.dependencies().forEach(p -> modules.put(p, false));
        root.devDependencies().forEach(p -> modules.putIfAbsent(p, true));
        root.maven().stream().filter(m -> m.providedBy() != null)
                .forEach(m -> modules.merge(m.providedBy(), m.test(), (a, b) -> a && b));
        modules.forEach((path, test) -> module(x, layout.unit(path), test, false));
        Map<String, Boolean> libs = new TreeMap<>();
        root.maven().stream().filter(m -> m.providedBy() == null)
                .forEach(m -> libs.merge(m.coordinate(), m.test(), (a, b) -> a && b));
        libs.forEach((coordinate, test) -> library(x, layout.libraries.get(coordinate), test, false));
        return finish(x);
    }

    private static String packageModule(IdeLayout layout, IdeLayout.Unit u) {
        IdeModel.Pkg p = u.pkg();
        Xml x = start(p.java()).open("content", "url", Xml.fileUrl(p.directory()));
        for (IdeLayout.Folder f : u.folders()) {
            folder(x, Xml.fileUrl(p.directory().resolve(f.path())), f);
        }
        x.close("content");
        x.empty("orderEntry", "type", "inheritedJdk").empty("orderEntry", "type", "sourceFolder", "forTests", "false");
        Map<String, Boolean> modules = new LinkedHashMap<>();
        p.dependencies().forEach(d -> modules.put(d, false));
        p.maven().stream().filter(m -> m.providedBy() != null).map(IdeModel.Maven::providedBy).sorted()
                .forEach(d -> modules.put(d, false));
        modules.keySet().forEach(d -> module(x, layout.unit(d), false, true));
        p.maven().stream().filter(m -> m.providedBy() == null).map(IdeModel.Maven::coordinate).sorted().distinct()
                .forEach(c -> library(x, layout.libraries.get(c), false, true));
        return finish(x);
    }

    private static Xml start(String java) {
        return new Xml("  ").open("module", "type", "JAVA_MODULE", "version", "4")
                .open("component", "name", "NewModuleRootManager", "LANGUAGE_LEVEL", level(java), "inherit-compiler-output", "true")
                .empty("exclude-output");
    }

    private static String finish(Xml x) {
        return x.close("component").close("module").toString();
    }

    private static void folder(Xml x, String url, IdeLayout.Folder f) {
        if (f.resources()) {
            x.empty("sourceFolder", "url", url, "type", f.test() ? "java-test-resource" : "java-resource");
        } else {
            x.empty("sourceFolder", "url", url, "isTestSource", f.test() ? "true" : "false");
        }
    }

    /** A package without a tree has no module; it was reported when the layout was built. */
    private static void module(Xml x, IdeLayout.Unit u, boolean test, boolean exported) {
        if (u != null) {
            x.empty("orderEntry", "type", "module", "module-name", moduleName(u), "exported", exported ? "" : null,
                    "scope", test ? "TEST" : null);
        }
    }

    /** An artifact missing from the local repository has no library; it was reported when the layout was built. */
    private static void library(Xml x, IdeLayout.Library lib, boolean test, boolean exported) {
        if (lib != null) {
            x.empty("orderEntry", "type", "library", "exported", exported ? "" : null, "scope", test ? "TEST" : null,
                    "name", libraryName(lib), "level", "project");
        }
    }

    private static String library(IdeLayout.Library lib) {
        Xml x = new Xml("  ").open("component", "name", "libraryTable").open("library", "name", libraryName(lib))
                .open("CLASSES").empty("root", "url", Xml.jarUrl(lib.jar())).close("CLASSES")
                .empty("JAVADOC");
        if (lib.sources() == null) {
            x.empty("SOURCES");
        } else {
            x.open("SOURCES").empty("root", "url", Xml.jarUrl(lib.sources())).close("SOURCES");
        }
        return x.close("library").close("component").toString();
    }
}
