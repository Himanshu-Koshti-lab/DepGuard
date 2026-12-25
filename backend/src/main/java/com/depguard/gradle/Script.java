package com.depguard.gradle;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds blocks and statements in a build file, Groovy or Kotlin. It does not run the file. It only
 * knows what strings, comments and brackets look like, which is enough for how dependencies are written.
 */
final class Script {

    /** A piece of the text between two positions. */
    record Part(int start, int end) {}

    /**
     * One call, such as implementation("a:b:1") { exclude(...) }.
     *
     * @param arguments the arguments, split at commas
     * @param body      the inside of the braces after it, or null
     */
    record Statement(String name, int start, int end, List<Part> arguments, Part body) {}

    /** The text with comments blanked out. Positions stay the same. */
    final String code;

    /** The same, with the insides of strings blanked out as well, so brackets can be counted. */
    final String shape;

    Script(String text) {
        StringBuilder noComments = new StringBuilder(text);
        StringBuilder noStrings = new StringBuilder(text);
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (text.startsWith("//", i)) {
                int end = text.indexOf('\n', i);
                end = end < 0 ? text.length() : end;
                blank(noComments, i, end);
                blank(noStrings, i, end);
                i = end;
            } else if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? text.length() : end + 2;
                blank(noComments, i, end);
                blank(noStrings, i, end);
                i = end;
            } else if (c == '"' || c == '\'') {
                int end = endOfString(text, i);
                blank(noStrings, i + 1, Math.max(i + 1, end - 1));
                i = end;
            } else {
                i++;
            }
        }
        code = noComments.toString();
        shape = noStrings.toString();
    }

    private static void blank(StringBuilder text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (text.charAt(i) != '\n') {
                text.setCharAt(i, ' ');
            }
        }
    }

    private static int endOfString(String text, int start) {
        String quote = text.substring(start, start + 1);
        if (text.startsWith(quote.repeat(3), start)) {
            int end = text.indexOf(quote.repeat(3), start + 3);
            return end < 0 ? text.length() : end + 3;
        }
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (quote.equals("\"") && text.startsWith("${", i)) {
                i = endOfExpression(text, i + 2) - 1; // may hold quotes of its own: "${ext["version"]}"
            } else if (c == quote.charAt(0)) {
                return i + 1;
            } else if (c == '\n') {
                return i;
            }
        }
        return text.length();
    }

    private static int endOfExpression(String text, int start) {
        int depth = 1;
        int i = start;
        while (i < text.length() && text.charAt(i) != '\n') {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                i = endOfString(text, i);
                continue;
            }
            depth += c == '{' ? 1 : c == '}' ? -1 : 0;
            i++;
            if (depth == 0) {
                return i;
            }
        }
        return i;
    }

    Part whole() {
        return new Part(0, code.length());
    }

    /** The position after the bracket that closes the one at the given position. */
    int close(int open) {
        int depth = 0;
        for (int i = open; i < shape.length(); i++) {
            char c = shape.charAt(i);
            if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                if (--depth == 0) {
                    return i + 1;
                }
            }
        }
        return shape.length();
    }

    /** Reads the statements directly inside a part. What is nested deeper belongs to their bodies. */
    List<Statement> statements(Part part) {
        List<Statement> found = new ArrayList<>();
        int i = part.start();
        while (i < part.end()) {
            char c = shape.charAt(i);
            if (Character.isWhitespace(c) || c == ';' || c == ',') {
                i++;
                continue;
            }
            int start = i;
            String name;
            if (c == '"' || c == '\'') {
                i = endOfString(code, i); // Kotlin allows "integrationTestImplementation"("a:b:1")
                name = code.substring(start + 1, Math.max(start + 1, i - 1));
            } else if (Character.isJavaIdentifierStart(c)) {
                while (i < part.end() && (Character.isJavaIdentifierPart(shape.charAt(i)) || shape.charAt(i) == '.'
                        || shape.charAt(i) == '*')) {
                    i++;
                }
                name = shape.substring(start, i);
            } else {
                i = c == '(' || c == '{' || c == '[' ? close(i) : i + 1;
                continue;
            }
            Statement statement = rest(name, start, i, part.end());
            found.add(statement);
            i = Math.max(statement.end(), i);
        }
        return found;
    }

    private Statement rest(String name, int start, int after, int limit) {
        int i = skipSpaces(after, limit);
        List<Part> arguments = new ArrayList<>();
        if (i < limit && shape.charAt(i) == '(') {
            int end = close(i);
            split(i + 1, end - 1, arguments);
            i = end;
            int next = skipBlank(i, limit);
            if (next < limit && shape.charAt(next) == '{') {
                int close = close(next);
                return new Statement(name, start, close, arguments, new Part(next + 1, close - 1));
            }
            // Something like id("x") version "1.0": the rest of the line belongs to it.
            int end2 = endOfLine(i, limit);
            return new Statement(name, start, end2, arguments, null);
        }
        if (i < limit && shape.charAt(i) == '{') {
            int close = close(i);
            return new Statement(name, start, close, arguments, new Part(i + 1, close - 1));
        }
        // Groovy lets the brackets out: implementation 'a:b:1', { ... }
        int end = endOfLine(i, limit);
        int brace = -1;
        for (int k = i; k < end; k++) {
            char c = shape.charAt(k);
            if (c == '(' || c == '[') {
                k = close(k) - 1;
            } else if (c == '{') {
                brace = k;
                break;
            }
        }
        if (brace >= 0) {
            split(i, brace, arguments);
            int close = close(brace);
            return new Statement(name, start, close, arguments, new Part(brace + 1, close - 1));
        }
        split(i, end, arguments);
        return new Statement(name, start, end, arguments, null);
    }

    private int skipSpaces(int i, int limit) {
        while (i < limit && (shape.charAt(i) == ' ' || shape.charAt(i) == '\t')) {
            i++;
        }
        return i;
    }

    private int skipBlank(int i, int limit) {
        while (i < limit && Character.isWhitespace(shape.charAt(i))) {
            i++;
        }
        return i;
    }

    /** The end of a statement without brackets. A comma or an open bracket carries it on to the next line. */
    private int endOfLine(int i, int limit) {
        while (i < limit) {
            char c = shape.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                i = close(i);
                continue;
            }
            if (c == ';') {
                return i;
            }
            if (c == '\n') {
                int before = i - 1;
                while (before >= 0 && Character.isWhitespace(shape.charAt(before))) {
                    before--;
                }
                if (before < 0 || (shape.charAt(before) != ',' && shape.charAt(before) != '+')) {
                    return i;
                }
            }
            i++;
        }
        return Math.min(i, limit);
    }

    /** Splits at the commas that are not inside brackets, and trims each piece. */
    void split(int from, int to, List<Part> into) {
        int start = from;
        for (int i = from; i <= to; i++) {
            if (i == to || shape.charAt(i) == ',') {
                Part part = trim(start, i);
                if (part.start() < part.end()) {
                    into.add(part);
                }
                start = i + 1;
            } else if ("([{".indexOf(shape.charAt(i)) >= 0) {
                i = Math.min(close(i), to) - 1;
            }
        }
    }

    Part trim(int start, int end) {
        while (start < end && Character.isWhitespace(code.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(code.charAt(end - 1))) {
            end--;
        }
        return new Part(start, end);
    }

    String text(Part part) {
        return code.substring(part.start(), part.end());
    }
}
