package br.com.febasi.ingot.api;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.ModuleExportInfo;
import java.lang.classfile.attribute.RecordComponentInfo;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.constant.ConstantDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The public API of a package, read from its compiled classes with the JDK's class-file API
 * ({@code java.lang.classfile}, ADR-0005) (ING-51, ADR-0021, docs/release.md#the-api-model).
 *
 * <p>A type is part of the API when it is a class, interface, enum, record or annotation
 * interface that code outside the package can name: public, or a public or protected member type
 * of an API type (protected only when the enclosing type can be extended), never local or
 * anonymous, and, when the classes hold a {@code module-info.class}, in a package the module
 * exports without a qualification. Its API members are its public fields, methods and
 * constructors, and its protected ones when it can be extended; inherited members count, so a
 * method moved to a superclass, even a package-private one, is not a removal. Synthetic and bridge
 * members are skipped, and so are annotations: they are metadata, not linkage.
 */
public final class ApiSurface {
    /** What kind of type a class file declares. */
    public enum Kind {
        CLASS, INTERFACE, ENUM, RECORD, ANNOTATION;

        public String id() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** Declared access, ordered from the least to the most accessible. */
    public enum Access {
        PRIVATE, PACKAGE, PROTECTED, PUBLIC;

        public String id() {
            return this == PACKAGE ? "package-private" : name().toLowerCase(java.util.Locale.ROOT);
        }

        static Access of(int flags) {
            if ((flags & ClassFile.ACC_PUBLIC) != 0) {
                return PUBLIC;
            }
            if ((flags & ClassFile.ACC_PROTECTED) != 0) {
                return PROTECTED;
            }
            return (flags & ClassFile.ACC_PRIVATE) != 0 ? PRIVATE : PACKAGE;
        }
    }

    /**
     * A field.
     *
     * @param descriptor its erased type, as a Java type name
     * @param signature its generic type signature, or {@code null}
     * @param constant the value of a constant variable ({@code ConstantValue}), as Java source writes it, or {@code null}
     * @param enumConstant whether it is a constant of its enum
     * @param owner the binary name of the type that declares it
     */
    public record Field(String name, String descriptor, String signature, Access access, boolean isStatic, boolean isFinal,
            String constant, boolean enumConstant, String owner) {}

    /**
     * A method or constructor ({@code <init>}).
     *
     * @param descriptor the JVM method descriptor, which together with the name identifies it at link time
     * @param signature its generic signature, or {@code null}
     * @param isAbstract abstract; for an element of an annotation interface, an element without a default
     * @param exceptions the binary names of the exceptions its {@code throws} clause declares ({@code Exceptions}), sorted
     * @param owner the binary name of the type that declares it
     */
    public record Method(String name, String descriptor, String signature, Access access, boolean isStatic, boolean isFinal,
            boolean isAbstract, boolean varargs, List<String> exceptions, String owner) {
        /** {@code name(java.lang.String, int[])}: how the diff names it. */
        public String display() {
            return name + "(" + String.join(", ", parameters(descriptor)) + ")";
        }

        /** The return type as a Java type name. */
        public String returns() {
            return javaType(descriptor.substring(descriptor.indexOf(')') + 1), new int[] {0});
        }
    }

    /**
     * A class file's type, API or not: non-API types matter as supertypes whose members an API
     * type inherits.
     *
     * @param name its binary name ({@code com.acme.Outer$Inner})
     * @param access for a member type, its declared access from {@code InnerClasses}
     * @param outer the binary name of the enclosing type of a member type, or {@code null}
     * @param local a local or anonymous class
     * @param permits the permitted subclasses of a sealed type; empty when it is not sealed
     * @param recordComponents {@code name type} of each component of a record, in order
     */
    public record Type(String name, Kind kind, Access access, boolean isFinal, boolean isAbstract, boolean isStatic,
            List<String> permits, String superclass, List<String> interfaces, String signature, List<Field> fields,
            List<Method> methods, List<String> recordComponents, String outer, boolean local) {
        public boolean sealed() {
            return !permits.isEmpty();
        }

        /** Whether code outside the package can extend it: never an enum, a record or a final class. */
        boolean finalish() {
            return isFinal || kind == Kind.ENUM || kind == Kind.RECORD;
        }

        String pkg() {
            int dot = name.lastIndexOf('.');
            return dot < 0 ? "" : name.substring(0, dot);
        }
    }

    private final Map<String, Type> all;
    /** The packages {@code module-info.class} exports to everyone, or {@code null} without one. */
    private final Set<String> exported;
    private final Map<String, Boolean> api = new HashMap<>();

    private ApiSurface(Map<String, Type> all, Set<String> exported) {
        this.all = all;
        this.exported = exported;
    }

    /** Reads every class of a jar, or of a directory of classes. */
    public static ApiSurface read(Path classes) {
        Map<String, Type> all = new TreeMap<>();
        java.util.concurrent.atomic.AtomicReference<Set<String>> exported = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            if (Files.isDirectory(classes)) {
                try (Stream<Path> walk = Files.walk(classes)) {
                    for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                        String entry = classes.relativize(p).toString().replace('\\', '/');
                        if (wanted(entry)) {
                            parse(entry, Files.readAllBytes(p), all, exported);
                        }
                    }
                }
            } else if (Files.isRegularFile(classes)) {
                try (ZipFile zip = new ZipFile(classes.toFile())) {
                    for (ZipEntry e : Collections.list(zip.entries())) {
                        if (!e.isDirectory() && wanted(e.getName())) {
                            try (InputStream in = zip.getInputStream(e)) {
                                parse(e.getName(), in.readAllBytes(), all, exported);
                            }
                        }
                    }
                }
            } else {
                throw new IngotException(classes + " is neither a jar nor a directory of classes");
            }
        } catch (IOException e) {
            throw new IngotException("cannot read the classes in " + classes + ": " + e.getMessage(), e);
        }
        return new ApiSurface(all, exported.get());
    }

    /** Class files outside {@code META-INF} (multi-release variants are not read), {@code module-info} included. */
    private static boolean wanted(String entry) {
        return entry.endsWith(".class") && !entry.startsWith("META-INF/") && !entry.endsWith("package-info.class");
    }

    private static void parse(String entry, byte[] bytes, Map<String, Type> all,
            java.util.concurrent.atomic.AtomicReference<Set<String>> exported) {
        ClassModel cm;
        try {
            cm = ClassFile.of().parse(bytes);
        } catch (IllegalArgumentException e) {
            throw new IngotException(entry + " is not a valid class file: " + e.getMessage(), e);
        }
        if (cm.isModuleInfo()) {
            if (entry.equals("module-info.class")) {
                Set<String> packages = new TreeSet<>();
                cm.findAttribute(Attributes.module()).ifPresent(m -> {
                    for (ModuleExportInfo e : m.exports()) {
                        if (e.exportsTo().isEmpty()) {
                            packages.add(e.exportedPackage().name().stringValue().replace('/', '.'));
                        }
                    }
                });
                exported.set(packages);
            }
            return;
        }
        String name = binary(cm.thisClass().asInternalName());
        int flags = cm.flags().flagsMask();
        String outer = null;
        boolean local = false;
        for (InnerClassInfo inner : cm.findAttribute(Attributes.innerClasses()).map(a -> a.classes()).orElse(List.of())) {
            if (inner.innerClass().asInternalName().equals(cm.thisClass().asInternalName())) {
                flags = inner.flagsMask();
                outer = inner.outerClass().map(c -> binary(c.asInternalName())).orElse(null);
                local = outer == null || inner.innerName().isEmpty();
            }
        }
        Kind kind;
        if ((flags & ClassFile.ACC_ANNOTATION) != 0) {
            kind = Kind.ANNOTATION;
        } else if ((flags & ClassFile.ACC_INTERFACE) != 0) {
            kind = Kind.INTERFACE;
        } else if ((flags & ClassFile.ACC_ENUM) != 0) {
            kind = Kind.ENUM;
        } else if (cm.findAttribute(Attributes.record()).isPresent()) {
            kind = Kind.RECORD;
        } else {
            kind = Kind.CLASS;
        }
        List<String> permits = cm.findAttribute(Attributes.permittedSubclasses())
                .map(a -> a.permittedSubclasses().stream().map(c -> binary(c.asInternalName())).sorted().toList()).orElse(List.of());
        String superclass = cm.superclass().map(c -> binary(c.asInternalName())).orElse(null);
        List<String> interfaces = cm.interfaces().stream().map(c -> binary(c.asInternalName())).sorted().toList();
        String signature = cm.findAttribute(Attributes.signature()).map(s -> s.signature().stringValue()).orElse(null);
        List<Field> fields = new ArrayList<>();
        for (FieldModel f : cm.fields()) {
            int ff = f.flags().flagsMask();
            if ((ff & ClassFile.ACC_SYNTHETIC) != 0) {
                continue;
            }
            String descriptor = f.fieldType().stringValue();
            boolean isFinal = (ff & ClassFile.ACC_FINAL) != 0;
            String constant = isFinal ? f.findAttribute(Attributes.constantValue())
                    .map(c -> constant(c.constant().constantValue(), descriptor)).orElse(null) : null;
            fields.add(new Field(f.fieldName().stringValue(), javaType(descriptor, new int[] {0}),
                    f.findAttribute(Attributes.signature()).map(s -> s.signature().stringValue()).orElse(null), Access.of(ff),
                    (ff & ClassFile.ACC_STATIC) != 0, isFinal, constant, (ff & ClassFile.ACC_ENUM) != 0, name));
        }
        List<Method> methods = new ArrayList<>();
        for (MethodModel m : cm.methods()) {
            int mf = m.flags().flagsMask();
            String mname = m.methodName().stringValue();
            if ((mf & (ClassFile.ACC_SYNTHETIC | ClassFile.ACC_BRIDGE)) != 0 || mname.equals("<clinit>")) {
                continue;
            }
            boolean isAbstract = (mf & ClassFile.ACC_ABSTRACT) != 0;
            if (kind == Kind.ANNOTATION) {
                // An element with a default need not be given, so adding it breaks no annotation use.
                isAbstract = m.findAttribute(Attributes.annotationDefault()).isEmpty();
            }
            methods.add(new Method(mname, m.methodType().stringValue(),
                    m.findAttribute(Attributes.signature()).map(SignatureAttribute::signature).map(s -> s.stringValue()).orElse(null),
                    Access.of(mf), (mf & ClassFile.ACC_STATIC) != 0, (mf & ClassFile.ACC_FINAL) != 0, isAbstract,
                    (mf & ClassFile.ACC_VARARGS) != 0,
                    m.findAttribute(Attributes.exceptions()).map(x -> x.exceptions().stream().map(c -> binary(c.asInternalName()))
                            .sorted().toList()).orElse(List.of()),
                    name));
        }
        List<String> components = new ArrayList<>();
        cm.findAttribute(Attributes.record()).ifPresent(r -> {
            for (RecordComponentInfo c : r.components()) {
                String generic = c.findAttribute(Attributes.signature()).map(s -> " " + s.signature().stringValue()).orElse("");
                components.add(javaType(c.descriptor().stringValue(), new int[] {0}) + " " + c.name().stringValue() + generic);
            }
        });
        all.put(name, new Type(name, kind, Access.of(flags), (flags & ClassFile.ACC_FINAL) != 0,
                (flags & ClassFile.ACC_ABSTRACT) != 0, (flags & ClassFile.ACC_STATIC) != 0, permits, superclass, interfaces,
                signature, List.copyOf(fields), List.copyOf(methods), List.copyOf(components), outer, local));
    }

    // Queries ------------------------------------------------------------------------------------

    /** The binary names of the API types, sorted. */
    public SortedSet<String> types() {
        SortedSet<String> out = new TreeSet<>();
        for (String name : all.keySet()) {
            if (isApi(name)) {
                out.add(name);
            }
        }
        return out;
    }

    /** The type named {@code name}, API or not. */
    public Optional<Type> type(String name) {
        return Optional.ofNullable(all.get(name));
    }

    /** Whether {@code name} is a type of these classes that code outside its package can name. */
    public boolean isApi(String name) {
        Boolean known = api.get(name);
        if (known != null) {
            return known;
        }
        Type t = all.get(name);
        boolean result;
        if (t == null || t.local() || (exported != null && !exported.contains(t.pkg()))) {
            result = false;
        } else if (t.outer() == null) {
            result = t.access() == Access.PUBLIC;
        } else {
            Type outer = all.get(t.outer());
            result = outer != null && isApi(t.outer())
                    && (t.access() == Access.PUBLIC || (t.access() == Access.PROTECTED && !outer.finalish()));
        }
        api.put(name, result);
        return result;
    }

    /** Whether {@code m} of a type whose finality is {@code finalish} is reachable from outside the package. */
    private static boolean accessible(Access access, boolean finalish) {
        return access == Access.PUBLIC || (access == Access.PROTECTED && !finalish);
    }

    /**
     * The API fields of {@code type} by name: its own, then those it inherits from its
     * superclasses and superinterfaces among these classes, as the compiler finds them.
     */
    public Map<String, Field> fields(String type) {
        Type t = all.get(type);
        Map<String, Field> out = new TreeMap<>();
        collectFields(type, out, new HashSet<>());
        out.values().removeIf(f -> !accessible(f.access(), t.finalish()));
        return out;
    }

    private void collectFields(String name, Map<String, Field> out, Set<String> seen) {
        Type t = all.get(name);
        if (t == null || !seen.add(name)) {
            return;
        }
        for (Field f : t.fields()) {
            out.putIfAbsent(f.name(), f);
        }
        if (t.superclass() != null) {
            collectFields(t.superclass(), out, seen);
        }
        t.interfaces().forEach(i -> collectFields(i, out, seen));
    }

    /**
     * The API methods and constructors of {@code type} by {@code name + descriptor}: its own,
     * then the ones it inherits (constructors are not inherited, nor static methods of
     * interfaces). A concrete method found along the superclasses wins over an interface's abstract one.
     */
    public Map<String, Method> methods(String type) {
        Type t = all.get(type);
        Map<String, Method> out = new TreeMap<>();
        for (Method m : t.methods()) {
            out.put(m.name() + m.descriptor(), m);
        }
        inherit(t, out, new HashSet<>(Set.of(type)));
        out.values().removeIf(m -> !accessible(m.access(), t.finalish()));
        return out;
    }

    private void inherit(Type t, Map<String, Method> out, Set<String> seen) {
        List<String> supers = new ArrayList<>();
        if (t.superclass() != null) {
            supers.add(t.superclass());
        }
        supers.addAll(t.interfaces());
        for (String s : supers) {
            Type st = all.get(s);
            if (st == null || !seen.add(s)) {
                continue;
            }
            boolean fromInterface = st.kind() == Kind.INTERFACE || st.kind() == Kind.ANNOTATION;
            for (Method m : st.methods()) {
                if (m.name().equals("<init>") || m.access() == Access.PRIVATE || (fromInterface && m.isStatic())) {
                    continue;
                }
                String key = m.name() + m.descriptor();
                Method known = out.get(key);
                if (known == null || (known.isAbstract() && !m.isAbstract() && !known.owner().equals(t.name()))) {
                    out.put(key, m);
                }
            }
            inherit(st, out, seen);
        }
    }

    /**
     * Every supertype of {@code type} that callers can name: API types of these classes and types
     * from elsewhere (the JDK, dependencies), through any supertypes of these classes, API or not.
     * {@code java.lang.Object} is left out.
     */
    public Set<String> supertypes(String type) {
        Set<String> out = new TreeSet<>();
        supertypes(all.get(type), out, new HashSet<>());
        return out;
    }

    private void supertypes(Type t, Set<String> out, Set<String> seen) {
        List<String> supers = new ArrayList<>();
        if (t.superclass() != null) {
            supers.add(t.superclass());
        }
        supers.addAll(t.interfaces());
        for (String s : supers) {
            if (s.equals("java.lang.Object") || !seen.add(s)) {
                continue;
            }
            Type st = all.get(s);
            if (st == null) {
                out.add(s);
            } else {
                if (isApi(s)) {
                    out.add(s);
                }
                supertypes(st, out, seen);
            }
        }
    }

    // Types from elsewhere ------------------------------------------------------------------------

    /**
     * The superclasses of {@code name}, nearest first: through these classes, then through the
     * JDK that runs Ingot. Ends early at a class neither has (a dependency's), whose ancestry is
     * unknown; the last element is then that class.
     */
    List<String> superclasses(String name) {
        List<String> out = new ArrayList<>();
        String at = name;
        Set<String> seen = new HashSet<>();
        while (at != null && seen.add(at)) {
            Type t = all.get(at);
            if (t != null) {
                at = t.superclass();
                if (at != null) {
                    out.add(at);
                }
                continue;
            }
            Class<?> c = jdk(at).orElse(null);
            if (c == null) {
                return out;
            }
            for (Class<?> s = c.getSuperclass(); s != null; s = s.getSuperclass()) {
                out.add(s.getName());
            }
            return out;
        }
        return out;
    }

    /** Whether {@code sub} is {@code type} or extends it, as far as these classes and the JDK tell. */
    boolean extendsClass(String sub, String type) {
        return sub.equals(type) || superclasses(sub).contains(type);
    }

    /**
     * Whether {@code exception} is checked (JLS 11.1.1): not a {@code RuntimeException} or an
     * {@code Error}. An exception whose ancestry is unknown (from a dependency) counts as checked.
     */
    boolean checked(String exception) {
        List<String> chain = superclasses(exception);
        return !chain.contains("java.lang.RuntimeException") && !chain.contains("java.lang.Error")
                && !exception.equals("java.lang.RuntimeException") && !exception.equals("java.lang.Error");
    }

    /**
     * The public abstract methods of a supertype that is not one of these classes, by
     * {@code name + descriptor}, when the JDK that runs Ingot has it; empty when it does not (a
     * type of a dependency, whose methods are unknown).
     */
    Optional<Set<String>> externalAbstractMethods(String type) {
        return jdk(type).map(c -> {
            Set<String> out = new TreeSet<>();
            Set<String> fromObject = new HashSet<>();
            for (java.lang.reflect.Method m : Object.class.getMethods()) {
                fromObject.add(m.getName() + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString());
            }
            for (java.lang.reflect.Method m : c.getMethods()) {
                // An interface may redeclare equals or hashCode; every implementation has them from Object.
                if (java.lang.reflect.Modifier.isAbstract(m.getModifiers()) && !fromObject.contains(m.getName()
                        + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString())) {
                    out.add(m.getName() + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString());
                }
            }
            return out;
        });
    }

    /** {@code name} from the JDK's own modules, never initialized; empty when the JDK has no such class. */
    private static Optional<Class<?>> jdk(String name) {
        try {
            return Optional.of(Class.forName(name, false, ClassLoader.getPlatformClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }

    // Names --------------------------------------------------------------------------------------

    private static String binary(String internal) {
        return internal.replace('/', '.');
    }

    /** The Java type names of the parameters of a method descriptor. */
    static List<String> parameters(String descriptor) {
        List<String> out = new ArrayList<>();
        int[] at = {1};
        while (descriptor.charAt(at[0]) != ')') {
            out.add(javaType(descriptor, at));
        }
        return out;
    }

    /** The Java type name of the field descriptor at {@code at[0]}, advancing past it. */
    static String javaType(String d, int[] at) {
        int dims = 0;
        while (d.charAt(at[0]) == '[') {
            dims++;
            at[0]++;
        }
        char c = d.charAt(at[0]++);
        String base = switch (c) {
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'D' -> "double";
            case 'F' -> "float";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'S' -> "short";
            case 'Z' -> "boolean";
            case 'V' -> "void";
            case 'L' -> {
                int end = d.indexOf(';', at[0]);
                String n = binary(d.substring(at[0], end));
                at[0] = end + 1;
                yield n;
            }
            default -> throw new IllegalArgumentException("not a descriptor: " + d);
        };
        return base + "[]".repeat(dims);
    }

    /** A constant as Java source writes it: {@code 42}, {@code 42L}, {@code "text"}, {@code true}, {@code 'x'}. */
    private static String constant(ConstantDesc value, String descriptor) {
        return switch (descriptor) {
            case "Z" -> ((Integer) value) != 0 ? "true" : "false";
            case "C" -> "'" + escape(String.valueOf((char) ((Integer) value).intValue())) + "'";
            case "J" -> value + "L";
            case "F" -> value + "F";
            case "Ljava/lang/String;" -> "\"" + escape((String) value) + "\"";
            default -> String.valueOf(value);
        };
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\' || c == '\'') {
                sb.append('\\').append(c);
            } else if (c < 0x20 || c > 0x7e) {
                sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** How many API types there are; for messages. */
    public int size() {
        return types().size();
    }
}
