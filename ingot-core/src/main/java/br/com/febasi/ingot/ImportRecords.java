package br.com.febasi.ingot;

import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.source.PackageSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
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
    /** A provenance record is a few hundred kilobytes for a large build list; anything bigger is refused. */
    private static final long MAX_PROVENANCE = 64L << 20;

    private ImportRecords() {}

    /** Records that {@code imported} (the {@code .ingot/import} of {@code project}) was just written and verified. */
    static void write(PackageSource source, Path project, Path imported) {
        Path home = home(source);
        Path file = file(home, project);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), ".tmp-", "");
            Files.writeString(tmp, text(project, imported), StandardCharsets.UTF_8);
            HomeFiles.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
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
            found = new String(readRegular(file, 1 << 16).orElse(new byte[0]), StandardCharsets.UTF_8);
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

    /**
     * The content of {@code file} when it is a regular file of at most {@code max} bytes, read
     * without following a link. Checking the type first means a link to a FIFO or a device,
     * which a pull request could commit, is never opened, so it cannot block or exhaust memory.
     */
    private static java.util.Optional<byte[]> readRegular(Path file, long max) throws IOException {
        BasicFileAttributes a;
        try {
            a = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return java.util.Optional.empty();
        }
        if (!a.isRegularFile() || a.size() > max) {
            return java.util.Optional.empty();
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] content = in.readNBytes((int) max + 1);
            return content.length > max ? java.util.Optional.empty() : java.util.Optional.of(content);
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
        byte[] record = readRegular(imported.resolve(Provenance.FILE_NAME), MAX_PROVENANCE)
                .orElseThrow(() -> new IOException(Provenance.FILE_NAME + " is not a regular file"));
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
