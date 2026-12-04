package br.com.febasi.ingot.cli.adopt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Adds the Ingot settings plugin to a {@code settings.gradle.kts} or {@code settings.gradle}
 * (ADR-0029), with minimal textual edits at known anchors:
 *
 * <ul>
 *   <li>the plugin goes into the top-level {@code plugins {}} block, as its last line, or into a
 *       new block after {@code pluginManagement {}} when there is none;</li>
 *   <li>while the Plugin Portal review is pending, {@code mavenCentral()} goes into
 *       {@code pluginManagement { repositories {} }}, or a new {@code pluginManagement} block with
 *       Maven Central and the Plugin Portal goes first in the file.</li>
 * </ul>
 *
 * Existing lines are never changed, removed or reordered. A file whose shape is not one of these
 * (a computed plugins block, a block on one line, two blocks of the same name, unbalanced braces)
 * is not edited: the caller prints {@link Edit#snippet()} instead.
 */
final class GradleSettings {
    /** The plugin id. */
    static final String PLUGIN = "br.com.febasi.ingot";

    /** A plugin declaration Ingot recognises in a Kotlin DSL {@code plugins {}} block; anything else is computed. */
    private static final Pattern KOTLIN_PLUGIN = Pattern.compile(
            "(id\\s*\\(\\s*\"[\\w.-]+\"\\s*\\)|kotlin\\s*\\(\\s*\"[\\w.-]+\"\\s*\\)|alias\\s*\\(\\s*[\\w.]+\\s*\\)|`[\\w-]+`|[\\w-]+)"
                    + "(\\s+version\\s+\"[^\"$]+\")?(\\s+apply\\s+(true|false))?");
    /** The same for the Groovy DSL. */
    private static final Pattern GROOVY_PLUGIN = Pattern.compile(
            "(id\\s*\\(?\\s*(['\"])[\\w.-]+\\2\\s*\\)?|alias\\s*\\(\\s*[\\w.]+\\s*\\))"
                    + "(\\s+version\\s*\\(?\\s*(['\"])[^'\"$]+\\4\\s*\\)?)?(\\s+apply\\s*\\(?\\s*(true|false)\\s*\\)?)?");

    /**
     * The result of an edit.
     *
     * @param text the edited text, or {@code null} when nothing changes or the file is refused
     * @param changes what the edit adds, one phrase each, for the summary
     * @param refusal why the file is not edited, or {@code null}
     * @param snippet what to add by hand when refused
     */
    record Edit(String text, List<String> changes, String refusal, String snippet) {
        boolean refused() {
            return refusal != null;
        }
    }

    private record Insert(int at, String text) {}

    private GradleSettings() {}

    /** The plugin declaration for {@code version}. */
    static String declaration(boolean groovy, String version) {
        return groovy ? "id '" + PLUGIN + "' version '" + version + "'" : "id(\"" + PLUGIN + "\") version \"" + version + "\"";
    }

    /** A {@code plugins} block with the plugin, as a new file or a refusal shows it. */
    static String pluginsBlock(boolean groovy, String version, String nl) {
        return "plugins {" + nl + "    " + declaration(groovy, version) + nl + "}" + nl;
    }

    /** A {@code pluginManagement} block that resolves plugins from Maven Central and the Plugin Portal. */
    static String pluginManagementBlock(String nl) {
        return "pluginManagement {" + nl + "    repositories {" + nl + "        mavenCentral()" + nl + "        gradlePluginPortal()" + nl
                + "    }" + nl + "}" + nl;
    }

    /** The settings file for a build that has none. */
    static String newFile(boolean groovy, String version, boolean pluginRepository, String name) {
        StringBuilder sb = new StringBuilder();
        if (pluginRepository) {
            sb.append(pluginManagementBlock("\n")).append('\n');
        }
        sb.append(pluginsBlock(groovy, version, "\n")).append('\n');
        sb.append("rootProject.name = ").append(groovy ? "'" + name + "'" : "\"" + name + "\"").append('\n');
        return sb.toString();
    }

    /**
     * Adds the plugin to {@code text}, and Maven Central to {@code pluginManagement} when
     * {@code pluginRepository}. Nothing changes when the plugin is already applied.
     */
    static Edit edit(String text, boolean groovy, String version, boolean pluginRepository) {
        // A byte order mark is kept as it is, and never read as part of the first word.
        if (text.startsWith("\uFEFF")) {
            Edit e = edit(text.substring(1), groovy, version, pluginRepository);
            return e.text() == null ? e : new Edit("\uFEFF" + e.text(), e.changes(), e.refusal(), e.snippet());
        }
        Script s = new Script(text);
        String nl = s.newline();
        if (!s.readable()) {
            return refuse("it has an unterminated string or comment, or unbalanced braces", groovy, version, pluginRepository);
        }
        List<Script.Block> top = s.blocks();
        // Applied only by the top-level plugins block; pluginManagement { plugins {} } just sets a default version.
        for (Script.Block p : Script.named(top, "plugins")) {
            String body = s.noComments.substring(p.open() + 1, p.close());
            if (body.contains("\"" + PLUGIN + "\"") || body.contains("'" + PLUGIN + "'")) {
                return new Edit(null, List.of(), null, null);
            }
        }
        List<Insert> inserts = new ArrayList<>();
        List<String> changes = new ArrayList<>();

        List<Script.Block> management = Script.named(top, "pluginManagement");
        boolean newManagement = false;
        if (pluginRepository) {
            if (management.size() > 1) {
                return refuse("it has more than one pluginManagement block", groovy, version, true);
            }
            if (management.isEmpty()) {
                newManagement = true;
                changes.add("Maven Central in a new pluginManagement block");
            } else {
                Script.Block pm = management.getFirst();
                List<Script.Block> repositories = Script.named(s.blocks(pm), "repositories");
                if (repositories.size() > 1) {
                    return refuse("its pluginManagement block has more than one repositories block", groovy, version, true);
                }
                if (repositories.isEmpty()) {
                    if (!s.multiLine(pm)) {
                        return refuse("its pluginManagement block is on one line", groovy, version, true);
                    }
                    String in = s.indent(pm.close()) + s.unit(pm);
                    inserts.add(new Insert(s.lineStart(pm.close()), in + "repositories {" + nl + in + "    mavenCentral()" + nl + in
                            + "    gradlePluginPortal()" + nl + in + "}" + nl));
                    changes.add("Maven Central and the Plugin Portal in pluginManagement");
                } else {
                    Script.Block repos = repositories.getFirst();
                    if (!s.code.substring(repos.open(), repos.close()).matches("(?s).*\\bmavenCentral\\s*\\(\\s*\\).*")) {
                        if (!s.multiLine(repos)) {
                            return refuse("its pluginManagement repositories block is on one line", groovy, version, true);
                        }
                        inserts.add(new Insert(s.lineStart(repos.close()), s.indent(repos.close()) + s.unit(repos) + "mavenCentral()" + nl));
                        changes.add("Maven Central in pluginManagement");
                    }
                }
            }
        }

        List<Script.Block> plugins = Script.named(top, "plugins");
        String declaration = declaration(groovy, version);
        boolean newPlugins = false;
        if (plugins.size() > 1) {
            return refuse("it has more than one plugins block", groovy, version, pluginRepository);
        }
        if (plugins.isEmpty()) {
            newPlugins = true;
        } else {
            Script.Block p = plugins.getFirst();
            Pattern line = groovy ? GROOVY_PLUGIN : KOTLIN_PLUGIN;
            for (String l : s.bodyLines(p)) {
                if (!line.matcher(l).matches()) {
                    return refuse("its plugins block has a line that is not a plain plugin declaration (" + l + ")", groovy, version,
                            pluginRepository);
                }
            }
            if (!s.multiLine(p)) {
                return refuse("its plugins block is on one line", groovy, version, pluginRepository);
            }
            inserts.add(new Insert(s.lineStart(p.close()), s.indent(p.close()) + s.unit(p) + declaration + nl));
        }
        changes.addFirst("the plugin " + PLUGIN + " " + version + (newPlugins ? " in a new plugins block" : " in plugins {}"));

        String pluginsText = pluginsBlock(groovy, version, nl);
        String managementText = pluginManagementBlock(nl);
        int first = s.preambleEnd();
        String spacer = first < text.length() ? nl : "";
        if (newManagement && newPlugins) {
            inserts.add(new Insert(first, managementText + nl + pluginsText + spacer));
        } else if (newManagement) {
            inserts.add(new Insert(first, managementText + spacer));
        } else if (newPlugins) {
            // After pluginManagement and buildscript, the only blocks Gradle allows before plugins.
            int after = top.stream().filter(b -> b.name().equals("pluginManagement") || b.name().equals("buildscript"))
                    .mapToInt(b -> s.nextLine(b.close())).max().orElse(-1);
            if (after < 0) {
                inserts.add(new Insert(first, pluginsText + spacer));
            } else {
                String before = text.endsWith("\n") || after < text.length() ? "" : nl;
                inserts.add(new Insert(after, before + nl + pluginsText));
            }
        }
        if (inserts.stream().anyMatch(i -> s.insideComment(i.at()))) {
            return refuse("an edit would fall inside a comment", groovy, version, pluginRepository);
        }
        inserts.sort(Comparator.comparingInt(Insert::at).reversed());
        StringBuilder sb = new StringBuilder(text);
        for (Insert i : inserts) {
            sb.insert(i.at(), i.text());
        }
        return new Edit(sb.toString(), changes, null, null);
    }

    private static Edit refuse(String why, boolean groovy, String version, boolean pluginRepository) {
        String snippet = (pluginRepository ? pluginManagementBlock("\n") + "\n" : "") + pluginsBlock(groovy, version, "\n");
        return new Edit(null, List.of(), why, snippet);
    }
}
