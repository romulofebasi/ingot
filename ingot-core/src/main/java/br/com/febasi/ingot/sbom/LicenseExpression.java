package br.com.febasi.ingot.sbom;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * An SPDX license expression (SPDX 2.3, Annex D): identifiers, {@code +}, {@code WITH},
 * {@code AND} (which binds tighter) and {@code OR}, and parentheses. Identifiers of the
 * {@linkplain SpdxLicenseList SPDX License List} are matched without case and rendered in their
 * canonical spelling; {@code LicenseRef-} and {@code DocumentRef-} identifiers are kept as
 * written.
 */
public sealed interface LicenseExpression {
    /** The expression in canonical form: operators in capitals, single spaces, minimal parentheses. */
    String render();

    /** Whether every identifier is on the SPDX License List or is a {@code LicenseRef-}. */
    boolean known();

    /**
     * One license, possibly "or later" and with an exception.
     *
     * @param license the identifier, canonical when it is on the list
     * @param exception the exception after {@code WITH}, or empty
     */
    record Id(String license, boolean orLater, String exception, boolean known) implements LicenseExpression {
        @Override
        public String render() {
            return license + (orLater ? "+" : "") + (exception.isEmpty() ? "" : " WITH " + exception);
        }
    }

    /** Every part applies. */
    record And(List<LicenseExpression> parts) implements LicenseExpression {
        public And {
            parts = List.copyOf(parts);
        }

        @Override
        public String render() {
            return String.join(" AND ", parts.stream().map(p -> p instanceof Or ? "(" + p.render() + ")" : p.render()).toList());
        }

        @Override
        public boolean known() {
            return parts.stream().allMatch(LicenseExpression::known);
        }
    }

    /** The licensee chooses one part. */
    record Or(List<LicenseExpression> parts) implements LicenseExpression {
        public Or {
            parts = List.copyOf(parts);
        }

        @Override
        public String render() {
            return String.join(" OR ", parts.stream().map(LicenseExpression::render).toList());
        }

        @Override
        public boolean known() {
            return parts.stream().allMatch(LicenseExpression::known);
        }
    }

    /** {@code LicenseRef-idstring} or {@code DocumentRef-idstring:LicenseRef-idstring}. */
    Pattern REF = Pattern.compile("(DocumentRef-[A-Za-z0-9.-]+:)?LicenseRef-[A-Za-z0-9.-]+");
    /** What an identifier may hold. */
    Pattern IDSTRING = Pattern.compile("[A-Za-z0-9.-]+");

    /** The expression {@code text}, or empty when it is not a syntactically valid SPDX expression. */
    static Optional<LicenseExpression> parse(String text) {
        List<String> tokens = tokens(text);
        if (tokens == null || tokens.isEmpty()) {
            return Optional.empty();
        }
        Parser p = new Parser(tokens, SpdxLicenseList.get());
        LicenseExpression e = p.or();
        return e == null || p.at < tokens.size() ? Optional.empty() : Optional.of(e);
    }

    private static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '(' || c == ')') {
                out.add(String.valueOf(c));
                i++;
            } else {
                int start = i;
                while (i < text.length() && !Character.isWhitespace(text.charAt(i)) && text.charAt(i) != '(' && text.charAt(i) != ')') {
                    i++;
                }
                out.add(text.substring(start, i));
            }
        }
        return out;
    }

    /** A recursive descent parser: or := and (OR and)*; and := term (AND term)*; term := ( or ) | id [WITH exception]. */
    final class Parser {
        private final List<String> tokens;
        private final SpdxLicenseList list;
        private int at;

        private Parser(List<String> tokens, SpdxLicenseList list) {
            this.tokens = tokens;
            this.list = list;
        }

        private boolean operator(String name) {
            return at < tokens.size() && tokens.get(at).toUpperCase(Locale.ROOT).equals(name);
        }

        private LicenseExpression or() {
            List<LicenseExpression> parts = new ArrayList<>();
            LicenseExpression first = and();
            if (first == null) {
                return null;
            }
            parts.add(first);
            while (operator("OR")) {
                at++;
                LicenseExpression next = and();
                if (next == null) {
                    return null;
                }
                parts.add(next);
            }
            return parts.size() == 1 ? first : new Or(flatten(parts, Or.class));
        }

        private LicenseExpression and() {
            List<LicenseExpression> parts = new ArrayList<>();
            LicenseExpression first = term();
            if (first == null) {
                return null;
            }
            parts.add(first);
            while (operator("AND")) {
                at++;
                LicenseExpression next = term();
                if (next == null) {
                    return null;
                }
                parts.add(next);
            }
            return parts.size() == 1 ? first : new And(flatten(parts, And.class));
        }

        private static List<LicenseExpression> flatten(List<LicenseExpression> parts, Class<?> type) {
            List<LicenseExpression> out = new ArrayList<>();
            for (LicenseExpression p : parts) {
                if (type.isInstance(p)) {
                    out.addAll(p instanceof And a ? a.parts() : ((Or) p).parts());
                } else {
                    out.add(p);
                }
            }
            return out;
        }

        private LicenseExpression term() {
            if (at >= tokens.size()) {
                return null;
            }
            String t = tokens.get(at);
            if (t.equals("(")) {
                at++;
                LicenseExpression inner = or();
                if (inner == null || at >= tokens.size() || !tokens.get(at).equals(")")) {
                    return null;
                }
                at++;
                return inner;
            }
            if (t.equals(")") || operator("AND") || operator("OR") || operator("WITH")) {
                return null;
            }
            at++;
            boolean orLater = t.endsWith("+");
            String id = orLater ? t.substring(0, t.length() - 1) : t;
            String license;
            boolean known;
            if (REF.matcher(id).matches()) {
                if (orLater) {
                    return null;
                }
                license = id;
                known = true;
            } else if (IDSTRING.matcher(id).matches()) {
                Optional<String> listed = list.license(id);
                license = listed.orElse(id);
                known = listed.isPresent();
            } else {
                return null;
            }
            String exception = "";
            if (operator("WITH")) {
                at++;
                if (at >= tokens.size() || !IDSTRING.matcher(tokens.get(at)).matches()) {
                    return null;
                }
                Optional<String> listed = list.exception(tokens.get(at));
                exception = listed.orElse(tokens.get(at));
                known = known && listed.isPresent();
                at++;
            }
            return new Id(license, orLater, exception, known);
        }
    }
}
