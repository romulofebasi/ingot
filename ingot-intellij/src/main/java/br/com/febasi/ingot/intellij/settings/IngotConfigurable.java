package br.com.febasi.ingot.intellij.settings;

import br.com.febasi.ingot.intellij.IngotCli;
import br.com.febasi.ingot.intellij.ui.PlainText;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.Configurable;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import java.nio.file.Path;
import java.util.Optional;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

/** Settings, Tools, Ingot: the executable and the command timeout. */
public final class IngotConfigurable implements Configurable {
    private JBTextField executable;
    private JSpinner timeout;

    @Override
    public String getDisplayName() {
        return "Ingot";
    }

    @Override
    public JComponent createComponent() {
        executable = new JBTextField();
        executable.getEmptyText().setText("Search PATH, $INGOT_INSTALL_DIR, ~/.local/bin and Homebrew");
        timeout = new JSpinner(new SpinnerNumberModel(IngotSettings.DEFAULT_TIMEOUT_SECONDS, 5, 3600, 5));
        JBLabel detected = new JBLabel("Searching for ingot...");
        detected.setComponentStyle(com.intellij.util.ui.UIUtil.ComponentStyle.SMALL);
        // The search reads the login shell's PATH and the file system: never on the event dispatch thread.
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            Optional<Path> found = IngotCli.locate("");
            String text = found.map(p -> "Found: " + p).orElse("No ingot executable found; install it or set the path");
            ApplicationManager.getApplication().invokeLater(() -> detected.setText(PlainText.of(text)), ModalityState.any());
        });
        JPanel panel = FormBuilder.createFormBuilder()
                .addLabeledComponent("Path to ingot:", executable)
                .addComponentToRightColumn(detected)
                .addLabeledComponent("Command timeout (seconds):", timeout)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        reset();
        return panel;
    }

    @Override
    public boolean isModified() {
        IngotSettings s = IngotSettings.getInstance();
        return !executable.getText().trim().equals(s.executable()) || (Integer) timeout.getValue() != s.timeoutSeconds();
    }

    @Override
    public void apply() {
        IngotSettings s = IngotSettings.getInstance();
        s.setExecutable(executable.getText());
        s.setTimeoutSeconds((Integer) timeout.getValue());
    }

    @Override
    public void reset() {
        IngotSettings s = IngotSettings.getInstance();
        executable.setText(s.executable());
        timeout.setValue(s.timeoutSeconds());
    }

    @Override
    public void disposeUIResources() {
        executable = null;
        timeout = null;
    }
}
