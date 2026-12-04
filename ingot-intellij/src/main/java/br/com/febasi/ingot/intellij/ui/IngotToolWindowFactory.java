package br.com.febasi.ingot.intellij.ui;

import br.com.febasi.ingot.intellij.IngotService;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;

/** Creates the Ingot tool window and reads the graph once it opens. */
public final class IngotToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(Project project, ToolWindow toolWindow) {
        GraphPanel panel = new GraphPanel(project);
        Content content = ContentFactory.getInstance().createContent(panel, "Graph", false);
        Disposer.register(content, panel);
        toolWindow.getContentManager().addContent(content);
        IngotService.getInstance(project).refresh();
    }
}
