package br.com.febasi.ingot.intellij.cli;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Optional;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IngotLocatorTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path executable(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path p = Files.writeString(dir.resolve("ingot"), "#!/bin/sh\n");
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    private IngotLocator locator(Map<String, String> env) {
        return new IngotLocator(env::get, tmp.getRoot().toPath().resolve("home"), false);
    }

    @Test
    public void findsTheFirstOnPathAndSkipsFilesThatAreNotExecutable() throws IOException {
        Path root = tmp.getRoot().toPath();
        Path notExecutable = Files.createDirectories(root.resolve("a")).resolve("ingot");
        Files.writeString(notExecutable, "");
        Path second = executable(root.resolve("b"));
        executable(root.resolve("c"));
        String path = root.resolve("a") + File.pathSeparator + "relative/dir" + File.pathSeparator + root.resolve("b")
                + File.pathSeparator + root.resolve("c");
        assertEquals(Optional.of(second), locator(Map.of("PATH", path)).find(""));
    }

    @Test
    public void fallsBackToTheInstallLocations() throws IOException {
        Path root = tmp.getRoot().toPath();
        Path local = executable(root.resolve("home/.local/bin"));
        assertEquals(Optional.of(local), locator(Map.of("PATH", root.resolve("empty").toString())).find(null));
        Path installDir = executable(root.resolve("install"));
        assertEquals(Optional.of(installDir), locator(Map.of("INGOT_INSTALL_DIR", root.resolve("install").toString())).find(" "));
    }

    @Test
    public void onWindowsFallsBackToWhereInstallPs1AndScoopPutIt() throws IOException {
        // ING-66: an IDE started from the Start menu may not see a PATH that changed after it started.
        Path root = tmp.getRoot().toPath();
        Path installed = exe(root.resolve("appdata/Programs/ingot"));
        Path home = root.resolve("home");
        IngotLocator installPs1 = new IngotLocator(Map.of("LOCALAPPDATA", root.resolve("appdata").toString())::get, home, true);
        assertEquals(Optional.of(installed), installPs1.find(null));

        Path shim = exe(home.resolve("scoop/shims"));
        assertEquals(Optional.of(shim), new IngotLocator(Map.<String, String>of()::get, home, true).find(null));
        Path customScoop = exe(root.resolve("D/scoop/shims"));
        assertEquals(Optional.of(customScoop), new IngotLocator(Map.of("SCOOP", root.resolve("D/scoop").toString())::get, home, true).find(null));
    }

    private static Path exe(Path dir) throws IOException {
        Path p = Files.writeString(Files.createDirectories(dir).resolve("ingot.exe"), "");
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    @Test
    public void onWindowsOnlyAnExeIsRunNeverABatchFileThatCmdWouldParse() throws IOException {
        Path root = tmp.getRoot().toPath();
        Path scripts = Files.createDirectories(root.resolve("scripts"));
        for (String name : new String[] {"ingot.bat", "ingot.cmd", "ingot"}) {
            Path p = Files.writeString(scripts.resolve(name), "");
            Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        Path exes = Files.createDirectories(root.resolve("exes"));
        Path exe = Files.writeString(exes.resolve("ingot.exe"), "");
        Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxr-xr-x"));
        IngotLocator windows = new IngotLocator(Map.of("PATH", scripts + File.pathSeparator + exes)::get, root.resolve("home"), true);
        assertEquals(Optional.of(exe), windows.find(""));
        assertEquals(Optional.empty(), windows.find(scripts.resolve("ingot.bat").toString()));
        assertEquals(Optional.empty(), windows.find(scripts.resolve("ingot.cmd").toString()));
        assertEquals(Optional.of(exe), windows.find(exe.toString()));
        IngotLocator onlyScripts = new IngotLocator(Map.of("PATH", scripts.toString())::get, root.resolve("home"), true);
        assertEquals(Optional.empty(), onlyScripts.find(""));
    }

    @Test
    public void aConfiguredPathIsUsedAloneSoAMistakeIsReported() throws IOException {
        Path root = tmp.getRoot().toPath();
        executable(root.resolve("onpath"));
        Path configured = executable(root.resolve("configured"));
        IngotLocator l = locator(Map.of("PATH", root.resolve("onpath").toString()));
        assertEquals(Optional.of(configured), l.find(configured.toString()));
        assertEquals(Optional.empty(), l.find(root.resolve("missing/ingot").toString()));
        assertEquals(Optional.empty(), l.find(root.resolve("configured").toString()));
    }
}
