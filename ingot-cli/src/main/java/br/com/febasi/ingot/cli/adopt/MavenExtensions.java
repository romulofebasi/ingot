package br.com.febasi.ingot.cli.adopt;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Registers the Ingot core extension in {@code .mvn/extensions.xml} (ADR-0029): a new file when
 * there is none, or one {@code <extension>} inserted before the closing {@code </extensions>} of
 * an existing one. Existing lines are never changed. A file of another shape (no closing tag on
 * a line of its own, {@code <extensions/>}, two root elements) is not edited.
 */
final class MavenExtensions {
    static final String FILE = ".mvn/extensions.xml";
    static final String GROUP = "br.com.febasi.ingot";
    static final String ARTIFACT = "ingot-maven-extension";

    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern PRESENT = Pattern.compile("<artifactId>\\s*" + ARTIFACT + "\\s*</artifactId>");
    private static final Pattern CLOSE = Pattern.compile("</extensions\\s*>");

    private MavenExtensions() {}

    /** The {@code <extension>} element, indented by {@code indent} and {@code unit} per level. */
    static String element(String version, String indent, String unit, String nl) {
        return indent + "<extension>" + nl
                + indent + unit + "<groupId>" + GROUP + "</groupId>" + nl
                + indent + unit + "<artifactId>" + ARTIFACT + "</artifactId>" + nl
                + indent + unit + "<version>" + version + "</version>" + nl
                + indent + "</extension>" + nl;
    }

    /** A new {@code .mvn/extensions.xml} with the extension. */
    static String newFile(String version) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<extensions>\n" + element(version, "  ", "  ", "\n") + "</extensions>\n";
    }

    /** {@code text} with the extension, unchanged when it is there already, or a refusal. */
    static GradleSettings.Edit edit(String text, String version) {
        if (text.startsWith("\uFEFF")) {
            GradleSettings.Edit e = edit(text.substring(1), version);
            return e.text() == null ? e : new GradleSettings.Edit("\uFEFF" + e.text(), e.changes(), e.refusal(), e.snippet());
        }
        String masked = mask(text);
        if (PRESENT.matcher(masked).find()) {
            return new GradleSettings.Edit(null, List.of(), null, null);
        }
        Matcher close = CLOSE.matcher(masked);
        int at = -1;
        int count = 0;
        while (close.find()) {
            at = close.start();
            count++;
        }
        String snippet = element(version, "", "  ", "\n");
        if (count != 1) {
            return new GradleSettings.Edit(null, List.of(), "it has no closing </extensions> tag, or more than one", snippet);
        }
        int lineStart = text.lastIndexOf('\n', at - 1) + 1;
        if (!text.substring(lineStart, at).isBlank() || !masked.substring(at).replaceFirst("^</extensions\\s*>", "").isBlank()) {
            return new GradleSettings.Edit(null, List.of(), "its closing </extensions> tag does not stand on a line of its own"
                    + " at the end of the file", snippet);
        }
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String outer = text.substring(lineStart, at);
        String unit = "  ";
        Matcher existing = Pattern.compile("(?m)^([ \\t]*)<extension>").matcher(masked);
        if (existing.find() && existing.group(1).length() > outer.length() && existing.group(1).startsWith(outer)) {
            unit = existing.group(1).substring(outer.length());
        }
        String edited = text.substring(0, lineStart) + element(version, outer + unit, unit, nl) + text.substring(lineStart);
        return new GradleSettings.Edit(edited, List.of("the extension " + ARTIFACT + " " + version), null, null);
    }

    /** {@code text} with every comment replaced by spaces, newlines kept. */
    static String mask(String text) {
        Matcher m = COMMENT.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group().replaceAll("[^\\n]", " ")));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
