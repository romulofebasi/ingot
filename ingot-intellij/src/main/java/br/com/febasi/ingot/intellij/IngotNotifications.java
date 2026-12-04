package br.com.febasi.ingot.intellij;

import br.com.febasi.ingot.intellij.cli.LspQueries;
import br.com.febasi.ingot.intellij.cli.LspQueries.LockProblem;
import br.com.febasi.ingot.intellij.cli.OutdatedReport;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.util.text.StringUtil;
import java.util.List;
import java.util.stream.Collectors;

/** The balloons of the {@code Ingot} notification group. Text from the CLI is escaped, never rendered as markup. */
public final class IngotNotifications {
    public static final String GROUP = "Ingot";
    public static final String TOOL_WINDOW = "Ingot";

    private IngotNotifications() {}

    private static Notification create(String title, String content, NotificationType type) {
        return NotificationGroupManager.getInstance().getNotificationGroup(GROUP)
                .createNotification(title, StringUtil.escapeXmlEntities(content).replace("\n", "<br>"), type);
    }

    public static void info(Project project, String content) {
        create("Ingot", content, NotificationType.INFORMATION).notify(project);
    }

    public static void error(Project project, String title, String content) {
        create(title, content, NotificationType.ERROR).notify(project);
    }

    /** The lock is missing or out of date, or a locked tag moved: says so and offers the fix. */
    public static void lockProblems(Project project, List<LockProblem> problems) {
        boolean lockable = problems.stream().anyMatch(p -> LspQueries.LOCK_CODES.contains(p.code()));
        String title = lockable ? "ingot.lock does not match ingot.toml" : "A locked tag moved at its git host";
        String content = problems.stream().map(LockProblem::message).distinct().collect(Collectors.joining("\n"));
        Notification n = create(title, content, NotificationType.WARNING);
        if (lockable) {
            n.addAction(NotificationAction.createSimpleExpiring("Run ingot lock",
                    () -> IngotService.getInstance(project).runLock(null)));
        }
        n.addAction(NotificationAction.createSimple("Open ingot.toml", () -> open(project, IngotService.MANIFEST,
                problems.isEmpty() ? 0 : problems.getFirst().line())));
        n.addAction(NotificationAction.createSimple("Show graph", () -> showToolWindow(project)));
        n.notify(project);
    }

    /** The result of {@code ingot outdated}: moved or deleted tags as a warning, newer releases as information. */
    public static void outdated(Project project, OutdatedReport report) {
        List<OutdatedReport.Entry> drifted = report.drifted();
        long updates = report.packages().stream().filter(e -> e.direct() && (e.compatible() != null || e.latest() != null)).count();
        long errors = report.packages().stream().filter(e -> e.error() != null).count();
        if (!drifted.isEmpty()) {
            String content = drifted.stream().map(e -> e.path() + ": " + e.summary()).collect(Collectors.joining("\n"))
                    + "\nIf the new commit is legitimate, delete that [[package]] entry from ingot.lock and run ingot lock, so the change is visible in review.";
            Notification n = create("A locked tag moved or was deleted at its git host", content, NotificationType.WARNING);
            n.addAction(NotificationAction.createSimple("Open ingot.lock", () -> open(project, IngotService.LOCK, 0)));
            n.notify(project);
        }
        String summary = updates == 0 ? "Every direct dependency is at its newest release." : updates + " direct dependencies have newer releases.";
        if (errors > 0) {
            summary += " " + errors + " git hosts could not be read.";
        }
        Notification n = create("Ingot updates", summary, NotificationType.INFORMATION);
        n.addAction(NotificationAction.createSimpleExpiring("Show graph", () -> showToolWindow(project)));
        n.notify(project);
    }

    static void showToolWindow(Project project) {
        var window = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW);
        if (window != null) {
            window.show();
        }
    }

    private static void open(Project project, String name, int line) {
        IngotService.getInstance(project).root().ifPresent(dir -> {
            VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir.resolve(name));
            if (file != null) {
                new OpenFileDescriptor(project, file, Math.max(0, line), 0).navigate(true);
            }
        });
    }
}
