package br.com.febasi.ingot.intellij.actions;

import br.com.febasi.ingot.intellij.IngotService;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;

/** An action that needs a project with an {@code ingot.toml} in its directory. */
abstract class IngotAction extends DumbAwareAction {
    @Override
    public ActionUpdateThread getActionUpdateThread() {
        // root() looks at the file system.
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(AnActionEvent e) {
        Project project = e.getProject();
        e.getPresentation().setEnabledAndVisible(project != null && IngotService.getInstance(project).root().isPresent());
    }
}
