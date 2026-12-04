package br.com.febasi.ingot.cli.adopt;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What {@code ingot init} reads from a project's build files (ADR-0029): the package name, the
 * JPMS module and the Java release, each only when the build states it literally, and the
 * subprojects or modules of a multi-project build. Nothing is evaluated and the build never
 * runs: a value computed by the build is reported as such and left to the user.
 */
final class Detection {
    /**
     * A value read from the build.
     *
     * @param value the literal value, or {@code null} when there is none
     * @param source where it was read, or where the default comes from
     * @param computed what the build has instead of a literal, or {@code null}
     */
    record Fact(String value, String source, String computed) {
        static Fact none(String source) {
            return new Fact(null, source, null);
        }
    }

    /**
     * A subproject or module of the build, a member of the proposed workspace.
     *
     * @param dir its directory, relative to the root, with {@code /}
     * @param name its package name
     * @param java its Java release
     * @param module its JPMS module
     */
    record Member(String dir, Fact name, Fact java, Fact module) {}

    private static final Pattern TOOLCHAIN = Pattern.compile("JavaLanguageVersion\\s*\\.\\s*of\\s*\\(\\s*([^)]*?)\\s*\\)");
    private static final Pattern ROOT_NAME = Pattern.compile("rootProject\\s*\\.\\s*name\\s*=\\s*([^\\n;]+)");
    private static final Pattern STRING = Pattern.compile("\"([^\"$\\\\]*)\"|'([^'$\\\\]*)'");
    private static final Pattern NUMBER = Pattern.compile("\"?(\\d+)\"?");
    private static final Pattern MODULE_INFO = Pattern.compile("\\b(?:open\\s+)?module\\s+([\\w.]+)\\s*\\{");
    private static final Pattern AUTOMATIC = Pattern.compile("[\"']Automatic-Module-Name[\"']\\s*(?:to|:|,)\\s*(?:\"([\\w.]+)\"|'([\\w.]+)')");
    private static final Pattern INCLUDE = Pattern.compile("\\binclude(?=\\s*\\(|\\s+[\"'])");

    final BuildMode mode;
    /** Whether the Gradle build uses the Groovy DSL. */
    final boolean groovy;
    /** The settings file of a Gradle build, relative to the root, which may not exist yet. */
    final String settings;
    final Fact name;
    final Fact java;
    final Fact module;
    final List<Member> members = new ArrayList<>();
    /** Why the members are not listed, or {@code null}. */
    String membersProblem;
    /** The build files read, relative to the root, for the migration hints. */
    final List<String> buildFiles = new ArrayList<>();

    private Detection(BuildMode mode, boolean groovy, String settings, Fact name, Fact java, Fact module) {
        this.mode = mode;
        this.groovy = groovy;
        this.settings = settings;
        this.name = name;
        this.java = java;
        this.module = module;
    }

    /** What the build files of {@code dir} say, read as a build of {@code mode}. */
    static Detection read(Path dir, BuildMode mode) {
        Fact defaultName = new Fact(packageName(dir.getFileName() == null ? "app" : dir.getFileName().toString()),
                "the directory name", null);
        Fact defaultJava = Fact.none("the default");
        return switch (mode) {
            case GRADLE -> gradle(dir, defaultName, defaultJava);
            case MAVEN -> maven(dir, defaultName, defaultJava);
            case STANDALONE, NONE -> new Detection(mode, false, null, defaultName, defaultJava, moduleInfo(dir, ""));
        };
    }

    private static Detection gradle(Path dir, Fact defaultName, Fact defaultJava) {
        boolean kotlinSettings = Files.isRegularFile(dir.resolve("settings.gradle.kts"));
        boolean groovySettings = !kotlinSettings && Files.isRegularFile(dir.resolve("settings.gradle"));
        boolean groovy = groovySettings || !kotlinSettings && !Files.isRegularFile(dir.resolve("build.gradle.kts"))
                && Files.isRegularFile(dir.resolve("build.gradle"));
        String settings = groovy ? "settings.gradle" : "settings.gradle.kts";
        Script settingsScript = Files.isRegularFile(dir.resolve(settings)) ? new Script(read(dir.resolve(settings))) : null;
        Fact name = defaultName;
        if (settingsScript != null) {
            Matcher m = ROOT_NAME.matcher(settingsScript.noComments);
            if (m.find()) {
                Matcher literal = STRING.matcher(m.group(1).strip());
                name = literal.matches()
                        ? named(literal.group(1) != null ? literal.group(1) : literal.group(2), "rootProject.name in " + settings)
                        : new Fact(defaultName.value(), "the directory name", "rootProject.name = " + m.group(1).strip() + " in " + settings);
            }
        }
        String build = gradleBuild(dir, "");
        Detection d = new Detection(BuildMode.GRADLE, groovy, settings, name,
                build == null ? defaultJava : toolchain(dir.resolve(build), build, defaultJava),
                module(dir, "", build));
        if (settingsScript != null) {
            d.buildFiles.add(settings);
        }
        if (build != null) {
            d.buildFiles.add(build);
        }
        if (settingsScript != null) {
            includes(d, settingsScript, settings);
            for (Member m : List.copyOf(d.members)) {
                String memberBuild = gradleBuild(dir, m.dir() + "/");
                Fact java = memberBuild == null ? d.java : toolchain(dir.resolve(memberBuild), memberBuild, d.java);
                d.members.set(d.members.indexOf(m), new Member(m.dir(), m.name(), java, module(dir, m.dir() + "/", memberBuild)));
                if (memberBuild != null) {
                    d.buildFiles.add(memberBuild);
                }
            }
        }
        return d;
    }

    /** {@code prefix + build.gradle.kts} or {@code prefix + build.gradle}, whichever exists, or {@code null}. */
    private static String gradleBuild(Path dir, String prefix) {
        for (String f : List.of("build.gradle.kts", "build.gradle")) {
            if (Files.isRegularFile(dir.resolve(prefix + f))) {
                return prefix + f;
            }
        }
        return null;
    }

    /** The {@code include} statements of a settings script, when every one lists literal project paths. */
    private static void includes(Detection d, Script s, String settings) {
        List<String> paths = new ArrayList<>();
        Matcher m = INCLUDE.matcher(s.code);
        while (m.find()) {
            int start = m.end();
            while (start < s.code.length() && Character.isWhitespace(s.code.charAt(start)) && s.code.charAt(start) != '\n') {
                start++;
            }
            int end;
            if (start < s.code.length() && s.code.charAt(start) == '(') {
                end = closeParen(s.code, start);
                start++;
            } else {
                // Groovy without parentheses: to the end of the line, and on while a line ends with a comma.
                end = start;
                while (true) {
                    int nl = s.code.indexOf('\n', end);
                    end = nl < 0 ? s.code.length() : nl;
                    if (nl < 0 || !s.code.substring(start, end).strip().endsWith(",")) {
                        break;
                    }
                    end = nl + 1;
                }
            }
            if (end < 0) {
                d.membersProblem = "an include in " + settings + " could not be read";
                return;
            }
            for (String arg : s.noComments.substring(start, end).split(",")) {
                Matcher literal = STRING.matcher(arg.strip());
                if (!literal.matches()) {
                    d.membersProblem = "the include in " + settings + " has a computed argument (" + arg.strip() + ")";
                    return;
                }
                String path = literal.group(1) != null ? literal.group(1) : literal.group(2);
                paths.add(path.replaceFirst("^:", "").replace(':', '/'));
            }
        }
        if (s.code.contains("projectDir")) {
            if (!paths.isEmpty()) {
                d.membersProblem = settings + " sets a projectDir, so the member directories may differ from the project paths";
            }
            return;
        }
        for (String p : paths) {
            if (!p.isEmpty() && d.members.stream().noneMatch(x -> x.dir().equals(p))) {
                d.members.add(new Member(p, named(p.substring(p.lastIndexOf('/') + 1), "the directory name"), d.java, Fact.none("")));
            }
        }
    }

    private static int closeParen(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            if (code.charAt(i) == '(') {
                depth++;
            } else if (code.charAt(i) == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static Fact toolchain(Path file, String relative, Fact otherwise) {
        Script s = new Script(read(file));
        Matcher m = TOOLCHAIN.matcher(s.noComments);
        if (!m.find()) {
            return otherwise;
        }
        Matcher number = NUMBER.matcher(m.group(1));
        return number.matches()
                ? new Fact(number.group(1), "the toolchain in " + relative, null)
                : new Fact(otherwise.value(), otherwise.source(), "JavaLanguageVersion.of(" + m.group(1) + ") in " + relative);
    }

    private static Fact module(Path dir, String prefix, String build) {
        Fact info = moduleInfo(dir, prefix);
        if (info.value() != null || build == null) {
            return info;
        }
        Matcher m = AUTOMATIC.matcher(new Script(read(dir.resolve(build))).noComments);
        return m.find() ? new Fact(m.group(1) != null ? m.group(1) : m.group(2), "Automatic-Module-Name in " + build, null) : info;
    }

    private static Fact moduleInfo(Path dir, String prefix) {
        String file = prefix + "src/main/java/module-info.java";
        if (!Files.isRegularFile(dir.resolve(file))) {
            return Fact.none("");
        }
        Matcher m = MODULE_INFO.matcher(new Script(read(dir.resolve(file))).code);
        return m.find() ? new Fact(m.group(1), file, null) : Fact.none("");
    }

    private static Detection maven(Path dir, Fact defaultName, Fact defaultJava) {
        Pom pom = new Pom(read(dir.resolve("pom.xml")));
        Detection d = new Detection(BuildMode.MAVEN, false, null, pomName(pom, "pom.xml", defaultName),
                pomJava(pom, "pom.xml", defaultJava), pomModule(dir, "", pom, "pom.xml"));
        d.buildFiles.add("pom.xml");
        for (String module : pom.all("project/modules/module")) {
            if (module.contains("${")) {
                d.membersProblem = "the module " + module + " in pom.xml is computed";
                d.members.clear();
                return d;
            }
            String m = module.replaceAll("/+$", "").replaceFirst("^\\./", "");
            Path memberPom = dir.resolve(m).resolve("pom.xml");
            Fact name = named(m.substring(m.lastIndexOf('/') + 1), "the directory name");
            Fact java = d.java;
            Fact mod = moduleInfo(dir, m + "/");
            if (Files.isRegularFile(memberPom)) {
                Pom p = new Pom(read(memberPom));
                name = pomName(p, m + "/pom.xml", name);
                java = pomJava(p, m + "/pom.xml", d.java);
                mod = pomModule(dir, m + "/", p, m + "/pom.xml");
                d.buildFiles.add(m + "/pom.xml");
            }
            d.members.add(new Member(m, name, java, mod));
        }
        return d;
    }

    private static Fact pomName(Pom pom, String file, Fact otherwise) {
        String artifact = pom.get("project/artifactId");
        if (artifact == null) {
            return otherwise;
        }
        return artifact.contains("${")
                ? new Fact(otherwise.value(), otherwise.source(), "<artifactId>" + artifact + "</artifactId> in " + file)
                : named(artifact, "<artifactId> in " + file);
    }

    private static Fact pomJava(Pom pom, String file, Fact otherwise) {
        String release = pom.get("project/properties/maven.compiler.release");
        String element = "<maven.compiler.release>";
        if (release == null) {
            release = pom.find("project/build/", "/configuration/release");
            element = "<release>";
        }
        if (release == null) {
            return otherwise;
        }
        return release.matches("\\d+")
                ? new Fact(release, element + " in " + file, null)
                : new Fact(otherwise.value(), otherwise.source(), element + release + " in " + file);
    }

    private static Fact pomModule(Path dir, String prefix, Pom pom, String file) {
        Fact info = moduleInfo(dir, prefix);
        if (info.value() != null) {
            return info;
        }
        String automatic = pom.find("project/build/", "/Automatic-Module-Name");
        if (automatic == null) {
            return info;
        }
        return automatic.contains("${")
                ? new Fact(null, "", "Automatic-Module-Name " + automatic + " in " + file)
                : new Fact(automatic, "Automatic-Module-Name in " + file, null);
    }

    /** A fact for a package name taken from {@code literal}, made valid when it is not. */
    private static Fact named(String literal, String source) {
        String valid = packageName(literal);
        return new Fact(valid, valid.equals(literal) ? source : source + " (\"" + literal + "\", made a valid package name)", null);
    }

    /** {@code text} as a package name: lowercase letters, digits and {@code -}, starting with a letter. */
    static String packageName(String text) {
        String name = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "-").replaceAll("^[^a-z]+", "")
                .replaceAll("-+$", "");
        return name.isEmpty() ? "app" : name;
    }

    /**
     * The text of {@code file}, or an empty string when it does not exist. A file that exists
     * but cannot be read as UTF-8 fails the command: it is never taken for an empty one, which
     * an edit would then replace.
     */
    static String read(Path file) {
        if (!Files.exists(file)) {
            return "";
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new IngotException(file + " is not UTF-8 text, so ingot init neither reads nor edits it. Convert it to UTF-8,"
                    + " or make the setup by hand (docs/first-use.md)", e);
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }
}
