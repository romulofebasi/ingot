package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Refuses directories on volumes where macOS keeps extended attributes in AppleDouble files
 * (ING-38, docs/store.md). On FAT and exFAT, macOS writes a file {@code ._<name>} next to every
 * file that has an extended attribute, and it gives one to every file a process writes
 * ({@code com.apple.provenance}). Verification refuses any file it does not expect, and an
 * AppleDouble file cannot be told apart from one someone added, so such a volume is refused
 * with a message instead of failing verification later or having its files ignored.
 */
public final class Volumes {
    /** File system types, as {@link java.nio.file.FileStore#type()} names them on macOS, without native extended attributes. */
    static final Set<String> APPLE_DOUBLE = Set.of("msdos", "exfat");

    /** The operating system and the file system type of a path; tests replace it. */
    record Probe(String os, Function<Path, String> type) {}

    static final Probe SYSTEM = new Probe(System.getProperty("os.name", ""), Volumes::systemType);

    static volatile Probe probe = SYSTEM;

    private Volumes() {}

    /**
     * Fails when {@code dir}, or its nearest existing parent, is on a volume where macOS writes
     * AppleDouble files. {@code what}, when not empty, names the directory in the message, for
     * example {@code the Ingot home (INGOT_HOME)}.
     */
    public static void requireNativeAttributes(Path dir, String what) {
        Probe p = probe;
        if (!mac(p.os())) {
            return;
        }
        Path existing = dir.toAbsolutePath().normalize();
        while (existing.getParent() != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        String type = p.type().apply(existing);
        if (keepsAppleDouble(p.os(), type)) {
            throw new IngotException((what.isEmpty() ? "" : what + " ") + dir + " is on a volume of type " + type
                    + ", where macOS keeps the extended attributes of every file in an AppleDouble file (._<name>) next to it. Verification cannot tell"
                    + " those from files someone added, and builds would read them, so Ingot refuses the volume."
                    + " Use a directory on APFS or another file system with extended attributes"
                    + " (docs/store.md, Volumes without extended attributes).");
        }
    }

    /**
     * Whether macOS ({@code os}) writes AppleDouble files on a volume of file system type
     * {@code type}, as {@link java.nio.file.FileStore#type()} names it; {@code ingot doctor} asks it.
     */
    public static boolean keepsAppleDouble(String os, String type) {
        return mac(os) && APPLE_DOUBLE.contains(type.toLowerCase(Locale.ROOT));
    }

    private static String systemType(Path p) {
        try {
            return Files.getFileStore(p).type();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static boolean mac(String os) {
        return os.toLowerCase(Locale.ROOT).startsWith("mac");
    }
}
