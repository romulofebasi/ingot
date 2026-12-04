package br.com.febasi.ingot.intellij.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import br.com.febasi.ingot.intellij.cli.Fixtures;
import br.com.febasi.ingot.intellij.cli.IngotModel;
import br.com.febasi.ingot.intellij.cli.OutdatedReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.tree.DefaultMutableTreeNode;
import org.junit.Test;

public class GraphTreeTest {
    private static GraphTree.Node node(DefaultMutableTreeNode n) {
        return (GraphTree.Node) n.getUserObject();
    }

    private static DefaultMutableTreeNode child(DefaultMutableTreeNode parent, String path) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            DefaultMutableTreeNode c = (DefaultMutableTreeNode) parent.getChildAt(i);
            if (node(c).path().equals(path)) {
                return c;
            }
        }
        throw new AssertionError("no child " + path + " under " + node(parent).path());
    }

    /** Each row as indentation, path, version, edge and note, as a person reads the tree. */
    private static List<String> rows(DefaultMutableTreeNode n, int depth, List<String> out) {
        GraphTree.Node v = node(n);
        out.add("  ".repeat(depth) + v + (v.edge() == null ? "" : " [" + v.edge() + "]") + (v.note() == null ? "" : " (" + v.note() + ")"));
        for (int i = 0; i < n.getChildCount(); i++) {
            rows((DefaultMutableTreeNode) n.getChildAt(i), depth + 1, out);
        }
        return out;
    }

    @Test
    public void showsRequirementsFromTheRootThenEveryPackageOnce() {
        DefaultMutableTreeNode root = GraphTree.build(IngotModel.parse(Fixtures.read("model.json")), null);
        assertEquals(List.of(
                "billing (root)",
                "  github.com/acme/money-java 1.4.2",
                "    github.com/acme/decimal-java 0.9.0",
                "    github.com/acme/servlet-api 4.0.0 [compile-only]",
                "    maven:org.slf4j:slf4j-simple 2.0.16 [runtime-only]",
                "  github.com/acme/mono/lib 1.2.0",
                "    github.com/acme/decimal-java 0.9.0 (shown above)",
                "  github.com/acme/test-kit 3.1.0 [dev]",
                "  maven:com.fasterxml.jackson.core:jackson-databind 2.18.2",
                "  maven:com.acme:money 1.2.0 (provided by github.com/acme/money-java)",
                "  billing-api (workspace member github.com/acme/billing/api)",
                "    github.com/acme/money-java 1.4.2 (shown above)",
                "  All git packages (5)",
                "    github.com/acme/decimal-java 0.9.0",
                "    github.com/acme/mono/lib 1.2.0",
                "    github.com/acme/money-java 1.4.2",
                "    github.com/acme/servlet-api 4.0.0",
                "    github.com/acme/test-kit 3.1.0"), rows(root, 0, new ArrayList<>()));
    }

    @Test
    public void marksUpdatesAndMovedTagsFromOutdated() {
        DefaultMutableTreeNode root = GraphTree.build(IngotModel.parse(Fixtures.read("model.json")),
                OutdatedReport.parse(Fixtures.read("outdated.json")));
        DefaultMutableTreeNode money = child(root, "github.com/acme/money-java");
        assertEquals("1.5.0 available, new major 2.0.0", node(money).note());
        assertEquals("tag v0.9.0 moved at the host", node(child(money, "github.com/acme/decimal-java")).note());
    }

    @Test
    public void detailsNameTheSourceVersionAndCommit() {
        DefaultMutableTreeNode root = GraphTree.build(IngotModel.parse(Fixtures.read("model.json")), null);
        DefaultMutableTreeNode money = child(root, "github.com/acme/money-java");
        List<Map.Entry<String, String>> git = GraphTree.details(node(money));
        assertTrue(git.toString(), git.contains(Map.entry("Source", "git")));
        assertTrue(git.toString(), git.contains(Map.entry("Commit", "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a")));
        assertTrue(git.toString(), git.contains(Map.entry("Provides", "maven:com.acme:money")));
        List<Map.Entry<String, String>> maven = GraphTree.details(node(child(root, "maven:com.acme:money")));
        assertTrue(maven.toString(), maven.contains(Map.entry("Source", "replaced by github.com/acme/money-java")));
    }
}
