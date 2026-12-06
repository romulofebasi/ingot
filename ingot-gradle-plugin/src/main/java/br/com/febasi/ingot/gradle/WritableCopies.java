package br.com.febasi.ingot.gradle;

import java.io.File;
import java.io.IOException;
import java.io.Serial;
import java.io.Serializable;
import java.nio.file.Path;
import org.gradle.api.Action;
import org.gradle.api.file.FileCopyDetails;

/**
 * ING-89: a copy task of the build (a {@code Copy}, a {@code Sync} such as {@code installDist}, a
 * {@code processResources}) gives the copies of Ingot's read-only files, the compiled outputs and
 * tree files under {@code INGOT_HOME}, write permission for their owner. A copy otherwise keeps
 * the source's read-only mode, and the next copy over it fails with "Permission denied", on every
 * system. Only files under {@code INGOT_HOME} that are not writable are changed: the build's own
 * read-only files keep their mode, and the files under {@code INGOT_HOME} are never touched.
 *
 * <p>Its only state is a string, so it is safe for the configuration cache.
 */
final class WritableCopies implements Action<FileCopyDetails>, Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    private final String home;

    /** @param home {@code INGOT_HOME} */
    WritableCopies(String home) {
        this.home = home;
    }

    @Override
    public void execute(FileCopyDetails details) {
        if (details.isDirectory() || details.getPermissions().getUser().getWrite() || !fromHome(details.getFile())) {
            return;
        }
        details.permissions(p -> p.user(u -> u.setWrite(true)));
    }

    /** Whether {@code file} is under {@code INGOT_HOME}, as given or with its links resolved. */
    private boolean fromHome(File file) {
        Path f = file.toPath().toAbsolutePath().normalize();
        Path h = Path.of(home).toAbsolutePath().normalize();
        if (f.startsWith(h)) {
            return true;
        }
        try {
            return f.startsWith(h.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }
}
