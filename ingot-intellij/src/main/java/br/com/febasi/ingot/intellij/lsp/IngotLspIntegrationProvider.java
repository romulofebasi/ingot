package br.com.febasi.ingot.intellij.lsp;

import br.com.febasi.ingot.intellij.IngotCli;
import br.com.febasi.ingot.intellij.IngotException;
import br.com.febasi.ingot.intellij.IngotService;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lsp.api.LspIntegrationProvider;
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor;
import java.nio.file.Path;
import java.util.List;

/**
 * Editing support for {@code ingot.toml} through the IntelliJ Platform LSP API: the IDE starts
 * {@code ingot lsp} (docs/ide-integration.md) and gets version completion from git tags, hover
 * with the locked commit, lock drift diagnostics and quick fixes from it. Loaded only in IDEs that
 * have the LSP module, and started only in trusted projects with an {@code ingot} executable.
 */
public final class IngotLspIntegrationProvider implements LspIntegrationProvider {
    @Override
    public void fileOpened(Project project, VirtualFile file, LspClientStarter starter) {
        if (!IngotService.MANIFEST.equals(file.getName())) {
            return;
        }
        IngotCli cli = project.getService(IngotCli.class);
        try {
            cli.requireTrusted();
            cli.executable();
        } catch (IngotException e) {
            return;
        }
        starter.ensureClientStarted(new Descriptor(project));
    }

    private static final class Descriptor extends ProjectWideLspClientDescriptor {
        Descriptor(Project project) {
            super(project, "Ingot");
        }

        @Override
        public boolean isSupportedFile(VirtualFile file) {
            return IngotService.MANIFEST.equals(file.getName());
        }

        @Override
        public GeneralCommandLine createCommandLine() throws ExecutionException {
            IngotCli cli = getProject().getService(IngotCli.class);
            String base = getProject().getBasePath();
            try {
                cli.requireTrusted();
                Path dir = Path.of(base == null ? System.getProperty("user.home") : base);
                return cli.commandLine(cli.executable(), dir, List.of("lsp"));
            } catch (IngotException e) {
                throw new ExecutionException(e.getMessage(), e);
            }
        }
    }
}
