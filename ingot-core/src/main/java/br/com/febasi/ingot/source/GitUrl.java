package br.com.febasi.ingot.source;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The git URLs Ingot hands to git (ING-71, docs/security.md#git-urls). A URL comes from a
 * manifest, possibly a dependency's, or from a lock, so it is untrusted: a value git would read
 * as an option, or a transport that runs a program ({@code ext::}, any {@code <transport>::}
 * remote helper), must never reach git. Only the documented forms are accepted:
 * {@code https://}, {@code ssh://}, {@code git://} and {@code file://} URLs, the scp-like
 * {@code user@host:path} and absolute local paths, with no host, user or path that starts with
 * a dash, and no whitespace or control character anywhere.
 */
public final class GitUrl {
    /** The forms accepted, for error messages. */
    public static final String FORMS = "an https://, ssh://, git:// or file:// URL, user@host:path, or an absolute path";

    private static final Set<String> SCHEMES = Set.of("https", "ssh", "git", "file");
    private static final Pattern HELPER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9+.-]*::");
    private static final Pattern SCHEME = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*)://(.*)$", Pattern.DOTALL);
    /** git's scp-like syntax: a colon before any slash. */
    private static final Pattern SCP = Pattern.compile("^(?:([^@/:]+)@)?([^@/:]+):(.*)$", Pattern.DOTALL);
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9._-]+|\\[[0-9A-Fa-f:.]+\\]");
    private static final Pattern WINDOWS_PATH = Pattern.compile("^[A-Za-z]:[\\\\/].*", Pattern.DOTALL);

    private GitUrl() {
    }

    /** Why {@code url} is refused, or {@code null} when it is one of the accepted forms. */
    public static String problem(String url) {
        if (url == null || url.isEmpty()) {
            return "it is empty";
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (Character.isISOControl(c) || Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                return "it contains whitespace or a control character";
            }
        }
        if (url.startsWith("-")) {
            return "it begins with a dash, which git would read as an option";
        }
        if (HELPER.matcher(url).find()) {
            return "it names a git remote helper (<transport>::), which can run programs";
        }
        Matcher scheme = SCHEME.matcher(url);
        if (scheme.matches()) {
            return schemeProblem(scheme.group(1).toLowerCase(Locale.ROOT), scheme.group(2));
        }
        if (url.startsWith("/") || WINDOWS_PATH.matcher(url).matches()) {
            return null;
        }
        Matcher scp = SCP.matcher(url);
        if (scp.matches()) {
            String user = scp.group(1);
            if (user != null && user.startsWith("-")) {
                return "its user begins with a dash, which ssh would read as an option";
            }
            if (!HOST.matcher(scp.group(2)).matches() || scp.group(2).startsWith("-")) {
                return "its host is not a host name (letters, digits, '.', '_' and '-', not starting with '-')";
            }
            if (scp.group(3).isEmpty() || scp.group(3).startsWith("-")) {
                return "its path is empty or begins with a dash";
            }
            return null;
        }
        return "it is not " + FORMS;
    }

    private static String schemeProblem(String scheme, String rest) {
        if (!SCHEMES.contains(scheme)) {
            return "the transport " + scheme + ":// is not supported; use " + FORMS;
        }
        if (scheme.equals("file")) {
            return rest.startsWith("/") ? null : "a file:// URL must name an absolute path (file:///...)";
        }
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        if (authority.isEmpty() || authority.startsWith("-")) {
            return "it has no host, or its host or user begins with a dash";
        }
        int at = authority.lastIndexOf('@');
        String hostPort = authority.substring(at + 1);
        if (hostPort.isEmpty() || hostPort.startsWith("-")) {
            return "its host is empty or begins with a dash";
        }
        return null;
    }
}
