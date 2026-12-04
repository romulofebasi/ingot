package br.com.febasi.ingot.intellij.actions;

import br.com.febasi.ingot.intellij.IngotException;
import br.com.febasi.ingot.intellij.IngotService;
import br.com.febasi.ingot.intellij.ui.PlainText;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Tools, Ingot, Add Dependency from Git: pick a package and one of its version tags, write it to
 * {@code [dependencies]} of {@code ingot.toml}, then run {@code ingot lock}.
 */
public final class AddDependencyAction extends IngotAction {
    @Override
    public void actionPerformed(AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) {
            return;
        }
        IngotService service = IngotService.getInstance(project);
        Optional<Path> root = service.root();
        if (root.isEmpty()) {
            return;
        }
        try {
            project.getService(br.com.febasi.ingot.intellij.IngotCli.class).requireTrusted();
        } catch (IngotException ex) {
            Messages.showWarningDialog(project, ex.getMessage(), "Add Dependency from Git");
            return;
        }
        AddDependencyDialog dialog = new AddDependencyDialog(project, root.get());
        if (!dialog.showAndGet()) {
            return;
        }
        VirtualFile manifest = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.get().resolve(IngotService.MANIFEST));
        if (manifest == null) {
            return;
        }
        try {
            ManifestWriter.addDependency(project, manifest, dialog.packagePath(), dialog.selectedVersion());
        } catch (IllegalArgumentException ex) {
            Messages.showErrorDialog(project, PlainText.of(ex.getMessage()), "Add Dependency from Git");
            return;
        }
        service.runLock(null);
    }
}
