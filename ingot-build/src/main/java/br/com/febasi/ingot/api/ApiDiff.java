package br.com.febasi.ingot.api;

import br.com.febasi.ingot.api.ApiSurface.Access;
import br.com.febasi.ingot.api.ApiSurface.Field;
import br.com.febasi.ingot.api.ApiSurface.Kind;
import br.com.febasi.ingot.api.ApiSurface.Method;
import br.com.febasi.ingot.api.ApiSurface.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;

/**
 * The API changes between two versions of a package, each classified by an {@link ApiRule}
 * (ING-51, ADR-0021, docs/release.md#rules). A member change is reported on the type that
 * declares the member, and on a type that inherits it only from a supertype that is not API
 * itself, so one change is one entry.
 */
public final class ApiDiff {
    private static final Comparator<ApiChange> ORDER = Comparator.comparing(ApiChange::type)
            .thenComparing(ApiChange::member, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(ApiChange::level, Comparator.reverseOrder())
            .thenComparing(ApiChange::rule);

    private final List<ApiChange> changes;

    private ApiDiff(List<ApiChange> changes) {
        List<ApiChange> sorted = new ArrayList<>(changes);
        sorted.sort(ORDER);
        this.changes = List.copyOf(sorted);
    }

    /** Compares the API of {@code from}, the earlier version, with that of {@code to}. */
    public static ApiDiff compare(ApiSurface from, ApiSurface to) {
        List<ApiChange> out = new ArrayList<>();
        SortedSet<String> before = from.types();
        SortedSet<String> after = to.types();
        for (String name : before) {
            if (!after.contains(name)) {
                out.add(new ApiChange(ApiRule.TYPE_REMOVED, name, null, to.type(name).isPresent() ? "no longer accessible" : "removed"));
            } else {
                type(from, to, name, out);
            }
        }
        for (String name : after) {
            if (!before.contains(name)) {
                out.add(new ApiChange(ApiRule.TYPE_ADDED, name, null,
                        from.type(name).isPresent() ? "now accessible" : to.type(name).orElseThrow().kind().id()));
            }
        }
        return new ApiDiff(out);
    }

    private static void type(ApiSurface from, ApiSurface to, String name, List<ApiChange> out) {
        Type a = from.type(name).orElseThrow();
        Type b = to.type(name).orElseThrow();
        if (a.kind() != b.kind()) {
            out.add(new ApiChange(ApiRule.TYPE_KIND_CHANGED, name, null, a.kind().id() + " -> " + b.kind().id()));
            return;
        }
        if (a.access() == Access.PUBLIC && b.access() == Access.PROTECTED) {
            out.add(new ApiChange(ApiRule.TYPE_VISIBILITY_NARROWED, name, null, "public -> protected"));
        } else if (a.access() == Access.PROTECTED && b.access() == Access.PUBLIC) {
            out.add(new ApiChange(ApiRule.TYPE_VISIBILITY_WIDENED, name, null, "protected -> public"));
        }
        if (a.kind() == Kind.CLASS) {
            if (!a.isFinal() && b.isFinal()) {
                out.add(new ApiChange(ApiRule.TYPE_MADE_FINAL, name, null, "now final"));
            } else if (a.isFinal() && !b.isFinal()) {
                out.add(new ApiChange(ApiRule.TYPE_MODIFIER_RELAXED, name, null, "no longer final"));
            }
            if (!a.isAbstract() && b.isAbstract()) {
                out.add(new ApiChange(ApiRule.TYPE_MADE_ABSTRACT, name, null, "now abstract"));
            } else if (a.isAbstract() && !b.isAbstract()) {
                out.add(new ApiChange(ApiRule.TYPE_MODIFIER_RELAXED, name, null, "no longer abstract"));
            }
        }
        if (!a.sealed() && b.sealed() && !a.isFinal()) {
            out.add(new ApiChange(ApiRule.TYPE_MADE_SEALED, name, null, "now sealed, permits " + String.join(", ", b.permits())));
        } else if (a.sealed() && !b.sealed() && !b.isFinal()) {
            out.add(new ApiChange(ApiRule.TYPE_MODIFIER_RELAXED, name, null, "no longer sealed"));
        } else if (a.sealed() && b.sealed()) {
            for (String p : b.permits()) {
                if (!a.permits().contains(p)) {
                    out.add(new ApiChange(ApiRule.PERMITTED_SUBCLASS_ADDED, name, null, "now permits " + p));
                }
            }
        }
        Set<String> superBefore = from.supertypes(name);
        Set<String> superAfter = to.supertypes(name);
        for (String s : superBefore) {
            if (!superAfter.contains(s)) {
                out.add(new ApiChange(ApiRule.SUPERTYPE_REMOVED, name, null, "no longer a " + s));
            }
        }
        for (String s : superAfter) {
            if (!superBefore.contains(s)) {
                out.add(new ApiChange(ApiRule.SUPERTYPE_ADDED, name, null, "now a " + s));
                if (implementable(b) && to.type(s).isEmpty()) {
                    externalAbstract(to, name, s, out);
                }
            }
        }
        if (a.signature() != null && !Objects.equals(a.signature(), b.signature())) {
            out.add(new ApiChange(ApiRule.TYPE_GENERICS_CHANGED, name, null, a.signature() + " -> " + Objects.toString(b.signature(), "none")));
        }
        if (a.kind() == Kind.RECORD && !a.recordComponents().equals(b.recordComponents())) {
            out.add(new ApiChange(ApiRule.RECORD_COMPONENTS_CHANGED, name, null,
                    "(" + String.join(", ", a.recordComponents()) + ") -> (" + String.join(", ", b.recordComponents()) + ")"));
        }
        fields(from, to, a, b, out);
        methods(from, to, a, b, out);
    }

    /** Whether a change of a member declared by {@code owner} belongs on {@code type}: see the class comment. */
    private static boolean here(ApiSurface s, String type, String owner) {
        return owner.equals(type) || !s.isApi(owner);
    }

    private static void fields(ApiSurface from, ApiSurface to, Type a, Type b, List<ApiChange> out) {
        String name = a.name();
        Map<String, Field> before = from.fields(name);
        Map<String, Field> after = to.fields(name);
        for (Field f : before.values()) {
            Field g = after.get(f.name());
            if (!here(from, name, f.owner()) && (g == null || !here(to, name, g.owner()))) {
                continue;
            }
            if (g == null) {
                Field declared = b.fields().stream().filter(x -> x.name().equals(f.name())).findFirst().orElse(null);
                if (declared != null && declared.access().compareTo(f.access()) < 0) {
                    out.add(new ApiChange(ApiRule.MEMBER_VISIBILITY_NARROWED, name, f.name(), f.access().id() + " -> " + declared.access().id()));
                } else if (f.enumConstant()) {
                    out.add(new ApiChange(ApiRule.ENUM_CONSTANT_REMOVED, name, f.name(), null));
                } else {
                    out.add(new ApiChange(ApiRule.FIELD_REMOVED, name, f.name(), "was " + f.descriptor()));
                }
                continue;
            }
            access(f.access(), g.access(), name, f.name(), out);
            if (!f.descriptor().equals(g.descriptor())) {
                out.add(new ApiChange(ApiRule.FIELD_TYPE_CHANGED, name, f.name(), f.descriptor() + " -> " + g.descriptor()));
            } else if (f.signature() != null && !f.signature().equals(g.signature())) {
                out.add(new ApiChange(ApiRule.FIELD_TYPE_CHANGED, name, f.name(),
                        "generic type " + f.signature() + " -> " + Objects.toString(g.signature(), "none")));
            }
            if (f.isStatic() != g.isStatic()) {
                out.add(new ApiChange(ApiRule.MEMBER_STATIC_CHANGED, name, f.name(), f.isStatic() ? "static -> instance" : "instance -> static"));
            }
            if (!f.isFinal() && g.isFinal()) {
                out.add(new ApiChange(ApiRule.MEMBER_MADE_FINAL, name, f.name(), "now final"));
            } else if (f.isFinal() && !g.isFinal()) {
                out.add(new ApiChange(ApiRule.MEMBER_MODIFIER_RELAXED, name, f.name(), "no longer final"));
            }
            if (f.constant() != null && !f.constant().equals(g.constant())) {
                out.add(new ApiChange(ApiRule.CONSTANT_VALUE_CHANGED, name, f.name(),
                        f.constant() + " -> " + (g.constant() == null ? "not a constant" : g.constant())));
            }
        }
        for (Field g : after.values()) {
            if (before.containsKey(g.name()) || !here(to, name, g.owner())) {
                continue;
            }
            Field declared = a.fields().stream().filter(x -> x.name().equals(g.name())).findFirst().orElse(null);
            if (declared != null && declared.access().compareTo(g.access()) < 0) {
                out.add(new ApiChange(ApiRule.MEMBER_VISIBILITY_WIDENED, name, g.name(), declared.access().id() + " -> " + g.access().id()));
            } else if (g.enumConstant()) {
                out.add(new ApiChange(ApiRule.ENUM_CONSTANT_ADDED, name, g.name(), null));
            } else {
                out.add(new ApiChange(ApiRule.FIELD_ADDED, name, g.name(), g.descriptor()));
            }
        }
    }

    private static void methods(ApiSurface from, ApiSurface to, Type a, Type b, List<ApiChange> out) {
        String name = a.name();
        Map<String, Method> before = from.methods(name);
        Map<String, Method> after = to.methods(name);
        for (Map.Entry<String, Method> e : before.entrySet()) {
            Method m = e.getValue();
            Method n = after.get(e.getKey());
            if (!here(from, name, m.owner()) && (n == null || !here(to, name, n.owner()))) {
                continue;
            }
            if (n == null) {
                Method declared = declared(b, e.getKey());
                if (declared != null && declared.access().compareTo(m.access()) < 0) {
                    out.add(new ApiChange(ApiRule.MEMBER_VISIBILITY_NARROWED, name, m.display(), m.access().id() + " -> " + declared.access().id()));
                } else {
                    out.add(new ApiChange(ApiRule.METHOD_REMOVED, name, m.display(), constructor(m) ? "removed" : "returned " + m.returns()));
                }
                continue;
            }
            access(m.access(), n.access(), name, m.display(), out);
            if (m.isStatic() != n.isStatic()) {
                out.add(new ApiChange(ApiRule.MEMBER_STATIC_CHANGED, name, m.display(), m.isStatic() ? "static -> instance" : "instance -> static"));
            }
            if (!m.isFinal() && n.isFinal() && !b.finalish()) {
                out.add(new ApiChange(ApiRule.MEMBER_MADE_FINAL, name, m.display(), "now final"));
            } else if (m.isFinal() && !n.isFinal() && !b.finalish()) {
                out.add(new ApiChange(ApiRule.MEMBER_MODIFIER_RELAXED, name, m.display(), "no longer final"));
            }
            if (!m.isAbstract() && n.isAbstract()) {
                out.add(new ApiChange(ApiRule.METHOD_MADE_ABSTRACT, name, m.display(), "now abstract"));
            } else if (m.isAbstract() && !n.isAbstract()) {
                out.add(new ApiChange(ApiRule.MEMBER_MODIFIER_RELAXED, name, m.display(), "no longer abstract"));
            }
            if (m.varargs() && !n.varargs()) {
                out.add(new ApiChange(ApiRule.VARARGS_REMOVED, name, m.display(), "no longer variable arity"));
            } else if (!m.varargs() && n.varargs()) {
                out.add(new ApiChange(ApiRule.VARARGS_ADDED, name, m.display(), "now variable arity"));
            }
            if (m.signature() != null && !m.signature().equals(n.signature())) {
                out.add(new ApiChange(ApiRule.METHOD_GENERICS_CHANGED, name, m.display(),
                        m.signature() + " -> " + Objects.toString(n.signature(), "none")));
            }
            if (throwsBreak(from, to, m, n)) {
                out.add(new ApiChange(ApiRule.THROWS_CHANGED, name, m.display(),
                        "throws " + throwsText(m) + " -> throws " + throwsText(n)));
            }
        }
        for (Map.Entry<String, Method> e : after.entrySet()) {
            Method n = e.getValue();
            // A new abstract method breaks implementations of this type whoever declares it: a
            // supertype added to an interface callers implement brings its methods along.
            if (before.containsKey(e.getKey()) || (!here(to, name, n.owner()) && !(n.isAbstract() && implementable(b)))) {
                continue;
            }
            Method declared = declared(a, e.getKey());
            String returns = constructor(n) ? "constructor" : "returns " + n.returns();
            if (declared != null && declared.access().compareTo(n.access()) < 0) {
                out.add(new ApiChange(ApiRule.MEMBER_VISIBILITY_WIDENED, name, n.display(), declared.access().id() + " -> " + n.access().id()));
            } else if (n.isAbstract() && implementable(b)) {
                out.add(new ApiChange(ApiRule.ABSTRACT_METHOD_ADDED, name, n.display(), returns));
            } else if (interfaceLike(b) && !n.isStatic() && !n.isAbstract()) {
                out.add(new ApiChange(ApiRule.DEFAULT_METHOD_ADDED, name, n.display(), returns));
            } else {
                out.add(new ApiChange(ApiRule.METHOD_ADDED, name, n.display(), returns));
            }
        }
    }

    /**
     * The abstract methods an implementable type gains from {@code supertype}, a type of another
     * jar: from the JDK by reflection, or one entry for the whole supertype when the JDK does not
     * have it, since its methods are unknown.
     */
    private static void externalAbstract(ApiSurface to, String name, String supertype, List<ApiChange> out) {
        java.util.Optional<Set<String>> methods = to.externalAbstractMethods(supertype);
        if (methods.isEmpty()) {
            out.add(new ApiChange(ApiRule.ABSTRACT_METHOD_ADDED, name, null, "now a " + supertype
                    + ", a type of another jar whose abstract methods are unknown here; implementations may have to implement them"));
            return;
        }
        Map<String, Method> implemented = to.methods(name);
        for (String key : methods.get()) {
            Method known = implemented.get(key);
            if (known == null || known.isAbstract()) {
                String method = key.substring(0, key.indexOf('('));
                String descriptor = key.substring(key.indexOf('('));
                out.add(new ApiChange(ApiRule.ABSTRACT_METHOD_ADDED, name,
                        method + "(" + String.join(", ", ApiSurface.parameters(descriptor)) + ")", "from " + supertype));
            }
        }
    }

    /**
     * Whether callers must change for the {@code throws} clause of {@code n}, the new version of
     * {@code m}: a checked exception that no old one covers is added, or a checked exception that
     * a caller's {@code catch} may name is gone with no new one related to it.
     */
    private static boolean throwsBreak(ApiSurface from, ApiSurface to, Method m, Method n) {
        for (String e : n.exceptions()) {
            if (!m.exceptions().contains(e) && to.checked(e) && m.exceptions().stream().noneMatch(old -> to.extendsClass(e, old))) {
                return true;
            }
        }
        for (String e : m.exceptions()) {
            if (n.exceptions().contains(e) || !from.checked(e) || e.equals("java.lang.Exception") || e.equals("java.lang.Throwable")) {
                continue;
            }
            if (n.exceptions().stream().noneMatch(x -> to.extendsClass(x, e) || to.extendsClass(e, x))) {
                return true;
            }
        }
        return false;
    }

    private static Method declared(Type t, String key) {
        return t.methods().stream().filter(x -> (x.name() + x.descriptor()).equals(key)).findFirst().orElse(null);
    }

    private static String throwsText(Method m) {
        return m.exceptions().isEmpty() ? "nothing" : String.join(", ", m.exceptions());
    }

    private static boolean constructor(Method m) {
        return m.name().equals("<init>");
    }

    private static boolean interfaceLike(Type t) {
        return t.kind() == Kind.INTERFACE || t.kind() == Kind.ANNOTATION;
    }

    /** Whether code outside the package may implement or extend {@code t}, so a new abstract method breaks it. */
    private static boolean implementable(Type t) {
        if (t.sealed() || t.finalish()) {
            return false;
        }
        return interfaceLike(t) || t.isAbstract();
    }

    private static void access(Access from, Access to, String type, String member, List<ApiChange> out) {
        if (to.compareTo(from) < 0) {
            out.add(new ApiChange(ApiRule.MEMBER_VISIBILITY_NARROWED, type, member, from.id() + " -> " + to.id()));
        } else if (to.compareTo(from) > 0) {
            out.add(new ApiChange(ApiRule.MEMBER_VISIBILITY_WIDENED, type, member, from.id() + " -> " + to.id()));
        }
    }

    /** The entries, by type, then member (the type's own entries first), then the highest level first. */
    public List<ApiChange> changes() {
        return changes;
    }

    /** The level the changes require: the highest of their levels, patch when there is none. */
    public Bump required() {
        return changes.stream().map(ApiChange::level).max(Comparator.naturalOrder()).orElse(Bump.PATCH);
    }

    /** How many entries require {@code level}. */
    public long count(Bump level) {
        return changes.stream().filter(c -> c.level() == level).count();
    }
}
