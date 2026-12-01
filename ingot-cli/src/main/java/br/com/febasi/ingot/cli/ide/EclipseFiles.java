package br.com.febasi.ingot.cli.ide;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * The Eclipse JDT project files that jdt.ls reads (VS Code Java, Neovim with nvim-jdtls, Zed,
 * Helix) and Eclipse imports. The root and every workspace member are Java projects of their
 * own, in their own directories; a member another project requires is a project dependency.
 * Every git package a project compiles contributes linked source folders that point at its
 * read-only tree in the Ingot cache, so navigation and debugging land in the locked sources.
 * Only the tests see packages that only the tests reach.
 *
 * <p>JDT has no compile-only or runtime-only scope: a compile-only or optional dependency is on
 * the class path like a compile one, and a runtime-only one is left out, since nothing compiles
 * against it (docs/ide-integration.md).
 */
final class EclipseFiles {
    static final String PROJECT = ".project";
    static final String CLASSPATH = ".classpath";
    static final String PREFS = ".settings/org.eclipse.jdt.core.prefs";

    private EclipseFiles() {}

    /** The lines that keep the files of {@code l} out of git, relative to the root. */
    static List<String> ignored(IdeModel.Local l) {
        String at = l.isRoot() ? "/" : "/" + l.subdir() + "/";
        return List.of(at + PROJECT, at + CLASSPATH, at + ".settings/", at + "bin/");
    }

    /** File contents by path relative to the root. */
    static Map<String, String> render(IdeLayout layout, Consumer<String> warnings) {
        Map<String, String> files = new TreeMap<>();
        for (IdeModel.Local l : layout.model.locals()) {
            List<IdeLayout.Unit> linked = new ArrayList<>();
            Set<String> main = layout.compiled(l, false);
            Set<String> test = layout.compiled(l, true);
            for (IdeLayout.Unit u : layout.units) {
                if (main.contains(u.pkg().path()) || test.contains(u.pkg().path())) {
                    linked.add(u);
                }
            }
            if (l.module() != null && !linked.isEmpty()) {
                warnings.accept("the Eclipse files put git packages on the source path of " + l.name() + ", so its module-info.java"
                        + " cannot require them; IntelliJ, which gets a module per package, and the Gradle bridge can");
            }
            String at = l.isRoot() ? "" : l.subdir() + "/";
            files.put(at + PROJECT, project(layout, l, linked));
            files.put(at + CLASSPATH, classpath(layout, l, linked, main));
            files.put(at + PREFS, prefs(l.java()));
        }
        return files;
    }

    /** The name of a linked folder: {@code ingot-<id>-java} or {@code ingot-<id>-resources}. */
    static String linkName(IdeLayout.Unit u, IdeLayout.Folder f) {
        return "ingot-" + u.id() + (f.resources() ? "-resources" : "-java");
    }

    /**
     * The members {@code l} requires, by name, with {@code true} for those only its tests use.
     * A runtime-only edge to a member is left out, as for packages.
     */
    private static Map<String, Boolean> requiredMembers(IdeLayout layout, IdeModel.Local l) {
        Map<String, Boolean> out = new TreeMap<>();
        for (String d : l.dependencies()) {
            IdeModel.Local m = layout.model.member(d);
            if (m != null && l.kind(d).compiles()) {
                out.put(m.name(), false);
            }
        }
        for (String d : l.devDependencies()) {
            IdeModel.Local m = layout.model.member(d);
            if (m != null) {
                out.putIfAbsent(m.name(), true);
            }
        }
        return out;
    }

    private static String project(IdeLayout layout, IdeModel.Local l, List<IdeLayout.Unit> linked) {
        Xml x = new Xml("\t").open("projectDescription")
                .text("name", l.name())
                .text("comment", "");
        Map<String, Boolean> members = requiredMembers(layout, l);
        if (members.isEmpty()) {
            x.empty("projects");
        } else {
            x.open("projects");
            members.keySet().forEach(name -> x.text("project", name));
            x.close("projects");
        }
        x.open("buildSpec").open("buildCommand").text("name", "org.eclipse.jdt.core.javabuilder").empty("arguments")
                .close("buildCommand").close("buildSpec")
                .open("natures").text("nature", "org.eclipse.jdt.core.javanature").close("natures");
        if (!linked.isEmpty()) {
            x.open("linkedResources");
            for (IdeLayout.Unit u : linked) {
                for (IdeLayout.Folder f : u.folders()) {
                    x.open("link").text("name", linkName(u, f)).text("type", "2")
                            .text("location", Xml.slashes(u.pkg().directory().resolve(f.path()))).close("link");
                }
            }
            x.close("linkedResources");
        }
        return x.close("projectDescription").toString();
    }

    private static String classpath(IdeLayout layout, IdeModel.Local l, List<IdeLayout.Unit> linked, Set<String> main) {
        Xml x = new Xml("\t").open("classpath");
        for (IdeLayout.Folder f : IdeLayout.folders(l)) {
            source(x, f.path(), f.test(), false, null);
        }
        for (IdeLayout.Unit u : linked) {
            for (IdeLayout.Folder f : u.folders()) {
                // A package's own module descriptor would be a second one in this project.
                source(x, linkName(u, f), !main.contains(u.pkg().path()), true, f.resources() ? null : "module-info.java");
            }
        }
        requiredMembers(layout, l).forEach((name, test) -> {
            String[] entry = {"kind", "src", "path", "/" + name, "combineaccessrules", "false"};
            if (test) {
                x.open("classpathentry", entry).open("attributes").empty("attribute", "name", "test", "value", "true")
                        .close("attributes").close("classpathentry");
            } else {
                x.empty("classpathentry", entry);
            }
        });
        x.empty("classpathentry", "kind", "con", "path",
                "org.eclipse.jdt.launching.JRE_CONTAINER/org.eclipse.jdt.internal.debug.ui.launcher.StandardVMType/JavaSE-"
                        + l.java() + "/");
        layout.compiledLibraries(l).forEach((coordinate, test) -> {
            IdeLayout.Library lib = layout.libraries.get(coordinate);
            String jar = Xml.slashes(lib.jar());
            String sources = lib.sources() == null ? null : Xml.slashes(lib.sources());
            if (test) {
                x.open("classpathentry", "kind", "lib", "path", jar, "sourcepath", sources)
                        .open("attributes").empty("attribute", "name", "test", "value", "true").close("attributes")
                        .close("classpathentry");
            } else {
                x.empty("classpathentry", "kind", "lib", "path", jar, "sourcepath", sources);
            }
        });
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
