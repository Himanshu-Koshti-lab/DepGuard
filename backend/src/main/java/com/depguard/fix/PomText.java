package com.depguard.fix;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A pom.xml as plain text, with the position of every element. Writing the file back through an XML
 * library would lose comments, blank lines and indentation, so changes are made in the text itself.
 * Each change returns a new object.
 */
final class PomText {

    /** Positions in the text: start is at "<", end is just after the closing ">". */
    record Element(String name, int start, int openEnd, int closeStart, int end, List<Element> children) {

        Element child(String wanted) {
            return children.stream().filter(c -> c.name().equals(wanted)).findFirst().orElse(null);
        }

        List<Element> all(String wanted) {
            return children.stream().filter(c -> c.name().equals(wanted)).toList();
        }

        boolean selfClosing() {
            return closeStart < 0;
        }
    }

    private static final Pattern TOKEN = Pattern.compile(
            "<!--.*?-->|<!\\[CDATA\\[.*?]]>|<\\?.*?\\?>|<!DOCTYPE[^>]*>"
                    + "|<(/?)([A-Za-z_][\\w:.\\-]*)((?:[^>\"']|\"[^\"]*\"|'[^']*')*)>",
            Pattern.DOTALL);
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    private final String text;
    private final Element project;

    PomText(String text) {
        this.text = text;
        this.project = parse(text);
    }

    @Override
    public String toString() {
        return text;
    }

    Element project() {
        return project;
    }

    /** Follows a path of element names down from the project, or returns null. */
    Element find(String... path) {
        Element current = project;
        for (String name : path) {
            current = current == null ? null : current.child(name);
        }
        return current;
    }

    /** The text inside an element without comments, or null when there is no such element. */
    String value(Element element) {
        if (element == null || element.selfClosing()) {
            return null;
        }
        String inner = COMMENT.matcher(text.substring(element.openEnd(), element.closeStart())).replaceAll("");
        return inner.strip();
    }

    PomText withValue(Element element, String value) {
        String inner = text.substring(element.openEnd(), element.closeStart());
        int from = 0;
        int to = inner.length();
        // Keeps line breaks around the value, unless a comment makes that unclear.
        if (!inner.contains("<!--") && !inner.isBlank()) {
            from = inner.length() - inner.stripLeading().length();
            to = inner.stripTrailing().length();
        }
        return new PomText(text.substring(0, element.openEnd() + from) + value + text.substring(element.openEnd() + to));
    }

    /** Adds lines as the last child of an element, indented like the rest of the file. */
    PomText append(Element parent, List<String> lines) {
        String newLine = newLine();
        String indent = childIndent(parent);
        if (parent.selfClosing()) {
            return new PomText(text.substring(0, parent.start()) + "<" + parent.name() + ">" + newLine
                    + block(lines, indent) + indentOf(parent.start()) + "</" + parent.name() + ">" + text.substring(parent.end()));
        }
        int lineStart = lineStart(parent.closeStart());
        if (lineStart > parent.openEnd() - 1 && text.substring(lineStart, parent.closeStart()).isBlank()) {
            return new PomText(text.substring(0, lineStart) + block(lines, indent) + text.substring(lineStart));
        }
        return new PomText(text.substring(0, parent.closeStart()) + newLine + block(lines, indent)
                + indentOf(parent.start()) + text.substring(parent.closeStart()));
    }

    /** Adds lines in front of an element that starts its own line, with a blank line if the file uses them. */
    PomText insertBefore(Element element, List<String> lines) {
        int lineStart = lineStart(element.start());
        if (!text.substring(lineStart, element.start()).isBlank()) {
            return new PomText(text.substring(0, element.start()) + newLine() + block(lines, "") + text.substring(element.start()));
        }
        boolean airy = text.substring(0, lineStart).replace("\r", "").endsWith("\n\n");
        return new PomText(text.substring(0, lineStart) + block(lines, indentOf(element.start())) + (airy ? newLine() : "")
                + text.substring(lineStart));
    }

    /** One step of indentation in this file. */
    String indentStep() {
        for (Element child : project.children()) {
            String indent = indentOf(child.start());
            if (!indent.isEmpty()) {
                return indent.substring(Math.min(indentOf(project.start()).length(), indent.length() - 1));
            }
        }
        return "  ";
    }

    private String childIndent(Element parent) {
        for (Element child : parent.children()) {
            if (text.substring(lineStart(child.start()), child.start()).isBlank()) {
                return indentOf(child.start());
            }
        }
        return indentOf(parent.start()) + indentStep();
    }

    private String block(List<String> lines, String indent) {
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            out.append(indent).append(line).append(newLine());
        }
        return out.toString();
    }

    private String newLine() {
        return text.contains("\r\n") ? "\r\n" : "\n";
    }

    private int lineStart(int position) {
        return text.lastIndexOf('\n', position - 1) + 1;
    }

    private String indentOf(int position) {
        String before = text.substring(lineStart(position), position);
        return before.substring(0, before.length() - before.stripLeading().length());
    }

    private static Element parse(String text) {
        record Open(String name, int start, int openEnd, List<Element> children) {}
        Deque<Open> open = new ArrayDeque<>();
        Matcher token = TOKEN.matcher(text);
        while (token.find()) {
            String name = token.group(2);
            if (name == null) {
                continue;
            }
            Element done;
            if (!token.group(1).isEmpty()) {
                Open element = open.isEmpty() ? null : open.pop();
                if (element == null || !element.name().equals(name)) {
                    throw new IllegalArgumentException("</" + name + "> does not match an open element");
                }
                done = new Element(name, element.start(), element.openEnd(), token.start(), token.end(), element.children());
            } else if (token.group(3).endsWith("/")) {
                done = new Element(name, token.start(), token.end(), -1, token.end(), List.of());
            } else {
                open.push(new Open(name, token.start(), token.end(), new ArrayList<>()));
                continue;
            }
            if (open.isEmpty()) {
                return done;
            }
            open.peek().children().add(done);
        }
        throw new IllegalArgumentException("The file has no complete <project> element");
    }
}
