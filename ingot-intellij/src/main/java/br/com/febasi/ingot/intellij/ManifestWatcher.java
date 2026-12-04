package br.com.febasi.ingot.intellij;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import java.nio.file.Path;
import java.util.List;

/**
 * Refreshes the lock state when {@code ingot.toml} or {@code ingot.lock} of the project changes
 * on disk: a save, a {@code git pull}, a lock written from a terminal. The refresh itself is
 * offline; a stale lock is reported, never fixed without the user.
 */
public final class ManifestWatcher implements BulkFileListener {
    private final Project project;

    public ManifestWatcher(Project project) {
        this.project = project;
    }

    @Override
    public void after(List<? extends VFileEvent> events) {
        String base = project.getBasePath();
        if (base == null || project.isDisposed()) {
            return;
        }
        Path dir = Path.of(base);
        for (VFileEvent e : events) {
            if (concerns(dir, e.getPath())) {
                IngotService.getInstance(project).scheduleRefresh();
                return;
            }
        }
    }

    static boolean concerns(Path dir, String changed) {
        Path p;
        try {
            p = Path.of(changed);
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
        return p.equals(dir.resolve(IngotService.MANIFEST)) || p.equals(dir.resolve(IngotService.LOCK));
    }
}
