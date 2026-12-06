package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.lang.module.FindException;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * How a module of the project compiles against its compile class path (ING-110): the jars its
 * descriptor requires, by module name and transitively through the descriptors of explicit
 * modules, go on the module path; every other jar stays on the class path, which the automatic
 * modules among them read. So a jar the module does not require cannot break its compile: two
 * jars with one automatic name ({@code util-1.0.0.jar} of two packages named {@code util}), a
 * file name that is no module name, or a package split between two automatic modules.
 *
 * @param modules the module path, in class path order
 * @param classpath the rest, in class path order
 * @param names the module name of each jar that has one, for messages
 */
record ModulePath(List<Path> modules, List<Path> classpath, Map<String, List<Path>> names) {
    /** javac's errors for a package of a jar the module does not read; possessive, so no backtracking. */
    private static final Pattern UNREAD = Pattern.compile("package (\\S++) is (?:not visible|declared in the unnamed module)");
    private static final Set<String> MODIFIERS = Set.of("transitive", "static");

    /** Splits {@code entries} for the module whose {@code module-info.java} is {@code descriptor}. */
    static ModulePath of(Path descriptor, List<Path> entries) {
        Map<String, List<Path>> names = new LinkedHashMap<>();
        Map<Path, ModuleDescriptor> descriptors = new HashMap<>();
        for (Path entry : entries) {
            if (!Files.isRegularFile(entry)) {
                continue;
            }
            try {
                Set<ModuleReference> found = ModuleFinder.of(entry).findAll();
                if (found.size() == 1) {
                    ModuleDescriptor d = found.iterator().next().descriptor();
                    descriptors.put(entry, d);
                    names.computeIfAbsent(d.name(), n -> new ArrayList<>()).add(entry);
                }
            } catch (FindException e) {
                // A jar without a module name (a file name that is no module name): the class path only.
            }
        }
        Set<Path> required = new HashSet<>();
        Set<String> seen = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(requires(read(descriptor)));
        while (!queue.isEmpty()) {
            String name = queue.poll();
            List<Path> jars = names.get(name);
            if (!seen.add(name) || jars == null) {
                continue;
            }
            if (jars.size() > 1) {
                throw new IngotException("two jars of the compile class path are the module " + name + ": "
                        + String.join(", ", jars.stream().map(Path::toString).toList()) + ". A jar is named by its module-info.class,"
                        + " its Automatic-Module-Name or, without either, its file name; give a git package its own name with"
                        + " [package] module, which Ingot writes as its Automatic-Module-Name (docs/standalone.md#modules)");
            }
            Path jar = jars.get(0);
            required.add(jar);
            ModuleDescriptor d = descriptors.get(jar);
            if (!d.isAutomatic()) {
                for (ModuleDescriptor.Requires r : d.requires()) {
                    if (!r.modifiers().contains(ModuleDescriptor.Requires.Modifier.STATIC)) {
                        queue.add(r.name());
                    }
                }
            }
        }
        List<Path> modules = new ArrayList<>();
        List<Path> classpath = new ArrayList<>();
        for (Path entry : entries) {
            (required.contains(entry) ? modules : classpath).add(entry);
        }
        return new ModulePath(modules, classpath, names);
    }

    /**
     * A note for javac's errors of a module compile that a dependency's name explains, or an
     * empty string: a required module that is not there, a package two modules hold, or a
     * package of a jar on the class path, which the module does not read until it requires it.
     */
    String hint(List<String> errors) {
        StringBuilder out = new StringBuilder();
        boolean missing = errors.stream().anyMatch(e -> e.contains("module not found:"));
        boolean split = errors.stream().anyMatch(e -> e.contains("reads package") && e.contains("from both"));
        if (missing || split) {
            String known = names.isEmpty() ? "none" : String.join(", ", new TreeSet<>(names.keySet()));
            out.append("\nnote: a module requires its dependencies by module name: a jar's module-info.class, its")
                    .append(" Automatic-Module-Name or, without either, its file name. The jars of the compile class path are the")
                    .append(" modules ").append(known).append('.')
                    .append(split ? " Two of the modules the descriptor reaches hold the same package; require only one of them." : "")
                    .append(" A git package is named by [package] module (docs/standalone.md#modules).");
        }
        Set<String> packages = new TreeSet<>();
        for (String e : errors) {
            Matcher m = UNREAD.matcher(e);
            while (m.find()) {
                packages.add(m.group(1));
            }
        }
        for (String pkg : packages) {
            Path jar = holder(pkg);
            if (jar == null) {
                continue;
            }
            String name = nameOf(jar);
            out.append("\nnote: package ").append(pkg).append(" is in ").append(jar.getFileName());
            if (name == null) {
                out.append(", which has no module name, so a module cannot require it; a git package gets one with")
                        .append(" [package] module (docs/standalone.md#modules).");
            } else {
                out.append(", the automatic module ").append(name).append(": add requires ").append(name)
                        .append("; to module-info.java.");
            }
        }
        return out.toString();
    }

    /** The jar of the class path that holds a class of {@code pkg} directly, or null. */
    private Path holder(String pkg) {
        String dir = pkg.replace('.', '/') + "/";
        for (Path jar : classpath) {
            if (!Files.isRegularFile(jar)) {
                continue;
            }
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                boolean holds = zip.stream().map(ZipEntry::getName)
                        .anyMatch(n -> n.startsWith(dir) && n.endsWith(".class") && n.indexOf('/', dir.length()) < 0);
                if (holds) {
                    return jar;
                }
            } catch (IOException e) {
                // Not a jar: javac reported it already.
            }
        }
        return null;
    }

    private String nameOf(Path jar) {
        for (Map.Entry<String, List<Path>> e : names.entrySet()) {
            if (e.getValue().contains(jar)) {
                return e.getKey();
            }
        }
        return null;
    }

    /**
     * The module names a {@code module-info.java} requires, comments and literals aside: each
     * {@code requires}, its {@code transitive} and {@code static} modifiers, and a dotted name up
     * to the {@code ;}. Read token by token, in linear time whatever the input.
     */
    static List<String> requires(String source) {
        List<String> tokens = tokens(code(source));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            if (!tokens.get(i).equals("requires") || i > 0 && tokens.get(i - 1).equals(".")) {
                continue;
            }
            int j = i + 1;
            while (j + 1 < tokens.size() && MODIFIERS.contains(tokens.get(j)) && !tokens.get(j + 1).equals(";")) {
                j++;
            }
            StringBuilder name = new StringBuilder();
            while (j < tokens.size() && (identifier(tokens.get(j)) || tokens.get(j).equals("."))) {
                name.append(tokens.get(j));
                j++;
            }
            if (j < tokens.size() && tokens.get(j).equals(";") && name.length() > 0 && identifier(name.substring(0, 1))) {
                out.add(name.toString());
            }
            i = j - 1;
        }
        return out;
    }

    private static boolean identifier(String token) {
        return Character.isJavaIdentifierStart(token.charAt(0));
    }

    /** Identifiers, and every other character that is not white space, one token each. */
    private static List<String> tokens(String code) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < code.length()) {
            char c = code.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < code.length() && Character.isJavaIdentifierPart(code.charAt(j))) {
                    j++;
                }
                out.add(code.substring(i, j));
                i = j;
            } else {
                out.add(String.valueOf(c));
                i++;
            }
        }
        return out;
    }

    /** {@code source} with comments and string and character literals blanked. */
    private static String code(String source) {
        StringBuilder sb = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
                sb.append(' ');
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < source.length() && source.charAt(j) != c) {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                i = j + 1;
                sb.append(' ');
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    private static String read(Path descriptor) {
        try {
            return Files.readString(descriptor, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot read " + descriptor + ": " + e.getMessage(), e);
        }
    }

    /**
     * Fails unless {@code descriptor} is {@code <root>/src/main/java/module-info.java} and that
     * directory holds no link: a module's sources are read through the source path, which the
     * fingerprint does not cover beyond the files it hashes, and Ingot does not follow links.
     */
    static void requireLayout(Path root, Path descriptor) {
        Path sources = root.resolve("src").resolve("main").resolve("java");
        if (!descriptor.toAbsolutePath().normalize().equals(sources.resolve("module-info.java").toAbsolutePath().normalize())) {
            throw new IngotException(shown(root, descriptor) + " is a module descriptor outside its place: Ingot compiles only"
                    + " src/main/java/module-info.java, the descriptor of the package's own sources (docs/standalone.md#modules)");
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(sources)) {
            for (Path p : walk.toList()) {
                if (Files.isSymbolicLink(p)) {
                    throw new IngotException(shown(root, p) + " is a link. A module compiles its sources through the source path,"
                            + " and Ingot does not follow links there; put the file itself in src/main/java");
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new IngotException("cannot read " + sources + ": " + e.getMessage(), e);
        }
    }

    private static String shown(Path root, Path p) {
        Path a = root.toAbsolutePath().normalize();
        Path b = p.toAbsolutePath().normalize();
        return (b.startsWith(a) ? a.relativize(b).toString() : b.toString()).replace('\\', '/');
    }
}
