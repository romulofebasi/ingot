package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Writing below a directory without following links (ING-45, docs/security.md#symbolic-links).
 * Every path is walked from {@code root} one name at a time: a name that exists must be a real
 * directory, never a symbolic link, and a missing one is created on its own. So no write can
 * reach outside {@code root} through a link, whoever planted it, and a file system that folds
 * two names into one (case, Unicode normalization) cannot turn a link into a directory of the
 * tree: {@link #checkFolding} refuses such names before anything is written.
 */
public final class SafeTree {
    private SafeTree() {}

    /**
     * Creates every directory from {@code root} down to the parent of {@code relative} and
     * returns the path to write. {@code relative} uses {@code /} and has no empty, {@code .} or
     * {@code ..} segment. A name on the way that is a link or not a directory fails; the target
     * itself must not exist when {@code fresh}, and may never be a link or a directory.
     *
     * @param what names the tree in errors, for example {@code example.com/acme/lib at commit 1a2b3c}
     */
    public static Path prepare(Path root, String relative, boolean fresh, String what) throws IOException {
        String[] segments = segments(relative, what);
        Path at = root;
        for (int i = 0; i < segments.length - 1; i++) {
            at = at.resolve(segments[i]);
            BasicFileAttributes a = attributes(at);
            if (a == null) {
                try {
                    Files.createDirectory(at);
                } catch (FileAlreadyExistsException e) {
                    throw refused(what, relative, at, "something appeared at " + root.relativize(at) + " while it was written");
                }
            } else if (a.isSymbolicLink() || !a.isDirectory()) {
                throw refused(what, relative, at, root.relativize(at) + (a.isSymbolicLink() ? " is a symbolic link" : " is not a directory"));
            }
        }
        Path target = at.resolve(segments[segments.length - 1]);
        BasicFileAttributes a = attributes(target);
        if (a != null && (fresh || a.isSymbolicLink() || a.isDirectory())) {
            throw refused(what, relative, target, relative + (a.isSymbolicLink() ? " is a symbolic link" : " already exists"));
        }
        return target;
    }

    /**
     * Checks that no name from {@code root} down to {@code relative}, the last included when it
     * exists, is a symbolic link, so reading, listing or deleting it stays below {@code root}.
     */
    public static void requireNoLinks(Path root, String relative, String what) throws IOException {
        Path at = root;
        for (String s : segments(relative, what)) {
            at = at.resolve(s);
            BasicFileAttributes a = attributes(at);
            if (a == null) {
                return;
            }
            if (a.isSymbolicLink()) {
                throw refused(what, relative, at, root.relativize(at) + " is a symbolic link");
            }
        }
    }

    /**
     * Refuses two paths that differ but name the same file where names are compared without
     * case or Unicode normalization (macOS, Windows): {@code A} and {@code a/x}, or {@code é}
     * composed and decomposed. Checked on the paths alone, so a tree is refused on every machine
     * alike, case-sensitive ones included.
     */
    public static void checkFolding(Collection<String> paths, String what) {
        Map<String, String> seen = new HashMap<>();
        for (String path : paths) {
            StringBuilder original = new StringBuilder();
            StringBuilder folded = new StringBuilder();
            for (String s : path.split("/", -1)) {
                if (!original.isEmpty()) {
                    original.append('/');
                    folded.append('/');
                }
                original.append(s);
                folded.append(fold(s));
                String other = seen.putIfAbsent(folded.toString(), original.toString());
                if (other != null && !other.contentEquals(original)) {
                    throw new IngotException(what + " has the paths " + other + " and " + original + ", which name the same file on"
                            + " file systems that ignore case or Unicode normalization (macOS, Windows); a tree with both is refused"
                            + " everywhere (docs/security.md#symbolic-links)");
                }
            }
        }
    }

    /** A name as a case-insensitive, normalization-insensitive file system compares it. */
    static String fold(String name) {
        String n = Normalizer.normalize(name, Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(n.length());
        n.codePoints().filter(c -> Character.getType(c) != Character.FORMAT).forEach(out::appendCodePoint);
        String s = out.toString().toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == '.' || s.charAt(end - 1) == ' ')) {
            end--;
        }
        return s.substring(0, end);
    }

    private static String[] segments(String relative, String what) {
        String[] segments = relative.split("/", -1);
        for (String s : segments) {
            // .git in any case, as git's verify_path refuses it: a tree must not plant hooks or configuration.
            if (s.isEmpty() || s.equals(".") || s.equals("..") || s.indexOf('\\') >= 0 || s.indexOf('\0') >= 0
                    || s.equalsIgnoreCase(".git")) {
                throw new IngotException(what + " names the unsafe path " + relative);
            }
        }
        return segments;
    }

    private static BasicFileAttributes attributes(Path p) throws IOException {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private static IngotException refused(String what, String relative, Path at, String why) {
        return new IngotException("cannot write " + relative + " of " + what + ": " + why
                + "; Ingot never writes through a link (docs/security.md#symbolic-links)");
    }
}
