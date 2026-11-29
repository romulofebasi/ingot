package br.com.febasi.ingot.cli.ide;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * The Eclipse JDT project files that jdt.ls reads (VS Code Java, Neovim with nvim-jdtls, Zed,
 * Helix) and Eclipse imports. The root is one Java project; every git package contributes
 * linked source folders that point at its read-only tree in the Ingot cache, so navigation and
 * debugging land in the locked sources. Only the tests see packages that only the tests reach.
 */
final class EclipseFiles {
    static final String PROJECT = ".project";
    static final String CLASSPATH = ".classpath";
    static final String PREFS = ".settings/org.eclipse.jdt.core.prefs";

    private EclipseFiles() {}

    /** File contents by path relative to the root. */
    static Map<String, String> render(IdeLayout layout, Consumer<String> warnings) {
        if (layout.model.root().module() != null && !layout.units.isEmpty()) {
            warnings.accept("the Eclipse files put git packages on the source path of the root project, so a module-info.java in"
                    + " the root cannot require them; IntelliJ, which gets a module per package, and the Gradle bridge can");
        }
        Map<String, String> files = new TreeMap<>();
        files.put(PROJECT, project(layout));
        files.put(CLASSPATH, classpath(layout));
        files.put(PREFS, prefs(layout.model.root().java()));
        return files;
    }

    /** The name of a linked folder: {@code ingot-<id>-java} or {@code ingot-<id>-resources}. */
    static String linkName(IdeLayout.Unit u, IdeLayout.Folder f) {
        return "ingot-" + u.id() + (f.resources() ? "-resources" : "-java");
    }

    private static String project(IdeLayout layout) {
        Xml x = new Xml("\t").open("projectDescription")
                .text("name", layout.model.root().name())
                .text("comment", "")
                .empty("projects")
                .open("buildSpec").open("buildCommand").text("name", "org.eclipse.jdt.core.javabuilder").empty("arguments")
                .close("buildCommand").close("buildSpec")
                .open("natures").text("nature", "org.eclipse.jdt.core.javanature").close("natures");
        if (!layout.units.isEmpty()) {
            x.open("linkedResources");
            for (IdeLayout.Unit u : layout.units) {
                for (IdeLayout.Folder f : u.folders()) {
                    x.open("link").text("name", linkName(u, f)).text("type", "2")
                            .text("location", Xml.slashes(u.pkg().directory().resolve(f.path()))).close("link");
                }
            }
            x.close("linkedResources");
        }
        return x.close("projectDescription").toString();
    }

    private static String classpath(IdeLayout layout) {
        Xml x = new Xml("\t").open("classpath");
        for (IdeLayout.Folder f : layout.rootFolders) {
            source(x, f.path(), f.test(), false, null);
        }
        for (IdeLayout.Unit u : layout.units) {
            for (IdeLayout.Folder f : u.folders()) {
                // A package's own module descriptor would be a second one in this project.
                source(x, linkName(u, f), u.test(), true, f.resources() ? null : "module-info.java");
            }
        }
        x.empty("classpathentry", "kind", "con", "path",
                "org.eclipse.jdt.launching.JRE_CONTAINER/org.eclipse.jdt.internal.debug.ui.launcher.StandardVMType/JavaSE-"
                        + layout.model.root().java() + "/");
        for (IdeLayout.Library lib : layout.libraries.values()) {
            String jar = Xml.slashes(lib.jar());
            String sources = lib.sources() == null ? null : Xml.slashes(lib.sources());
            if (lib.test()) {
                x.open("classpathentry", "kind", "lib", "path", jar, "sourcepath", sources)
                        .open("attributes").empty("attribute", "name", "test", "value", "true").close("attributes")
                        .close("classpathentry");
            } else {
                x.empty("classpathentry", "kind", "lib", "path", jar, "sourcepath", sources);
            }
        }
        x.empty("classpathentry", "kind", "output", "path", "bin/default");
        return x.close("classpath").toString();
    }

    private static void source(Xml x, String path, boolean test, boolean dependency, String excluding) {
        String[] entry = {"kind", "src", "output", test ? "bin/test" : "bin/main", "path", path, "excluding", excluding};
        if (!test && !dependency) {
            x.empty("classpathentry", entry);
            return;
        }
        x.open("classpathentry", entry).open("attributes");
        if (test) {
            x.empty("attribute", "name", "test", "value", "true");
        }
        if (dependency) {
            x.empty("attribute", "name", "ignore_optional_problems", "value", "true");
        }
        x.close("attributes").close("classpathentry");
    }

    private static String prefs(String java) {
        return "# " + Xml.HEADER + "\n"
                + "eclipse.preferences.version=1\n"
                + "org.eclipse.jdt.core.compiler.codegen.targetPlatform=" + java + "\n"
                + "org.eclipse.jdt.core.compiler.compliance=" + java + "\n"
                + "org.eclipse.jdt.core.compiler.release=enabled\n"
                + "org.eclipse.jdt.core.compiler.source=" + java + "\n";
    }
}
