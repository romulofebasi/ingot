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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
     * Refuses a tree that some supported file system cannot hold faithfully: two paths that
     * differ but name the same file where names are compared without case or Unicode
     * normalization (macOS, Windows), such as {@code A} and {@code a/x}, or {@code é} composed
     * and decomposed; and a name Windows cannot hold ({@link #windowsProblem}). Checked on the
     * paths alone, so a tree is refused on every machine alike, case-sensitive ones included.
     */
    public static void checkFolding(Collection<String> paths, String what) {
        for (String path : paths) {
            for (String s : path.split("/", -1)) {
                String problem = windowsProblem(s);
                if (problem != null) {
                    throw new IngotException(what + " has the path " + printable(path) + ", whose name " + printable(s) + " " + problem
                            + "; a tree with it is refused on every system (ADR-0028, docs/security.md#names-windows-cannot-hold)");
                }
            }
        }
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

    /** A name, or the part before its first dot, that ends in {@code ~} and digits after at least one character. */
    private static final java.util.regex.Pattern SHORT_NAME = java.util.regex.Pattern.compile(".+~[0-9]+");

    /** Device names Windows reserves in every directory, whatever the extension. */
    private static final Set<String> RESERVED = reserved();

    private static Set<String> reserved() {
        Set<String> names = new HashSet<>(Set.of("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$"));
        // Windows also reserves COM and LPT with the superscript digits of ISO 8859-1.
        for (String digit : List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "\u00b9", "\u00b2", "\u00b3")) {
            names.add("COM" + digit);
            names.add("LPT" + digit);
        }
        return Set.copyOf(names);
    }

    /**
     * Why Windows cannot hold the name {@code s}, or {@code null}: a reserved device name
     * ({@code CON}, {@code NUL}, {@code COM1} and the rest), with or without an extension and in
     * any case; a name that ends in a dot or a space, which Windows strips; or a character NTFS
     * forbids ({@code < > : " | ? *} and the control characters), {@code :} naming an alternate
     * data stream; or the form of an 8.3 short name ({@code GIT~1}, {@code LONGDI~1.TXT}), which
     * Windows may resolve to another file of the same directory. The reason ends with the rule.
     */
    static String windowsProblem(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20) {
                return "has a control character, which Windows cannot hold";
            }
            if ("<>:\"|?*".indexOf(c) >= 0) {
                return "has the character " + c + ", which Windows cannot hold";
            }
        }
        if (!s.isEmpty() && (s.endsWith(".") || s.endsWith(" ")) && !s.equals(".") && !s.equals("..")) {
            return "ends in a " + (s.endsWith(".") ? "dot" : "space") + ", which Windows cannot hold";
        }
        int dot = s.indexOf('.');
        String base = (dot < 0 ? s : s.substring(0, dot)).stripTrailing();
        if (RESERVED.contains(base.toUpperCase(Locale.ROOT))) {
            return "is the reserved device name " + base + ", which Windows cannot hold";
        }
        if (SHORT_NAME.matcher(dot < 0 ? s : s.substring(0, dot)).matches() || SHORT_NAME.matcher(s).matches()) {
            return "has the form of an 8.3 short name, which Windows may resolve to another file";
        }
        return null;
    }

    /** {@code s} with control characters shown as Unicode escapes, for a message. */
    private static String printable(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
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
