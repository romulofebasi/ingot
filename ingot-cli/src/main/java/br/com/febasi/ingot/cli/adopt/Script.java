package br.com.febasi.ingot.cli.adopt;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A Gradle script (Kotlin or Groovy DSL) read just enough to edit it at known anchors
 * (ADR-0029): comments and string contents are masked so braces and words inside them never
 * count, and the blocks of a region ({@code name { ... }}) are found by matching braces.
 * Anything this cannot read with certainty (an unterminated string or comment, unbalanced
 * braces) makes {@link #readable()} false, and the caller refuses to edit the file.
 */
final class Script {
    /** A block {@code name { ... }}: offsets of its name, its opening brace and its closing brace. */
    record Block(String name, int start, int open, int close) {}

    final String text;
    /** {@link #text} with comments and the contents of strings replaced by spaces; newlines are kept. */
    final String code;
    /** {@link #text} with comments replaced by spaces; strings are kept. */
    final String noComments;
    /** Whether each offset of {@link #text} is part of a comment, newlines of block comments included. */
    private final boolean[] comment;
    private final boolean readable;

    Script(String text) {
        this.text = text;
        char[] code = text.toCharArray();
        char[] plain = text.toCharArray();
        this.comment = new boolean[text.length()];
        boolean ok = true;
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                int end = text.indexOf('\n', i);
                end = end < 0 ? n : end;
                blank(code, i, end);
                blank(plain, i, end);
                java.util.Arrays.fill(comment, i, end, true);
                i = end;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) {
                    ok = false;
                    end = n;
                } else {
                    end += 2;
                }
                blank(code, i, end);
                blank(plain, i, end);
                java.util.Arrays.fill(comment, i, end, true);
                i = end;
            } else if ((c == '"' || c == '\'') && text.startsWith(String.valueOf(c).repeat(3), i)) {
                String quote = String.valueOf(c).repeat(3);
                int end = text.indexOf(quote, i + 3);
                if (end < 0) {
                    ok = false;
                    end = n - 3;
                }
                blank(code, i + 3, end);
                i = end + 3;
            } else if (c == '"' || c == '\'') {
                int j = stringEnd(text, i);
                if (j < 0) {
                    ok = false;
                    j = n - 1;
                }
                blank(code, i + 1, j);
                i = j + 1;
            } else {
                i++;
            }
        }
        this.code = new String(code);
        this.noComments = new String(plain);
        this.readable = ok && balanced(this.code);
    }

    /**
     * The offset of the quote that closes the one-line string opened at {@code open}, or -1.
     * String templates ({@code "${...}"}, Kotlin and Groovy) are followed, strings inside them
     * included, so a quote or brace in a template never ends the string.
     */
    private static int stringEnd(String t, int open) {
        char q = t.charAt(open);
        int n = t.length();
        int j = open + 1;
        while (j < n) {
            char d = t.charAt(j);
            if (d == '\\') {
                j += 2;
            } else if (d == q) {
                return j;
            } else if (d == '\n') {
                return -1;
            } else if (d == '$' && j + 1 < n && t.charAt(j + 1) == '{') {
                int end = templateEnd(t, j + 1);
                if (end < 0) {
                    return -1;
                }
                j = end + 1;
            } else {
                j++;
            }
        }
        return -1;
    }

    /** The offset of the brace that closes the template brace at {@code open}, or -1. */
    private static int templateEnd(String t, int open) {
        int depth = 0;
        for (int k = open; k < t.length(); k++) {
            char ch = t.charAt(k);
            if (ch == '"' || ch == '\'') {
                String triple = String.valueOf(ch).repeat(3);
                int end = t.startsWith(triple, k) ? t.indexOf(triple, k + 3) : stringEnd(t, k);
                if (end < 0) {
                    return -1;
                }
                k = t.startsWith(triple, k) ? end + 2 : end;
            } else if (ch == '{') {
                depth++;
            } else if (ch == '}' && --depth == 0) {
                return k;
            }
        }
        return -1;
    }

    /** Whether text inserted at {@code offset} would land inside a comment. */
    boolean insideComment(int offset) {
        return offset > 0 && offset < comment.length && comment[offset - 1] && comment[offset];
    }

    private static void blank(char[] chars, int from, int to) {
        for (int i = Math.max(0, from); i < Math.min(to, chars.length); i++) {
            if (chars[i] != '\n' && chars[i] != '\r') {
                chars[i] = ' ';
            }
        }
    }

    private static boolean balanced(String code) {
        int braces = 0;
        int parens = 0;
        for (int i = 0; i < code.length(); i++) {
            switch (code.charAt(i)) {
                case '{' -> braces++;
                case '}' -> braces--;
                case '(' -> parens++;
                case ')' -> parens--;
                default -> { }
            }
            if (braces < 0 || parens < 0) {
                return false;
            }
        }
        return braces == 0 && parens == 0;
    }

    /** Whether every string, comment and brace is closed, so edits can be placed with certainty. */
    boolean readable() {
        return readable;
    }

    /** The blocks at the top level of the script. */
    List<Block> blocks() {
        return blocks(0, code.length());
    }

    /** The blocks directly inside {@code parent}. */
    List<Block> blocks(Block parent) {
        return blocks(parent.open() + 1, parent.close());
    }

    /** The blocks named {@code name} among {@code blocks}. */
    static List<Block> named(List<Block> blocks, String name) {
        return blocks.stream().filter(b -> b.name().equals(name)).toList();
    }

    /** The blocks at depth zero of {@code [from, to)}: an identifier, optional spaces, then an opening brace. */
    private List<Block> blocks(int from, int to) {
        List<Block> found = new ArrayList<>();
        int depth = 0;
        for (int i = from; i < to; i++) {
            char c = code.charAt(i);
            if (c == '{' || c == '(' || c == '[') {
                if (c == '{' && depth == 0) {
                    int j = i - 1;
                    while (j >= from && (code.charAt(j) == ' ' || code.charAt(j) == '\t')) {
                        j--;
                    }
                    int end = j + 1;
                    while (j >= from && Character.isJavaIdentifierPart(code.charAt(j))) {
                        j--;
                    }
                    boolean qualified = j >= from && code.charAt(j) == '.';
                    if (end > j + 1 && !qualified) {
                        int close = close(i);
                        if (close < 0 || close >= to) {
                            return found;
                        }
                        found.add(new Block(code.substring(j + 1, end), j + 1, i, close));
                        i = close;
                        continue;
                    }
                }
                depth++;
            } else if (c == '}' || c == ')' || c == ']') {
                depth--;
            }
        }
        return found;
    }

    /** The offset of the brace that closes the one at {@code open}, or -1. */
    int close(int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** The offset of the start of the line that holds {@code offset}. */
    int lineStart(int offset) {
        return text.lastIndexOf('\n', offset - 1) + 1;
    }

    /** The offset just after the line that holds {@code offset}, its newline included, or the end of the text. */
    int nextLine(int offset) {
        int nl = text.indexOf('\n', offset);
        return nl < 0 ? text.length() : nl + 1;
    }

    /** The leading spaces and tabs of the line that holds {@code offset}. */
    String indent(int offset) {
        int start = lineStart(offset);
        int i = start;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return text.substring(start, i);
    }

    /**
     * Whether a block's braces each end and start their lines: nothing but spaces after its
     * opening brace and before its closing brace, comments aside. Lines are only inserted into
     * such blocks.
     */
    boolean multiLine(Block b) {
        int openEnd = code.indexOf('\n', b.open());
        return openEnd >= 0 && openEnd < b.close() && code.substring(b.open() + 1, openEnd).isBlank()
                && code.substring(lineStart(b.close()), b.close()).isBlank();
    }

    /** The code lines of a block's body, comments removed and strings kept, without blank ones. */
    List<String> bodyLines(Block b) {
        return noComments.substring(b.open() + 1, b.close()).lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
    }

    /** The indentation unit of a block's body: its first line's indentation beyond the closing brace's, or four spaces. */
    String unit(Block b) {
        String outer = indent(b.close());
        for (int line = nextLine(b.open()); line < b.close(); line = nextLine(line)) {
            if (!code.substring(line, Math.min(nextLine(line), b.close())).isBlank()) {
                String inner = indent(line);
                return inner.length() > outer.length() && inner.startsWith(outer) ? inner.substring(outer.length()) : "    ";
            }
        }
        return "    ";
    }

    /**
     * The offset where statements start: the first line that is neither blank, a comment, an
     * {@code import} nor a file annotation. New top-level blocks that must come first go there.
     */
    int preambleEnd() {
        for (int line = 0; line < text.length(); line = nextLine(line)) {
            String l = code.substring(line, Math.max(line, nextLine(line))).strip();
            if (!l.isEmpty() && !l.startsWith("import ") && !l.startsWith("@file:")) {
                return line;
            }
        }
        return text.length();
    }

    /** The newline the text uses. */
    String newline() {
        return text.contains("\r\n") ? "\r\n" : "\n";
    }

    /** The first match of {@code word} in the code (outside comments and strings), if any. */
    Optional<Integer> find(String word) {
        int i = code.indexOf(word);
        return i < 0 ? Optional.empty() : Optional.of(i);
    }
}
