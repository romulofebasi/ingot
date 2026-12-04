package br.com.febasi.ingot.intellij.actions;

import br.com.febasi.ingot.intellij.IngotService;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;

/** The actions that start one CLI command each. */
public final class SimpleActions {
    private SimpleActions() {}

    /** Reads the lock state and the graph again (offline). */
    public static final class Refresh extends IngotAction {
        @Override
        public void actionPerformed(AnActionEvent e) {
            Project project = e.getProject();
            if (project != null) {
                IngotService.getInstance(project).refresh();
            }
        }
    }

    /** {@code ingot lock}. */
    public static final class Lock extends IngotAction {
        @Override
        public void actionPerformed(AnActionEvent e) {
            Project project = e.getProject();
            if (project != null) {
                IngotService.getInstance(project).runLock(null);
            }
        }
    }

    /** {@code ingot outdated}: reads every git host of the lock, so only on request. */
    public static final class CheckUpdates extends IngotAction {
        @Override
        public void actionPerformed(AnActionEvent e) {
            Project project = e.getProject();
            if (project != null) {
                IngotService.getInstance(project).checkUpdates();
            }
        }
    }
}
