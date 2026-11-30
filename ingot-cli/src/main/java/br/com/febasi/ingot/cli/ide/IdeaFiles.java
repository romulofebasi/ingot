package br.com.febasi.ingot.cli.ide;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The IntelliJ IDEA project files. The root is a module, every workspace member is a module
 * named after its package whose content root is its directory, and every git package is a
 * module of its own (named {@code ingot.<id>}, so IntelliJ groups them under {@code ingot})
 * whose content root is its read-only tree in the Ingot cache, as the Gradle bridge presents
 * them. Module and library dependencies follow the model's graph with the scope of their kind
 * (ADR-0017): {@code compile} and {@code optional} as COMPILE, {@code compile-only} as PROVIDED,
 * {@code runtime-only} as RUNTIME, dev-dependencies as TEST. A dependency of a package or a
 * member is exported when its consumers see it ({@code compile} and {@code runtime-only}), so a
 * dependency's API types reach its consumers. Passed-through Maven artifacts are project
 * libraries.
 */
final class IdeaFiles {
    static final String MODULES = ".idea/modules.xml";
    static final String MISC = ".idea/misc.xml";
    /** Directory of the package modules; every {@code .iml} in it belongs to Ingot. */
    static final String PACKAGE_DIR = ".idea/ingot";
    /** Directory of the workspace member modules; every {@code .iml} in it belongs to Ingot. */
    static final String MEMBER_DIR = PACKAGE_DIR + "/members";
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

    /** {@code <name>.iml} at the root, {@code .idea/ingot/members/<name>.iml} for a member. */
    static String localModuleFile(IdeModel.Local l) {
        return l.isRoot() ? l.name() + ".iml" : MEMBER_DIR + "/" + l.name() + ".iml";
    }

    static String packageModuleFile(IdeLayout.Unit u) {
        return PACKAGE_DIR + "/" + moduleName(u) + ".iml";
    }

    /** File contents by path relative to the root. */
    static Map<String, String> render(IdeLayout layout) {
        Map<String, String> files = new TreeMap<>();
        files.put(MISC, misc(layout.model.root().java()));
        files.put(MODULES, modules(layout));
        for (IdeModel.Local l : layout.model.locals()) {
            files.put(localModuleFile(l), localModule(layout, l));
        }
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
        layout.model.locals().forEach(l -> files.add(localModuleFile(l)));
        layout.units.forEach(u -> files.add(packageModuleFile(u)));
        Xml x = new Xml("  ").open("project", "version", "4").open("component", "name", "ProjectModuleManager").open("modules");
        for (String f : files) {
            x.empty("module", "fileurl", "file://$PROJECT_DIR$/" + f, "filepath", "$PROJECT_DIR$/" + f);
        }
        return x.close("modules").close("component").close("project").toString();
    }

    /** IntelliJ's scope of a kind; {@code null} is COMPILE, the default. */
    static String scope(IdeModel.Kind kind) {
        return switch (kind) {
            case COMPILE_ONLY -> "PROVIDED";
            case RUNTIME_ONLY -> "RUNTIME";
            case COMPILE, OPTIONAL -> null;
        };
    }

    /** One order entry: a module or library, its scope ({@code null} for COMPILE) and whether it is exported. */
    private record Use(String scope, boolean exported) {
        /** Two uses of one module: COMPILE wins, PROVIDED and RUNTIME together are COMPILE, TEST only alone. */
        Use merge(Use other) {
            String s;
            if (Objects.equals(scope, other.scope)) {
                s = scope;
            } else if ("TEST".equals(scope)) {
                s = other.scope;
            } else if ("TEST".equals(other.scope)) {
                s = scope;
            } else {
                s = null;
            }
            return new Use(s, exported || other.exported);
        }
    }

    /**
     * The entries of a local project (the root or a member). Members are required by other
     * local projects, so their edges are exported like a package's; the root's are not.
     */
    private static String localModule(IdeLayout layout, IdeModel.Local l) {
        String base = l.isRoot() ? "file://$MODULE_DIR$" : "file://$MODULE_DIR$/../../../" + l.subdir();
        Xml x = start(l.java()).open("content", "url", base);
        for (IdeLayout.Folder f : IdeLayout.folders(l)) {
            folder(x, base + "/" + f.path(), f);
        }
        x.empty("excludeFolder", "url", base + "/bin").empty("excludeFolder", "url", base + "/out");
        x.close("content");
        x.empty("orderEntry", "type", "inheritedJdk").empty("orderEntry", "type", "sourceFolder", "forTests", "false");

        boolean exports = !l.isRoot();
        Map<String, Use> modules = new TreeMap<>();
        for (String d : l.dependencies()) {
            String name = moduleOf(layout, d);
            if (name != null) {
                modules.merge(name, new Use(scope(l.kind(d)), exports && l.kind(d).exported()), Use::merge);
            }
        }
        for (String d : l.devDependencies()) {
            String name = moduleOf(layout, d);
            if (name != null) {
                modules.merge(name, new Use("TEST", false), Use::merge);
            }
        }
        Map<String, Use> libs = new TreeMap<>();
        for (IdeModel.Maven m : l.maven()) {
            Use use = m.test() ? new Use("TEST", false) : new Use(scope(m.kind()), exports && m.kind().exported());
            if (m.providedBy() != null) {
                String name = moduleOf(layout, m.providedBy());
                if (name != null) {
                    modules.merge(name, use, Use::merge);
                }
            } else if (layout.libraries.containsKey(m.coordinate())) {
                libs.merge(m.coordinate(), use, Use::merge);
            }
        }
        modules.forEach((name, use) -> module(x, name, use));
        libs.forEach((coordinate, use) -> library(x, layout.libraries.get(coordinate), use));
        return finish(x);
    }

    /** The module of a package or member path; {@code null} for a package without a tree, reported when the layout was built. */
    private static String moduleOf(IdeLayout layout, String path) {
        IdeModel.Local m = layout.model.member(path);
        if (m != null) {
            return m.name();
        }
        IdeLayout.Unit u = layout.unit(path);
        return u == null ? null : moduleName(u);
    }

    private static String packageModule(IdeLayout layout, IdeLayout.Unit u) {
        IdeModel.Pkg p = u.pkg();
        Xml x = start(p.java()).open("content", "url", Xml.fileUrl(p.directory()));
        for (IdeLayout.Folder f : u.folders()) {
            folder(x, Xml.fileUrl(p.directory().resolve(f.path())), f);
        }
        x.close("content");
        x.empty("orderEntry", "type", "inheritedJdk").empty("orderEntry", "type", "sourceFolder", "forTests", "false");
        Map<String, Use> modules = new TreeMap<>();
        for (String d : p.dependencies()) {
            String name = moduleOf(layout, d);
            if (name != null) {
                modules.merge(name, new Use(scope(p.kind(d)), p.kind(d).exported()), Use::merge);
            }
        }
        Map<String, Use> libs = new TreeMap<>();
        for (IdeModel.Maven m : p.maven()) {
            Use use = new Use(scope(m.kind()), m.kind().exported());
            if (m.providedBy() != null) {
                String name = moduleOf(layout, m.providedBy());
                if (name != null) {
                    modules.merge(name, use, Use::merge);
                }
            } else if (layout.libraries.containsKey(m.coordinate())) {
                libs.merge(m.coordinate(), use, Use::merge);
            }
        }
        modules.forEach((name, use) -> module(x, name, use));
        libs.forEach((coordinate, use) -> library(x, layout.libraries.get(coordinate), use));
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

    private static void module(Xml x, String name, Use use) {
        x.empty("orderEntry", "type", "module", "module-name", name, "exported", use.exported() ? "" : null, "scope", use.scope());
    }

    private static void library(Xml x, IdeLayout.Library lib, Use use) {
        x.empty("orderEntry", "type", "library", "exported", use.exported() ? "" : null, "scope", use.scope(),
                "name", libraryName(lib), "level", "project");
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
