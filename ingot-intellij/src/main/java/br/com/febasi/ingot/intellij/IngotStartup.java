package br.com.febasi.ingot.intellij;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

/** Checks the lock of a project with an {@code ingot.toml} once it opens, offline. */
public final class IngotStartup implements ProjectActivity {
    @Override
    public Object execute(Project project, Continuation<? super Unit> continuation) {
        IngotService service = IngotService.getInstance(project);
        if (service.root().isPresent()) {
            service.scheduleRefresh();
        }
        return Unit.INSTANCE;
    }
}
