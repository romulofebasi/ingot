package br.com.febasi.ingot;

import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.source.PackageSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Import records under {@code INGOT_HOME/imports}: proof that {@code .ingot/import} of a
 * project was written by {@code ingot fetch --import} on this machine (docs/trusted-export.md).
 *
 * <p>A record names the project's real path and the SHA-256 of the imported
 * {@code ingot.provenance}. It lives outside the checkout, so a {@code .ingot/import} that a
 * pull request commits has no record and is never used. It does not need git, so it works
 * the same in any checkout, archive or CI cache layout. Replacing the imported record after
 * the import also breaks the match.
 */
final class ImportRecords {
    private static final String FORMAT = "ingot.import/1";

    private ImportRecords() {}

    /** Records that {@code imported} (the {@code .ingot/import} of {@code project}) was just written and verified. */
    static void write(PackageSource source, Path project, Path imported) {
        Path home = home(source);
        Path file = file(home, project);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), ".tmp-", "");
            Files.writeString(tmp, text(project, imported), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IngotException("cannot write the import record " + file + ": " + e.getMessage(), e);
        }
    }

    /** Fails unless this machine's record matches {@code imported} as it is now. */
    static void check(PackageSource source, Path project, Path imported) {
        Path home = home(source);
        Path file = file(home, project);
        String expected;
        String found;
        try {
            expected = text(project, imported);
            found = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException | IngotException e) {
            found = "";
            expected = "-";
        }
        if (!expected.equals(found)) {
            throw new IngotException(Workspace.IMPORT_DIRECTORY + " was not written by `ingot fetch --import` on this machine"
                    + " (no matching record in " + file.getParent() + "), or it changed since. A committed or copied "
                    + Workspace.IMPORT_DIRECTORY + " is never used: delete it and run `ingot fetch --import <dir>`.");
        }
    }

    private static Path home(PackageSource source) {
        return source.home().orElseThrow(() -> new IngotException(
                "imported bundles need an Ingot home (INGOT_HOME) to record the import in"));
    }

    private static Path file(Path home, Path project) {
        return home.resolve("imports").resolve(sha256(real(project).toString()).substring(0, 40));
    }

    private static String text(Path project, Path imported) throws IOException {
        byte[] record = Files.readAllBytes(imported.resolve(Provenance.FILE_NAME));
        return FORMAT + "\nproject " + real(project) + "\nprovenance sha256:" + sha256(record) + "\n";
    }

    private static Path real(Path project) {
        try {
            return project.toRealPath();
        } catch (IOException e) {
            throw new IngotException("cannot resolve " + project + ": " + e.getMessage(), e);
        }
    }

    private static String sha256(String s) {
        return sha256(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
