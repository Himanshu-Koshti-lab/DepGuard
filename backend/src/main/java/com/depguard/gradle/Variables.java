package com.depguard.gradle;

import com.depguard.gradle.GradleProject.File;
import com.depguard.gradle.GradleProject.Span;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds values with a name, wherever a Gradle project may keep them, and fills them in. */
final class Variables {

    record Variable(String name, String value, Span span) {}

    /** A piece of a text that was put together, and where it comes from. variable is null for plain text. */
    private record Piece(int from, int to, int sourceStart, int sourceEnd, String variable) {}

    /** The text an expression stands for. known is false when some part of it can't be worked out. */
    static final class Value {
        final StringBuilder text = new StringBuilder();
        boolean known = true;
        private final List<Piece> pieces = new ArrayList<>();

        /** The variable that makes up exactly this stretch of the text, or null. */
        String variableAt(int from, int to) {
            return pieces.stream().filter(p -> p.from() == from && p.to() == to && p.variable() != null)
                    .map(Piece::variable).findFirst().orElse(null);
        }

        /** Where this stretch stands in the file, or null when it comes from more than one string. */
        int[] sourceOf(int from, int to) {
            int start = -1;
            int end = -1;
            for (Piece p : pieces) {
                if (p.to() <= from || p.from() >= to) {
                    continue;
                }
                boolean plain = p.variable() == null;
                int a = plain ? p.sourceStart() + Math.max(0, from - p.from()) : p.sourceStart();
                int b = plain ? p.sourceEnd() - Math.max(0, p.to() - to) : p.sourceEnd();
                if (start < 0) {
                    start = a;
                } else if (a != end) {
                    return null;
                }
                end = b;
            }
            return start < 0 ? null : new int[] {start, end};
        }
    }

    private static final String NAME = "[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*";
    private static final Pattern ASSIGNED = Pattern.compile("(?m)(?:^|[{;])[ \\t]*(?:(?:def|final|String|val|var|const|private|internal|static)\\s+)*("
            + NAME + ")(?:\\s*:\\s*String\\??)?\\s*=\\s*([\"'])([^\"'\\n$\\\\]*)\\2");
    private static final Pattern INDEXED =
            Pattern.compile("\\b(?:ext|extra)\\s*\\[\\s*([\"'])([^\"']+)\\1\\s*]\\s*=\\s*([\"'])([^\"'\\n$\\\\]*)\\3");
    private static final Pattern SET = Pattern.compile("\\bset\\(\\s*([\"'])([^\"']+)\\1\\s*,\\s*([\"'])([^\"'\\n$\\\\]*)\\3\\s*\\)");
    private static final Pattern BY_EXTRA =
            Pattern.compile("\\bval\\s+(\\w+)(?:\\s*:\\s*String)?\\s+by\\s+extra\\s*[({]\\s*([\"'])([^\"'\\n$\\\\]*)\\2\\s*[)}]");
    private static final Pattern MAP = Pattern.compile("(?m)(?:^|[{;])[ \\t]*(?:def\\s+)?(" + NAME + ")\\s*=\\s*\\[");
    private static final Pattern MAP_ENTRY = Pattern.compile("([\"']?)([\\w.\\-]+)\\1\\s*:\\s*([\"'])([^\"'\\n$\\\\]*)\\3");
    private static final Pattern PROPERTY = Pattern.compile("(?m)^[ \\t]*([^#!\\s=:][^\\s=:]*)[ \\t]*[=:][ \\t]*(\\S[^\\r\\n]*?)[ \\t]*$");

    private static final Pattern PLAIN = Pattern.compile(NAME);
    private static final Pattern LOOKUP = Pattern.compile(
            "(?:(?:project|rootProject|providers|ext|extra)\\s*\\.\\s*)*(?:property|findProperty|gradleProperty|getProperty|get)\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*\\)(?:\\.get\\(\\)|\\.toString\\(\\))*");
    private static final Pattern BY_INDEX = Pattern.compile("(" + NAME + ")\\s*\\[\\s*[\"']([^\"']+)[\"']\\s*]");
    private static final String CATALOG = "catalog:";

    private final Map<String, Variable> all = new HashMap<>();

    Variables(Script build, GradleProject project) {
        Matcher property = PROPERTY.matcher(project.properties());
        while (property.find()) {
            add(property.group(1), property.group(2), File.PROPERTIES, property.start(2), property.end(2));
        }
        String code = build.code;
        Matcher m = ASSIGNED.matcher(code);
        while (m.find()) {
            addBuild(m.group(1), m, 3);
        }
        m = MAP.matcher(code);
        while (m.find()) {
            Matcher entry = MAP_ENTRY.matcher(code).region(m.end(), Math.max(m.end(), build.close(m.end() - 1)));
            while (entry.find()) {
                addBuild(m.group(1) + "." + entry.group(2), entry, 4);
            }
        }
        m = INDEXED.matcher(code);
        while (m.find()) {
            addBuild(m.group(2), m, 4);
        }
        m = SET.matcher(code);
        while (m.find()) {
            addBuild(m.group(2), m, 4);
        }
        m = BY_EXTRA.matcher(code);
        while (m.find()) {
            addBuild(m.group(1), m, 3);
        }
    }

    private void addBuild(String name, Matcher m, int group) {
        add(plainName(name), m.group(group), File.BUILD, m.start(group), m.end(group));
    }

    void addCatalog(String name, String value, int start, int end) {
        add(catalogName(name), value, File.CATALOG, start, end);
    }

    private void add(String name, String value, File file, int start, int end) {
        all.put(name, new Variable(name, value, new Span(file, start, end)));
    }

    Variable get(String name) {
        return name == null ? null : all.get(name);
    }

    /** All values that are not in the catalog, by name. */
    Map<String, String> values() {
        Map<String, String> values = new HashMap<>();
        all.forEach((name, variable) -> {
            if (!name.startsWith(CATALOG)) {
                values.put(name, variable.value());
            }
        });
        return values;
    }

    static String catalogName(String alias) {
        return CATALOG + alias.replaceAll("[-_]", ".");
    }

    private static String plainName(String name) {
        return name.replaceAll("^(?:(?:project|rootProject|ext|extra|gradle)\\.)+", "");
    }

    /** Works out what an expression such as "a:b:$version" or 'a:b:' + version stands for. */
    Value evaluate(Script script, Script.Part part) {
        Value value = new Value();
        int i = part.start();
        while (i < part.end()) {
            char c = script.code.charAt(i);
            if (Character.isWhitespace(c) || c == '+') {
                i++;
            } else if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < part.end() && script.shape.charAt(end) != c) {
                    end++;
                }
                string(script.code, i + 1, end, c == '"', value);
                i = end + 1;
            } else {
                int end = i;
                while (end < part.end() && script.shape.charAt(end) != '+') {
                    end = "([{".indexOf(script.shape.charAt(end)) >= 0 ? script.close(end) : end + 1;
                }
                Script.Part name = script.trim(i, Math.min(end, part.end()));
                variable(script.text(name), name.start(), name.end(), value);
                i = Math.max(end, i + 1);
            }
        }
        return value;
    }

    private void string(String code, int start, int end, boolean fillIn, Value value) {
        int plain = start;
        int i = start;
        while (i < end) {
            if (!fillIn || code.charAt(i) != '$' || i + 1 >= end) {
                i++;
                continue;
            }
            int close;
            String expression;
            if (code.charAt(i + 1) == '{') {
                close = code.indexOf('}', i);
                close = close < 0 || close > end ? end : close + 1;
                expression = code.substring(i + 2, Math.max(i + 2, close - 1)).strip();
            } else {
                Matcher m = PLAIN.matcher(code).region(i + 1, end);
                if (!m.lookingAt()) {
                    i++;
                    continue;
                }
                close = m.end();
                expression = m.group();
                // "$version.RELEASE" is a property in Groovy and plain text in Kotlin. Go by what exists.
                while (get(plainName(expression)) == null && expression.contains(".")) {
                    expression = expression.substring(0, expression.lastIndexOf('.'));
                    close = i + 1 + expression.length();
                }
            }
            plain(code, plain, i, value);
            variable(expression, i, close, value);
            i = close;
            plain = close;
        }
        plain(code, plain, end, value);
    }

    private static void plain(String code, int start, int end, Value value) {
        if (start < end) {
            int from = value.text.length();
            value.text.append(code, start, end);
            value.pieces.add(new Piece(from, value.text.length(), start, end, null));
        }
    }

    private void variable(String expression, int start, int end, Value value) {
        Variable found = get(nameOf(expression));
        if (found == null) {
            value.known = false;
            return;
        }
        int from = value.text.length();
        value.text.append(found.value());
        value.pieces.add(new Piece(from, value.text.length(), start, end, found.name()));
    }

    /** The name a piece of code refers to, whichever way it asks for it. */
    static String nameOf(String expression) {
        String text = expression.strip();
        Matcher lookup = LOOKUP.matcher(text);
        if (lookup.matches()) {
            return lookup.group(1);
        }
        if (text.startsWith("libs.versions.")) {
            return catalogName(text.substring("libs.versions.".length()).replaceAll("(?:\\.get\\(\\)|\\.toString\\(\\))+$", ""));
        }
        Matcher index = BY_INDEX.matcher(text);
        if (index.matches()) {
            String owner = plainName(index.group(1) + ".");
            return owner.isEmpty() || owner.equals(".") ? index.group(2) : owner + index.group(2);
        }
        return plainName(text.replaceAll("\\.toString\\(\\)$", ""));
    }
}
