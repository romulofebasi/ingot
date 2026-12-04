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
 * a dash, and no whitespace or control character anywhere. An {@code ssh://} user or host is
 * never percent-encoded or bracketed, since git decodes those before ssh reads them (ING-72).
 * Only an SSH user may appear: a credential in a URL would be copied into {@code ingot.lock},
 * the model and logs, so user information in any other URL is refused (ING-73), and
 * {@link #redact} hides it in every diagnostic.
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
    /** An scp-like path with an {@code @} before its first slash: {@code user:password@host:path}. */
    private static final Pattern SCP_PASSWORD_PATH = Pattern.compile("^[^/]*@.*", Pattern.DOTALL);
    /** The user information of a URL in free text, up to the last {@code @} of its authority. */
    private static final Pattern URL_USER = Pattern.compile("([A-Za-z][A-Za-z0-9+.-]*://)([^/\\s'\"<>]*)@");
    /** An scp-like {@code user:password@host:} in free text. */
    private static final Pattern SCP_PASSWORD = Pattern.compile("(?<![^\\s'\"(<])[^\\s'\"/@:]+:[^\\s'\"/@]*@(?=[A-Za-z0-9._-]+:)");

    /** Why a URL with user information is refused; it never names the value. */
    private static final String CREDENTIALS = "it has user information (a user name, password or token), and credentials never"
            + " go in a git URL; use a credential helper or SSH (docs/security.md#git-urls)";
    private static final String SSH_AUTHORITY = "it has no host, or its host or user begins with a dash, is percent-encoded"
            + " or is bracketed (git decodes those before ssh reads them)";

    private GitUrl() {
    }

    /** Why {@code url} is refused, or {@code null} when it is one of the accepted forms. The reason never quotes {@code url}. */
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
            if (user == null && SCP_PASSWORD_PATH.matcher(scp.group(3)).matches()) {
                return CREDENTIALS;
            }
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
        if (scheme.equals("file")) {
            return rest.startsWith("/") ? null : "a file:// URL must name an absolute path (file:///...)";
        }
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        int at = authority.lastIndexOf('@');
        String user = at < 0 ? "" : authority.substring(0, at);
        if (at >= 0 && (!scheme.equals("ssh") || user.contains(":"))) {
            // Before the transport check, so an unsupported transport with a credential says so too.
            return CREDENTIALS;
        }
        if (!SCHEMES.contains(scheme)) {
            return "the transport " + scheme + ":// is not supported; use " + FORMS;
        }
        String hostPort = authority.substring(at + 1);
        if (scheme.equals("ssh")) {
            // git percent-decodes and unbrackets the user and host before ssh reads them (ING-72).
            boolean encoded = authority.chars().anyMatch(c -> c == '%' || c == '[' || c == ']');
            return hostPort.isEmpty() || hostPort.startsWith("-") || user.startsWith("-") || encoded ? SSH_AUTHORITY : null;
        }
        if (hostPort.isEmpty() || hostPort.startsWith("-")) {
            return "it has no host, or its host begins with a dash";
        }
        return null;
    }

    /**
     * {@code text} with the user information of every URL in it replaced by {@code <redacted>}, so
     * a password or token never reaches a message, a warning or a log, even when git's own error
     * names a URL that the user's configuration rewrote (ING-73). An SSH user name is kept.
     */
    public static String redact(String text) {
        if (text == null || text.indexOf('@') < 0) {
            return text;
        }
        Matcher m = URL_USER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String user = m.group(2);
            boolean sshUser = m.group(1).equalsIgnoreCase("ssh://") && !user.contains(":") && !user.contains("@");
            m.appendReplacement(out, Matcher.quoteReplacement(sshUser ? m.group() : m.group(1) + "<redacted>@"));
        }
        m.appendTail(out);
        return SCP_PASSWORD.matcher(out).replaceAll("<redacted>@");
    }
}
