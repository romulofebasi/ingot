package br.com.febasi.ingot.intellij.actions;

import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

/** The edit "Add Dependency from Git" makes to ingot.toml, through the IDE's document. */
public class AddDependencyTest extends BasePlatformTestCase {
    private static final String MANIFEST = "[package]\nname = \"billing\"\n\n[dependencies]\n\"github.com/acme/decimal-java\" = \"0.9.0\"\n";

    public void testWritesTheDependencyAndSavesTheFile() throws Exception {
        VirtualFile file = myFixture.addFileToProject("ingot.toml", MANIFEST).getVirtualFile();
        ManifestWriter.addDependency(getProject(), file, "github.com/acme/money-java", "1.4.2");

        Document document = FileDocumentManager.getInstance().getDocument(file);
        String expected = MANIFEST + "\"github.com/acme/money-java\" = \"1.4.2\"\n";
        assertEquals(expected, document.getText());
        assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
        assertEquals(expected, new String(file.contentsToByteArray(), file.getCharset()));
    }

    public void testTheEditCanBeUndoneInTheEditor() {
        VirtualFile file = myFixture.addFileToProject("ingot.toml", MANIFEST).getVirtualFile();
        myFixture.openFileInEditor(file);
        ManifestWriter.addDependency(getProject(), file, "github.com/acme/money-java", "1.4.2");
        UndoManager.getInstance(getProject()).undo(FileEditorManager.getInstance(getProject()).getSelectedEditor(file));
        assertEquals(MANIFEST, FileDocumentManager.getInstance().getDocument(file).getText());
    }

    public void testRefusesADeclaredDependencyAndLeavesTheFileAlone() {
        VirtualFile file = myFixture.addFileToProject("ingot.toml", MANIFEST).getVirtualFile();
        assertThrows(IllegalArgumentException.class,
                () -> ManifestWriter.addDependency(getProject(), file, "github.com/acme/decimal-java", "1.0.0"));
        assertThrows(IllegalArgumentException.class,
                () -> ManifestWriter.addDependency(getProject(), file, "github.com/acme/x\" = \"1\"\n[evil]", "1.0.0"));
        assertEquals(MANIFEST, FileDocumentManager.getInstance().getDocument(file).getText());
    }
}
