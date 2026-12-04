package br.com.febasi.ingot.api;

/**
 * The classification rules of an API diff (ING-51, ADR-0021, docs/release.md#rules). Each rule
 * names the level it requires, whether it breaks programs that are already compiled
 * ({@code binary}) or only programs that are compiled again ({@code source}), and the section of
 * the Java Language Specification, chapter 13 (Binary Compatibility), that describes it.
 */
public enum ApiRule {
    // Major: removals and incompatible changes.
    TYPE_REMOVED(Bump.MAJOR, "binary", "13.3, 13.4.3", "An API type is removed, or is no longer accessible (less visible, its package no longer exported)"),
    TYPE_VISIBILITY_NARROWED(Bump.MAJOR, "binary", "13.4.3", "A public nested type becomes protected"),
    TYPE_KIND_CHANGED(Bump.MAJOR, "binary", "13.4.1, 13.5.1", "A type changes between class, interface, enum, record and annotation interface"),
    TYPE_MADE_FINAL(Bump.MAJOR, "binary", "13.4.2", "A class that could be extended becomes final"),
    TYPE_MADE_ABSTRACT(Bump.MAJOR, "binary", "13.4.1", "A concrete class becomes abstract"),
    TYPE_MADE_SEALED(Bump.MAJOR, "binary", "13.4.2, 13.5.2", "A class or interface that anyone could extend becomes sealed"),
    SUPERTYPE_REMOVED(Bump.MAJOR, "binary", "13.4.4", "An API or external type leaves the supertypes of a type"),
    TYPE_GENERICS_CHANGED(Bump.MAJOR, "source", "13.4.5", "The type parameters or the generic supertypes of a type change"),
    FIELD_REMOVED(Bump.MAJOR, "binary", "13.4.8", "An accessible field is removed, and no supertype declares it"),
    FIELD_TYPE_CHANGED(Bump.MAJOR, "binary", "13.4.8", "The type of a field changes (its generic type only: a source break)"),
    CONSTANT_VALUE_CHANGED(Bump.MAJOR, "binary", "13.4.9", "A constant variable changes its value or stops being a constant; callers compiled earlier keep the old value"),
    METHOD_REMOVED(Bump.MAJOR, "binary", "13.4.12, 13.4.14, 13.4.15", "An accessible method or constructor is removed, or its parameter or return types change, and no supertype declares it"),
    METHOD_MADE_ABSTRACT(Bump.MAJOR, "binary", "13.4.16, 13.5.6", "A concrete or default method becomes abstract"),
    METHOD_GENERICS_CHANGED(Bump.MAJOR, "source", "13.4.13", "The type parameters or the generic parameter, return or exception types of a method change"),
    VARARGS_REMOVED(Bump.MAJOR, "source", "8.4.1", "A variable arity method becomes fixed arity; calls with several arguments no longer compile"),
    MEMBER_VISIBILITY_NARROWED(Bump.MAJOR, "binary", "13.4.7", "A field, method or constructor becomes less accessible"),
    MEMBER_MADE_FINAL(Bump.MAJOR, "binary", "13.4.9, 13.4.17", "A field becomes final, or a method that could be overridden becomes final"),
    MEMBER_STATIC_CHANGED(Bump.MAJOR, "binary", "13.4.10, 13.4.19", "A field or method changes between static and instance"),
    ABSTRACT_METHOD_ADDED(Bump.MAJOR, "source", "13.4.16, 13.5.3", "A type that callers may implement or extend gains an abstract method (an annotation interface: an element without a default); implementations no longer compile, and fail with AbstractMethodError when it is called"),
    ENUM_CONSTANT_REMOVED(Bump.MAJOR, "binary", "13.4.26", "An enum constant is removed"),
    THROWS_CHANGED(Bump.MAJOR, "source", "11.2, 13.4.21", "A method or constructor declares a checked exception callers must now handle, or drops one a caller's catch may name; it still links, but callers no longer compile"),
    RECORD_COMPONENTS_CHANGED(Bump.MAJOR, "source", "13.4.27", "The components of a record change; record patterns that deconstruct it no longer compile"),

    // Minor: additions.
    TYPE_ADDED(Bump.MINOR, "none", "13.3, 13.4.3", "An API type is added, or becomes accessible"),
    TYPE_VISIBILITY_WIDENED(Bump.MINOR, "none", "13.4.3", "A protected nested type becomes public"),
    TYPE_MODIFIER_RELAXED(Bump.MINOR, "none", "13.4.1, 13.4.2", "A type stops being final, abstract or sealed"),
    SUPERTYPE_ADDED(Bump.MINOR, "none", "13.4.4", "A type gains an API or external supertype"),
    FIELD_ADDED(Bump.MINOR, "none", "13.4.8", "An accessible field is added"),
    METHOD_ADDED(Bump.MINOR, "none", "13.4.12", "An accessible concrete or static method or a constructor is added"),
    DEFAULT_METHOD_ADDED(Bump.MINOR, "none", "13.5.6", "An interface gains a default method, or an annotation interface an element with a default"),
    ENUM_CONSTANT_ADDED(Bump.MINOR, "none", "13.4.26", "An enum constant is added"),
    PERMITTED_SUBCLASS_ADDED(Bump.MINOR, "none", "13.4.2, 13.5.2", "A sealed type permits another subtype; a switch over it without a default is no longer exhaustive (docs/release.md#limits)"),
    VARARGS_ADDED(Bump.MINOR, "none", "8.4.1", "A fixed arity method becomes variable arity"),
    MEMBER_VISIBILITY_WIDENED(Bump.MINOR, "none", "13.4.7", "A field, method or constructor becomes more accessible"),
    MEMBER_MODIFIER_RELAXED(Bump.MINOR, "none", "13.4.9, 13.4.16, 13.4.17", "A field or method stops being final, or a method stops being abstract");

    private final Bump level;
    private final String breaks;
    private final String jls;
    private final String description;

    ApiRule(Bump level, String breaks, String jls, String description) {
        this.level = level;
        this.breaks = breaks;
        this.jls = jls;
        this.description = description;
    }

    /** The rule's identifier in output and JSON: {@code method-removed}. */
    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    /** The level a change under this rule requires. */
    public Bump level() {
        return level;
    }

    /**
     * For a major rule, what it breaks: {@code binary} (programs compiled against the old API
     * fail to link or behave differently) or {@code source} (they link, but no longer compile).
     * {@code none} for a minor rule: an addition is compatible both ways.
     */
    public String breaks() {
        return breaks;
    }

    /** The sections of the Java Language Specification that describe the change. */
    public String jls() {
        return jls;
    }

    public String description() {
        return description;
    }
}
