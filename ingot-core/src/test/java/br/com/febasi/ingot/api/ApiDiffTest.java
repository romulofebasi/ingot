package br.com.febasi.ingot.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-51: every classification rule (docs/release.md#rules) on real class files. A base library
 * is compiled with javac, and each case compiles it again with one change; the diff of the two
 * class directories must hold the case's rule for the case's subject and require exactly the
 * rule's level, so a stray major entry in a minor case fails too.
 */
class ApiDiffTest {
    @TempDir
    static Path tmp;

    private static final Map<String, String> BASE = new LinkedHashMap<>();

    static {
        BASE.put("lib/Shape.java", """
                package lib;
                public class Shape {
                    public static final int SIDES = 4;
                    public int count;
                    public static int total;
                    public Shape() {}
                    public String describe(String prefix) { return prefix; }
                    public void paint(String... colors) {}
                    public void scale(int[] factors) {}
                    public void move() {}
                    public static void reset() {}
                    public java.util.List<String> names() { return null; }
                    protected void hook() {}
                    public final void fixed() {}
                    public void rotate() {}
                    public int area() { return 1; }
                    public void load() throws java.io.IOException {}
                }
                """);
        BASE.put("lib/Base.java", """
                package lib;
                public abstract class Base {
                    public abstract void run();
                    public void start() {}
                }
                """);
        BASE.put("lib/Plugin.java", """
                package lib;
                public interface Plugin {
                    void apply();
                    default void close() {}
                }
                """);
        BASE.put("lib/Color.java", "package lib;\npublic enum Color { RED, GREEN }\n");
        BASE.put("lib/Point.java", "package lib;\npublic record Point(int x, int y) {}\n");
        BASE.put("lib/Box.java", "package lib;\npublic class Box<T> { public T get() { return null; } }\n");
        BASE.put("lib/Leaf.java", "package lib;\npublic class Leaf {}\n");
        BASE.put("lib/Concrete.java", "package lib;\npublic class Concrete {}\n");
        BASE.put("lib/Open.java", "package lib;\npublic class Open {}\n");
        BASE.put("lib/Closed.java", "package lib;\npublic final class Closed {}\n");
        BASE.put("lib/Kind.java", "package lib;\npublic class Kind {}\n");
        BASE.put("lib/Gone.java", "package lib;\npublic class Gone {}\n");
        BASE.put("lib/Child.java", "package lib;\npublic class Child extends Shape implements java.io.Serializable {}\n");
        BASE.put("lib/Outer.java", """
                package lib;
                public class Outer {
                    public static class Inner {}
                    protected static class Guarded {}
                }
                """);
        BASE.put("lib/Hidden.java", "package lib;\nclass Hidden { public void secret() {} }\n");
        BASE.put("lib/Sealed.java", "package lib;\npublic final class Sealed { protected void inner() {} }\n");
        BASE.put("lib/Choice.java", """
                package lib;
                public sealed interface Choice permits Choice.Yes, Choice.No {
                    record Yes() implements Choice {}
                    record No() implements Choice {}
                }
                """);
        BASE.put("lib/Other.java", "package lib;\npublic interface Other { void other(); }\n");
        BASE.put("lib/Failure.java", "package lib;\npublic class Failure extends Exception {}\n");
        BASE.put("lib/Oops.java", "package lib;\npublic class Oops extends RuntimeException {}\n");
    }

    /** One rule's case: an edit of the base, and the subject the entry must name. */
    private record Case(ApiRule rule, String subject, String file, UnaryOperator<String> edit) {}

    private static Case edit(ApiRule rule, String subject, String file, String from, String to) {
        return new Case(rule, subject, file, s -> {
            if (!s.contains(from)) {
                throw new IllegalStateException(file + " has no \"" + from + "\"");
            }
            return s.replace(from, to);
        });
    }

    private static Case replace(ApiRule rule, String subject, String file, String content) {
        return new Case(rule, subject, file, s -> content);
    }

    private static final List<Case> CASES = List.of(
            replace(ApiRule.TYPE_REMOVED, "lib.Gone", "lib/Gone.java", null),
            edit(ApiRule.TYPE_VISIBILITY_NARROWED, "lib.Outer$Inner", "lib/Outer.java", "public static class Inner", "protected static class Inner"),
            replace(ApiRule.TYPE_KIND_CHANGED, "lib.Kind", "lib/Kind.java", "package lib;\npublic interface Kind {}\n"),
            edit(ApiRule.TYPE_MADE_FINAL, "lib.Leaf", "lib/Leaf.java", "public class", "public final class"),
            edit(ApiRule.TYPE_MADE_ABSTRACT, "lib.Concrete", "lib/Concrete.java", "public class", "public abstract class"),
            replace(ApiRule.TYPE_MADE_SEALED, "lib.Open", "lib/Open.java",
                    "package lib;\npublic sealed class Open permits OpenChild {}\nfinal class OpenChild extends Open {}\n"),
            edit(ApiRule.SUPERTYPE_REMOVED, "lib.Child", "lib/Child.java", " implements java.io.Serializable", ""),
            edit(ApiRule.TYPE_GENERICS_CHANGED, "lib.Box", "lib/Box.java", "Box<T>", "Box<T, U>"),
            edit(ApiRule.FIELD_REMOVED, "lib.Shape#count", "lib/Shape.java", "public int count;", ""),
            edit(ApiRule.FIELD_TYPE_CHANGED, "lib.Shape#total", "lib/Shape.java", "static int total", "static long total"),
            edit(ApiRule.CONSTANT_VALUE_CHANGED, "lib.Shape#SIDES", "lib/Shape.java", "SIDES = 4", "SIDES = 5"),
            edit(ApiRule.METHOD_REMOVED, "lib.Shape#describe(java.lang.String)", "lib/Shape.java",
                    "public String describe(String prefix) { return prefix; }", ""),
            edit(ApiRule.METHOD_MADE_ABSTRACT, "lib.Base#start()", "lib/Base.java", "public void start() {}", "public abstract void start();"),
            edit(ApiRule.METHOD_GENERICS_CHANGED, "lib.Shape#names()", "lib/Shape.java", "List<String> names", "List<Integer> names"),
            edit(ApiRule.VARARGS_REMOVED, "lib.Shape#paint(java.lang.String[])", "lib/Shape.java", "String... colors", "String[] colors"),
            edit(ApiRule.MEMBER_VISIBILITY_NARROWED, "lib.Shape#rotate()", "lib/Shape.java", "public void rotate", "protected void rotate"),
            edit(ApiRule.MEMBER_MADE_FINAL, "lib.Shape#move()", "lib/Shape.java", "public void move", "public final void move"),
            edit(ApiRule.MEMBER_STATIC_CHANGED, "lib.Shape#reset()", "lib/Shape.java", "public static void reset", "public void reset"),
            edit(ApiRule.ABSTRACT_METHOD_ADDED, "lib.Plugin#reload()", "lib/Plugin.java", "void apply();", "void apply();\n    void reload();"),
            edit(ApiRule.ENUM_CONSTANT_REMOVED, "lib.Color#GREEN", "lib/Color.java", "RED, GREEN", "RED"),
            edit(ApiRule.RECORD_COMPONENTS_CHANGED, "lib.Point", "lib/Point.java", "int x, int y", "int x, int y, int z"),
            replace(ApiRule.TYPE_ADDED, "lib.Fresh", "lib/Fresh.java", "package lib;\npublic class Fresh {}\n"),
            edit(ApiRule.TYPE_VISIBILITY_WIDENED, "lib.Outer$Guarded", "lib/Outer.java", "protected static class Guarded", "public static class Guarded"),
            edit(ApiRule.TYPE_MODIFIER_RELAXED, "lib.Closed", "lib/Closed.java", "public final class", "public class"),
            edit(ApiRule.SUPERTYPE_ADDED, "lib.Child", "lib/Child.java", "java.io.Serializable", "java.io.Serializable, Cloneable"),
            edit(ApiRule.FIELD_ADDED, "lib.Shape#width", "lib/Shape.java", "public int count;", "public int count;\n    public int width;"),
            edit(ApiRule.METHOD_ADDED, "lib.Shape#erase()", "lib/Shape.java", "public void rotate() {}", "public void rotate() {}\n    public void erase() {}"),
            edit(ApiRule.DEFAULT_METHOD_ADDED, "lib.Plugin#reset()", "lib/Plugin.java", "default void close() {}",
                    "default void close() {}\n    default void reset() {}"),
            edit(ApiRule.ENUM_CONSTANT_ADDED, "lib.Color#BLUE", "lib/Color.java", "RED, GREEN", "RED, GREEN, BLUE"),
            edit(ApiRule.VARARGS_ADDED, "lib.Shape#scale(int[])", "lib/Shape.java", "int[] factors", "int... factors"),
            edit(ApiRule.MEMBER_VISIBILITY_WIDENED, "lib.Shape#hook()", "lib/Shape.java", "protected void hook", "public void hook"),
            edit(ApiRule.MEMBER_MODIFIER_RELAXED, "lib.Shape#fixed()", "lib/Shape.java", "public final void fixed", "public void fixed"),
            edit(ApiRule.THROWS_CHANGED, "lib.Shape#load()", "lib/Shape.java", "throws java.io.IOException",
                    "throws java.io.IOException, java.util.concurrent.TimeoutException"),
            edit(ApiRule.PERMITTED_SUBCLASS_ADDED, "lib.Choice", "lib/Choice.java", "permits Choice.Yes, Choice.No {",
                    "permits Choice.Yes, Choice.No, Choice.Maybe {\n    record Maybe() implements Choice {}"));

    private static ApiSurface base;

    @BeforeAll
    static void compileBase() {
        base = surface("base", BASE);
    }

    /** Compiles {@code sources} (path to text) into a fresh directory and reads its API. */
    static ApiSurface surface(String name, Map<String, String> sources) {
        try {
            Path src = Files.createDirectories(tmp.resolve(name).resolve("src"));
            Path classes = Files.createDirectories(tmp.resolve(name).resolve("classes"));
            List<String> args = new ArrayList<>(List.of("--release", "25", "-proc:none", "-d", classes.toString()));
            for (Map.Entry<String, String> s : sources.entrySet()) {
                Path f = src.resolve(s.getKey());
                Files.createDirectories(f.getParent());
                Files.writeString(f, s.getValue());
                args.add(f.toString());
            }
            if (ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)) != 0) {
                throw new IllegalStateException(name + " does not compile");
            }
            return ApiSurface.read(classes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ApiDiff diff(String name, Map<String, String> changed) {
        return ApiDiff.compare(base, surface(name, changed));
    }

    private static Map<String, String> apply(Case c) {
        Map<String, String> sources = new LinkedHashMap<>(BASE);
        String edited = c.edit().apply(sources.get(c.file()));
        if (edited == null) {
            sources.remove(c.file());
        } else {
            sources.put(c.file(), edited);
        }
        return sources;
    }

    @Test
    void everyRuleHasACaseThatProducesIt() {
        Set<ApiRule> covered = EnumSet.noneOf(ApiRule.class);
        List<String> failures = new ArrayList<>();
        for (Case c : CASES) {
            ApiDiff d = diff(c.rule().id(), apply(c));
            boolean found = d.changes().stream().anyMatch(ch -> ch.rule() == c.rule() && ch.subject().equals(c.subject()));
            if (!found) {
                failures.add(c.rule().id() + ": no entry for " + c.subject() + " in " + d.changes());
            } else if (d.required() != c.rule().level()) {
                failures.add(c.rule().id() + ": requires " + d.required().id() + " instead of " + c.rule().level().id() + ": " + d.changes());
            } else {
                covered.add(c.rule());
            }
        }
        assertEquals(List.of(), failures);
        assertEquals(EnumSet.allOf(ApiRule.class), covered, "every rule of the table has a case");
    }

    @Test
    void identicalClassesArePatch() {
        ApiDiff d = diff("same", BASE);
        assertEquals(List.of(), d.changes());
        assertEquals(Bump.PATCH, d.required());
    }

    @Test
    void bodiesAndPackagePrivateCodeAreNotApi() {
        Map<String, String> changed = new LinkedHashMap<>(BASE);
        changed.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("return prefix;", "return prefix + \"!\";"));
        changed.put("lib/Hidden.java", "package lib;\nclass Hidden { void other() { Runnable r = new Runnable() { public void run() {} }; } }\n");
        changed.put("lib/Sealed.java", "package lib;\npublic final class Sealed { protected void renamed() {} }\n");
        assertEquals(List.of(), diff("bodies", changed).changes());
    }

    @Test
    void aMethodMovedToAPackagePrivateSuperclassIsStillThere() {
        Map<String, String> changed = new LinkedHashMap<>(BASE);
        changed.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("public class Shape {", "public class Shape extends AbstractShape {")
                .replace("public String describe(String prefix) { return prefix; }", ""));
        changed.put("lib/AbstractShape.java", "package lib;\nabstract class AbstractShape { public String describe(String p) { return p; } }\n");
        assertEquals(List.of(), diff("pulled-up", changed).changes());
    }

    @Test
    void theExactDiffOfAMixedChangeNamesEveryEntryOnceOnItsDeclaringType() {
        Map<String, String> changed = new LinkedHashMap<>(BASE);
        changed.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("public int area() { return 1; }", "public long area() { return 1; }"));
        changed.put("lib/Color.java", "package lib;\npublic enum Color { RED, GREEN, BLUE }\n");
        List<String> lines = diff("mixed", changed).changes().stream().map(ApiChange::text).toList();
        assertEquals(List.of(
                "minor  enum-constant-added         lib.Color#BLUE",
                "major  method-removed              lib.Shape#area(): returned int",
                "minor  method-added                lib.Shape#area(): returns long"), lines);
    }

    private static List<String> subjects(ApiDiff d, ApiRule rule) {
        return d.changes().stream().filter(c -> c.rule() == rule).map(ApiChange::subject).toList();
    }

    @Test
    void aNewSupertypeOfAnImplementableTypeAddsItsAbstractMethods() {
        Map<String, String> api = new LinkedHashMap<>(BASE);
        api.put("lib/Plugin.java", BASE.get("lib/Plugin.java").replace("public interface Plugin {", "public interface Plugin extends Other {"));
        ApiDiff d = diff("plugin-extends-other", api);
        assertEquals(List.of("lib.Plugin#other()"), subjects(d, ApiRule.ABSTRACT_METHOD_ADDED), d.changes().toString());
        assertEquals(Bump.MAJOR, d.required());

        Map<String, String> external = new LinkedHashMap<>(BASE);
        external.put("lib/Plugin.java", BASE.get("lib/Plugin.java").replace("public interface Plugin {", "public interface Plugin extends Comparable<Plugin> {"));
        ApiDiff e = diff("plugin-comparable", external);
        assertEquals(List.of("lib.Plugin#compareTo(java.lang.Object)"), subjects(e, ApiRule.ABSTRACT_METHOD_ADDED), e.changes().toString());
        assertEquals(Bump.MAJOR, e.required());

        // Comparator redeclares equals(Object), which every implementation already has from Object.
        Map<String, String> comparator = new LinkedHashMap<>(BASE);
        comparator.put("lib/Plugin.java", BASE.get("lib/Plugin.java").replace("public interface Plugin {",
                "public interface Plugin extends java.util.Comparator<String> {"));
        ApiDiff c = diff("plugin-comparator", comparator);
        assertEquals(List.of("lib.Plugin#compare(java.lang.Object, java.lang.Object)"), subjects(c, ApiRule.ABSTRACT_METHOD_ADDED),
                c.changes().toString());

        // A supertype without abstract methods, and one added to a type nobody outside can extend, stay minor.
        Map<String, String> marker = new LinkedHashMap<>(BASE);
        marker.put("lib/Plugin.java", BASE.get("lib/Plugin.java").replace("public interface Plugin {", "public interface Plugin extends java.io.Serializable {"));
        marker.put("lib/Sealed.java", "package lib;\npublic final class Sealed implements Comparable<Sealed> { protected void inner() {}"
                + " public int compareTo(Sealed o) { return 0; } }\n");
        ApiDiff m = diff("plugin-serializable", marker);
        assertEquals(Bump.MINOR, m.required(), m.changes().toString());
    }

    @Test
    void onlyCheckedExceptionsCallersMustHandleCount() {
        Map<String, String> unchecked = new LinkedHashMap<>(BASE);
        unchecked.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("throws java.io.IOException", "throws java.io.IOException, IllegalStateException, lib.Oops"));
        assertEquals(List.of(), diff("throws-unchecked", unchecked).changes());

        Map<String, String> narrower = new LinkedHashMap<>(BASE);
        narrower.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("throws java.io.IOException", "throws java.io.FileNotFoundException"));
        assertEquals(List.of(), diff("throws-narrower", narrower).changes(), "a catch of IOException still compiles");

        Map<String, String> removed = new LinkedHashMap<>(BASE);
        removed.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("throws java.io.IOException", ""));
        assertEquals(List.of("lib.Shape#load()"), subjects(diff("throws-removed", removed), ApiRule.THROWS_CHANGED), "a catch of it no longer compiles");

        Map<String, String> own = new LinkedHashMap<>(BASE);
        own.put("lib/Shape.java", BASE.get("lib/Shape.java").replace("throws java.io.IOException", "throws java.io.IOException, lib.Failure"));
        assertEquals(List.of("lib.Shape#load()"), subjects(diff("throws-own", own), ApiRule.THROWS_CHANGED), "an exception of the jar that extends Exception is checked");
    }

    @Test
    void onlyExportedPackagesAreApiWhenThereIsAModule() {
        Map<String, String> modular = new LinkedHashMap<>(BASE);
        modular.put("module-info.java", "module lib { exports lib; }\n");
        modular.put("lib/internal/Impl.java", "package lib.internal;\npublic class Impl { public void a() {} }\n");
        ApiSurface before = surface("module-before", modular);
        assertTrue(before.types().contains("lib.Shape"));
        assertTrue(!before.types().contains("lib.internal.Impl"), "an unexported package is not API");
        Map<String, String> changed = new LinkedHashMap<>(modular);
        changed.put("lib/internal/Impl.java", "package lib.internal;\npublic class Impl { public void b() {} }\n");
        assertEquals(List.of(), ApiDiff.compare(before, surface("module-after", changed)).changes());
        Map<String, String> closed = new LinkedHashMap<>(modular);
        closed.put("module-info.java", "module lib { }\n");
        ApiDiff d = ApiDiff.compare(before, surface("module-closed", closed));
        assertTrue(d.changes().stream().anyMatch(c -> c.rule() == ApiRule.TYPE_REMOVED && c.type().equals("lib.Shape")), d.changes().toString());
    }

    @Test
    void annotationElementsWithADefaultAreAdditions() {
        Map<String, String> before = new LinkedHashMap<>(BASE);
        before.put("lib/Marker.java", "package lib;\npublic @interface Marker { String value() default \"\"; }\n");
        ApiSurface a = surface("annotation-before", before);
        Map<String, String> withDefault = new LinkedHashMap<>(before);
        withDefault.put("lib/Marker.java", "package lib;\npublic @interface Marker { String value() default \"\"; int level() default 0; }\n");
        assertEquals(Bump.MINOR, ApiDiff.compare(a, surface("annotation-default", withDefault)).required());
        Map<String, String> without = new LinkedHashMap<>(before);
        without.put("lib/Marker.java", "package lib;\npublic @interface Marker { String value() default \"\"; int level(); }\n");
        ApiDiff d = ApiDiff.compare(a, surface("annotation-required", without));
        assertEquals(List.of(ApiRule.ABSTRACT_METHOD_ADDED), d.changes().stream().map(ApiChange::rule).toList());
    }
}
