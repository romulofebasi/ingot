package br.com.febasi.ingot.intellij.ui;

import br.com.febasi.ingot.intellij.IngotService;
import br.com.febasi.ingot.intellij.cli.LspQueries;
import br.com.febasi.ingot.intellij.cli.LspQueries.LockProblem;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.StatusText;
import com.intellij.util.ui.tree.TreeUtil;
import java.awt.BorderLayout;
import java.util.Map;
import java.util.stream.Collectors;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

/**
 * The Ingot tool window: the dependency graph from {@code ingot.model/1}, the lock state, and
 * the details of the selected package, with why its version was selected on request.
 */
public final class GraphPanel extends SimpleToolWindowPanel implements Disposable {
    private final Project project;
    private final Tree tree = new Tree(new DefaultTreeModel(new DefaultMutableTreeNode()));
    private final JBTextArea details = new JBTextArea();
    private final JBLabel status = new JBLabel();

    public GraphPanel(Project project) {
        super(true, true);
        this.project = project;
        tree.setRootVisible(true);
        tree.setCellRenderer(new Renderer());
        tree.getEmptyText().setText("No ingot.toml in the project directory");
        tree.addTreeSelectionListener(e -> showDetails());
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setBorder(JBUI.Borders.empty(6));
        status.setBorder(JBUI.Borders.empty(4, 6));
        status.setVisible(false);

        JBSplitter split = new JBSplitter(true, 0.7f);
        split.setFirstComponent(ScrollPaneFactory.createScrollPane(tree, true));
        split.setSecondComponent(ScrollPaneFactory.createScrollPane(details, true));
        JPanel content = new JPanel(new BorderLayout());
        content.add(status, BorderLayout.NORTH);
        content.add(split, BorderLayout.CENTER);
        setContent(content);
        setToolbar(toolbar());

        project.getMessageBus().connect(this).subscribe(IngotService.TOPIC, (IngotService.Listener) this::show);
        show(IngotService.getInstance(project).state());
    }

    private JComponent toolbar() {
        ActionManager am = ActionManager.getInstance();
        DefaultActionGroup group = new DefaultActionGroup();
        for (String id : new String[] {"Ingot.Refresh", "Ingot.Lock", "Ingot.CheckUpdates", "Ingot.AddDependency"}) {
            AnAction a = am.getAction(id);
            if (a != null) {
                group.add(a);
            }
        }
        group.addSeparator();
        group.add(new WhyAction());
        ActionToolbar toolbar = am.createActionToolbar("IngotToolWindow", group, true);
        toolbar.setTargetComponent(this);
        return toolbar.getComponent();
    }

    /** Shows {@code state}: the problem line, then the tree, keeping the expansion where it can. */
    void show(IngotService.State state) {
        if (state.busy() && state.model() == null) {
            status.setText("Reading the graph...");
            status.setIcon(com.intellij.ui.AnimatedIcon.Default.INSTANCE);
            status.setVisible(true);
            return;
        }
        boolean lockable = state.problems().stream().anyMatch(p -> LspQueries.LOCK_CODES.contains(p.code()));
        String problems = state.problems().stream().map(LockProblem::message).distinct().collect(Collectors.joining("\n"));
        String line = lockable ? "ingot.lock does not match ingot.toml"
                : !state.problems().isEmpty() ? "A locked tag moved at its git host"
                : state.error() != null ? "The graph could not be read" : null;
        status.setVisible(line != null);
        if (line != null) {
            status.setText(line);
            status.setToolTipText(PlainText.of(state.error() != null ? state.error() : problems));
            status.setIcon(state.error() != null && state.problems().isEmpty() ? AllIcons.General.Error : AllIcons.General.Warning);
        }
        if (state.model() == null) {
            tree.setModel(new DefaultTreeModel(null));
            StatusText empty = tree.getEmptyText();
            if (lockable) {
                empty.setText("ingot.lock does not match ingot.toml");
                empty.appendSecondaryText("Run ingot lock", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES,
                        e -> IngotService.getInstance(project).runLock(null));
            } else if (state.error() != null) {
                empty.setText("The graph could not be read");
            } else {
                empty.setText("No ingot.toml in the project directory");
            }
            details.setText(state.error() != null ? state.error() : problems);
            return;
        }
        DefaultMutableTreeNode root = GraphTree.build(state.model(), state.outdated());
        tree.setModel(new DefaultTreeModel(root));
        TreeUtil.expand(tree, 2);
        details.setText(problems);
    }

    private GraphTree.Node selected() {
        TreePath path = tree.getSelectionPath();
        if (path != null && path.getLastPathComponent() instanceof DefaultMutableTreeNode n && n.getUserObject() instanceof GraphTree.Node node) {
            return node;
        }
        return null;
    }

    private void showDetails() {
        GraphTree.Node node = selected();
        if (node == null) {
            details.setText("");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : GraphTree.details(node)) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        details.setText(sb.toString());
        details.setCaretPosition(0);
    }

    @Override
    public void dispose() {
        // The message bus connection is disposed with this panel.
    }

    /** Runs {@code ingot why} for the selected package and appends the chain to the details. */
    private final class WhyAction extends DumbAwareAction {
        WhyAction() {
            super("Why This Version?", "Show the requirement chain that selected this version (ingot why, offline)", AllIcons.Actions.Help);
        }

        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(AnActionEvent e) {
            GraphTree.Node node = selected();
            e.getPresentation().setEnabled(node != null && (node.kind() == GraphTree.Kind.GIT || node.kind() == GraphTree.Kind.MAVEN));
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            GraphTree.Node node = selected();
            if (node == null) {
                return;
            }
            GraphTree.Node asked = node;
            IngotService.getInstance(project).explain(node.path(), text -> {
                if (selected() == asked) {
                    details.setText(details.getText() + "\n" + text);
                }
            });
        }
    }

    private static final class Renderer extends ColoredTreeCellRenderer {
        private static final SimpleTextAttributes WARNING = new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, JBColor.ORANGE);

        @Override
        public void customizeCellRenderer(JTree tree, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
            if (!(value instanceof DefaultMutableTreeNode n) || !(n.getUserObject() instanceof GraphTree.Node node)) {
                return;
            }
            switch (node.kind()) {
                case ROOT, MEMBER -> setIcon(AllIcons.Nodes.Module);
                case GIT -> setIcon(AllIcons.Nodes.PpLib);
                case MAVEN -> setIcon(AllIcons.Nodes.PpJar);
                case SECTION -> setIcon(AllIcons.Nodes.Folder);
                case MISSING -> setIcon(AllIcons.General.Warning);
            }
            append(node.path(), node.kind() == GraphTree.Kind.ROOT ? SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
            if (node.version() != null) {
                append("  " + node.version(), SimpleTextAttributes.REGULAR_ATTRIBUTES);
            }
            if (node.pkg() != null) {
                append("  " + node.pkg().shortCommit(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
            if (node.kind() == GraphTree.Kind.MAVEN && node.maven().providedBy() == null) {
                append("  maven", SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES);
            }
            if (node.edge() != null) {
                append("  " + node.edge(), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES);
            }
            if (node.note() != null) {
                boolean attention = node.note().contains("available") || node.note().contains("moved") || node.note().contains("deleted")
                        || node.note().contains("new major") || node.note().contains("not read");
                append("  " + node.note(), attention ? WARNING : SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
        }
    }
}
