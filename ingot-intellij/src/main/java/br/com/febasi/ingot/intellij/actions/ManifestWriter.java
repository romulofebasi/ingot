package br.com.febasi.ingot.intellij.actions;

import br.com.febasi.ingot.intellij.cli.ManifestEdit;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;

/** Writes a dependency into {@code ingot.toml} through its document, so the edit is undoable and open editors follow it. */
public final class ManifestWriter {
    private ManifestWriter() {}

    /**
     * Adds {@code "path" = "version"} to {@code [dependencies]} of {@code manifest} and saves it.
     * Call on the event dispatch thread.
     *
     * @throws IllegalArgumentException when the path or version is not valid, or the manifest already declares the path
     */
    public static void addDependency(Project project, VirtualFile manifest, String path, String version) {
        Document document = FileDocumentManager.getInstance().getDocument(manifest);
        if (document == null) {
            throw new IllegalArgumentException("Cannot open " + manifest.getPath() + " as text");
        }
        String updated = ManifestEdit.addDependency(document.getText(), path, version);
        WriteCommandAction.writeCommandAction(project).withName("Add Ingot Dependency").run(() -> document.setText(updated));
        FileDocumentManager.getInstance().saveDocument(document);
    }
}
