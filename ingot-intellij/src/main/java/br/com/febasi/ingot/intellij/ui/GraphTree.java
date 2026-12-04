package br.com.febasi.ingot.intellij.ui;

import br.com.febasi.ingot.intellij.cli.IngotModel;
import br.com.febasi.ingot.intellij.cli.IngotModel.GitPackage;
import br.com.febasi.ingot.intellij.cli.IngotModel.Local;
import br.com.febasi.ingot.intellij.cli.IngotModel.Maven;
import br.com.febasi.ingot.intellij.cli.OutdatedReport;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.swing.tree.DefaultMutableTreeNode;

/**
 * The tree the tool window shows, built from {@code ingot.model/1} alone: the root and each
 * workspace member with what they require, each git package with what it requires in turn,
 * then every package of the build list once. A package that appears again under another
 * requirer is not expanded twice. Nothing here resolves: versions and commits are the model's.
 */
public final class GraphTree {
    private GraphTree() {}

    public enum Kind { ROOT, MEMBER, GIT, MAVEN, SECTION, MISSING }

    /**
     * What one row shows.
     *
     * @param kind what the row is
     * @param path the package path, Maven coordinate, or project name
     * @param version the selected version, or {@code null}
     * @param edge how the parent requires it: {@code compile-only}, {@code runtime-only}, {@code optional}, {@code dev}, or {@code null}
     * @param pkg the git package, for {@link Kind#GIT}
     * @param maven the Maven entry, for {@link Kind#MAVEN}
     * @param note a remark: newer releases, a moved tag, a repetition
     */
    public record Node(Kind kind, String path, String version, String edge, GitPackage pkg, Maven maven, String note) {
        @Override
        public String toString() {
            return version == null ? path : path + " " + version;
        }
    }

    public static DefaultMutableTreeNode build(IngotModel model, OutdatedReport outdated) {
        String rootName = model.root().name() == null ? "root" : model.root().name();
        DefaultMutableTreeNode root = new DefaultMutableTreeNode(new Node(Kind.ROOT, rootName, null, null, null, null, "root"));
        Set<String> expanded = new HashSet<>();
        addRequirements(root, model, model.root(), outdated, expanded);
        for (Local member : model.members()) {
            DefaultMutableTreeNode m = new DefaultMutableTreeNode(new Node(Kind.MEMBER, member.name() == null ? member.path() : member.name(),
                    null, null, null, null, "workspace member " + member.path()));
            addRequirements(m, model, member, outdated, expanded);
            root.add(m);
        }
        DefaultMutableTreeNode all = new DefaultMutableTreeNode(new Node(Kind.SECTION, "All git packages (" + model.packages().size() + ")",
                null, null, null, null, null));
        for (GitPackage p : model.packages()) {
            all.add(new DefaultMutableTreeNode(git(p, null, outdated, null)));
        }
        root.add(all);
        return root;
    }

    private static void addRequirements(DefaultMutableTreeNode parent, IngotModel model, Local local, OutdatedReport outdated, Set<String> expanded) {
        for (String path : local.dependencies()) {
            parent.add(requirement(model, path, local.dependencyKinds().get(path), outdated, expanded));
        }
        for (String path : local.devDependencies()) {
            parent.add(requirement(model, path, "dev", outdated, expanded));
        }
        for (Maven m : local.maven()) {
            parent.add(new DefaultMutableTreeNode(maven(m)));
        }
    }

    private static DefaultMutableTreeNode requirement(IngotModel model, String path, String edge, OutdatedReport outdated, Set<String> expanded) {
        Optional<GitPackage> pkg = model.find(path);
        if (pkg.isEmpty()) {
            Optional<Local> member = model.member(path);
            String note = member.isPresent() ? "workspace member" : "not in the build list";
            Kind kind = member.isPresent() ? Kind.MEMBER : Kind.MISSING;
            return new DefaultMutableTreeNode(new Node(kind, path, null, edge, null, null, note));
        }
        GitPackage p = pkg.get();
        boolean first = expanded.add(p.path());
        DefaultMutableTreeNode node = new DefaultMutableTreeNode(git(p, edge, outdated, first ? null : "shown above"));
        if (first) {
            for (String dep : p.dependencies()) {
                node.add(requirement(model, dep, p.dependencyKinds().get(dep), outdated, expanded));
            }
            for (Maven m : p.maven()) {
                node.add(new DefaultMutableTreeNode(maven(m)));
            }
        }
        return node;
    }

    private static Node git(GitPackage p, String edge, OutdatedReport outdated, String note) {
        String fresh = outdated == null ? null : outdated.find(p.path()).filter(OutdatedReport.Entry::notable)
                .map(OutdatedReport.Entry::summary).orElse(null);
        String combined = fresh == null ? note : note == null ? fresh : note + "; " + fresh;
        return new Node(Kind.GIT, p.path(), p.version(), edge, p, null, combined);
    }

    private static Node maven(Maven m) {
        String edge = m.kind() != null ? m.kind() : m.optional() ? "optional" : "test".equals(m.scope()) ? "dev" : null;
        String note = m.providedBy() == null ? null : "provided by " + m.providedBy();
        return new Node(Kind.MAVEN, "maven:" + m.coordinate(), m.version(), edge, null, m, note);
    }

    /** The details of {@code node}, as label and value pairs, for the pane under the tree. */
    public static List<Map.Entry<String, String>> details(Node node) {
        java.util.ArrayList<Map.Entry<String, String>> out = new java.util.ArrayList<>();
        switch (node.kind()) {
            case GIT -> {
                GitPackage p = node.pkg();
                out.add(Map.entry("Package", p.path()));
                out.add(Map.entry("Source", "git"));
                out.add(Map.entry("Version", String.valueOf(p.version())));
                out.add(Map.entry("Tag", String.valueOf(p.tag())));
                out.add(Map.entry("Commit", String.valueOf(p.commit())));
                out.add(Map.entry("Repository", String.valueOf(p.source())));
                if (p.subdir() != null) {
                    out.add(Map.entry("Subdirectory", p.subdir()));
                }
                if (!p.provides().isEmpty()) {
                    out.add(Map.entry("Provides", String.join(", ", p.provides())));
                }
            }
            case MAVEN -> {
                Maven m = node.maven();
                out.add(Map.entry("Artifact", m.coordinate()));
                out.add(Map.entry("Source", m.providedBy() == null ? "Maven (resolved by Gradle or Maven)" : "replaced by " + m.providedBy()));
                out.add(Map.entry("Version", String.valueOf(m.version())));
                out.add(Map.entry("Scope", String.valueOf(m.scope())));
            }
            default -> out.add(Map.entry("Name", node.path()));
        }
        if (node.edge() != null) {
            out.add(Map.entry("Required as", node.edge()));
        }
        if (node.note() != null) {
            out.add(Map.entry("Note", node.note()));
        }
        return out;
    }
}
