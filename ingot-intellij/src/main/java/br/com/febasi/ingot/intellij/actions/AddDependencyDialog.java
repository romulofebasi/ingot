package br.com.febasi.ingot.intellij.actions;

import br.com.febasi.ingot.intellij.IngotException;
import br.com.febasi.ingot.intellij.IngotService;
import br.com.febasi.ingot.intellij.cli.LspQueries.Tag;
import br.com.febasi.ingot.intellij.cli.ManifestEdit;
import br.com.febasi.ingot.intellij.ui.PlainText;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import java.awt.BorderLayout;

/**
 * Asks for a package path, lists its version tags through {@code ingot lsp} (the git host is
 * read only when the user presses the button) and lets the user pick one. A version can also be
 * typed when the host cannot be read.
 */
final class AddDependencyDialog extends DialogWrapper {
    private final Project project;
    private final Path root;
    private final JBTextField path = new JBTextField();
    private final DefaultComboBoxModel<String> versions = new DefaultComboBoxModel<>();
    private final ComboBox<String> version = new ComboBox<>(versions);
    private final Map<String, String> detail = new HashMap<>();
    private final JBLabel note = new JBLabel(" ");

    AddDependencyDialog(Project project, Path root) {
        super(project, true);
        this.project = project;
        this.root = root;
        setTitle("Add Dependency from Git");
        setOKButtonText("Add and Lock");
        path.getEmptyText().setText("github.com/acme/money-java");
        version.setEditable(true);
        version.setRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(JList<? extends String> list, String value, int index, boolean selected, boolean hasFocus) {
                if (value != null) {
                    append(value);
                    append("  " + detail.getOrDefault(value, ""), SimpleTextAttributes.GRAYED_ATTRIBUTES);
                }
            }
        });
        note.setComponentStyle(UIUtil.ComponentStyle.SMALL);
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        JButton list = new JButton("List Tags");
        list.addActionListener(e -> listTags());
        JPanel pathRow = new JPanel(new BorderLayout(6, 0));
        pathRow.add(path, BorderLayout.CENTER);
        pathRow.add(list, BorderLayout.EAST);
        return FormBuilder.createFormBuilder()
                .addLabeledComponent("Package path:", pathRow)
                .addLabeledComponent("Version:", version)
                .addComponentToRightColumn(note)
                .getPanel();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return path;
    }

    private void listTags() {
        String p = path.getText().trim();
        String problem = ManifestEdit.pathProblem(p);
        if (problem != null) {
            note.setText(PlainText.of(problem));
            return;
        }
        try {
            List<Tag> tags = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                    () -> IngotService.getInstance(project).tags(root, p, ProgressManager.getInstance().getProgressIndicator()),
                    "Listing the tags of " + p, true, project);
            versions.removeAllElements();
            detail.clear();
            for (Tag t : tags) {
                detail.put(t.version(), t.detail());
                versions.addElement(t.version());
            }
            if (tags.isEmpty()) {
                note.setText("No version tags found (vMAJOR.MINOR.PATCH). Check the path, or type a version.");
            } else {
                version.setSelectedIndex(0);
                note.setText(tags.size() + " versions, newest first, read from the git host now.");
            }
        } catch (IngotException e) {
            note.setText(PlainText.of(e.getMessage()));
        } catch (ProcessCanceledException e) {
            // The user cancelled the listing: the dialog stays as it was.
        }
    }

    String packagePath() {
        return path.getText().trim();
    }

    String selectedVersion() {
        Object v = version.getEditor().getItem();
        return v == null ? "" : v.toString().trim();
    }

    @Override
    protected ValidationInfo doValidate() {
        String problem = ManifestEdit.pathProblem(packagePath());
        if (problem != null) {
            return new ValidationInfo(problem, path);
        }
        if (!ManifestEdit.isVersion(selectedVersion())) {
            return new ValidationInfo("Pick a listed version or type one such as 1.4.0", version);
        }
        return null;
    }
}
