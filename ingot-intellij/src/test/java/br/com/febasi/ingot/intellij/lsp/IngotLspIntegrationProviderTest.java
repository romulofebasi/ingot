package br.com.febasi.ingot.intellij.lsp;

import br.com.febasi.ingot.intellij.FakeIngot;
import br.com.febasi.ingot.intellij.settings.IngotSettings;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lsp.api.LspClientDescriptor;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The IDE starts {@code ingot lsp} for ingot.toml only, and never in an untrusted project. */
public class IngotLspIntegrationProviderTest extends BasePlatformTestCase {
    private Path fake;
    private String previousExecutable;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        fake = Files.createTempDirectory("ingot-fake");
        previousExecutable = IngotSettings.getInstance().executable();
        IngotSettings.getInstance().setExecutable(FakeIngot.install(fake).toString());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            IngotSettings.getInstance().setExecutable(previousExecutable);
            TrustedProjects.setProjectTrusted(getProject(), true);
            NioFiles.deleteRecursively(fake);
        } finally {
            super.tearDown();
        }
    }

    private List<LspClientDescriptor> open(VirtualFile file) {
        List<LspClientDescriptor> started = new ArrayList<>();
        new IngotLspIntegrationProvider().fileOpened(getProject(), file, started::add);
        return started;
    }

    public void testStartsTheServerForTheManifestOfATrustedProject() throws Exception {
        VirtualFile manifest = myFixture.addFileToProject("ingot.toml", "[package]\nname = \"billing\"\n").getVirtualFile();
        List<LspClientDescriptor> started = open(manifest);
        assertEquals(1, started.size());
        assertTrue(started.getFirst().isSupportedFile(manifest));
        assertEquals(List.of(fake.resolve("ingot").toString(), "lsp"), started.getFirst().createCommandLine().getCommandLineList(null));

        VirtualFile other = myFixture.addFileToProject("Cargo.toml", "").getVirtualFile();
        assertEquals(List.of(), open(other));
        assertFalse(started.getFirst().isSupportedFile(other));
    }

    public void testRefusesAnUntrustedProject() throws Exception {
        VirtualFile manifest = myFixture.addFileToProject("ingot.toml", "[package]\nname = \"billing\"\n").getVirtualFile();
        List<LspClientDescriptor> started = open(manifest);
        TrustedProjects.setProjectTrusted(getProject(), false);
        assertEquals(List.of(), open(manifest));
        // A server descriptor created while trusted cannot start the process once trust is withdrawn.
        assertThrows(com.intellij.execution.ExecutionException.class, () -> started.getFirst().createCommandLine());
        assertFalse(Files.exists(fake.resolve("args.log")));
    }
}
