package com.depguard.gradle;

import com.depguard.gradle.Declared.VersionText;
import com.depguard.gradle.GradleProject.File;
import com.depguard.gradle.GradleProject.Span;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a version catalog, normally gradle/libs.versions.toml. */
final class Catalog {

    record Library(String group, String artifact, VersionText version, boolean strict) {}

    private static final Pattern SECTION = Pattern.compile("^\\s*\\[\\s*([\\w-]+)\\s*]\\s*(?:#.*)?$");
    private static final Pattern ENTRY = Pattern.compile("^\\s*[\"']?([\\w.-]+)[\"']?\\s*=\\s*(.*)$");
    private static final Pattern TEXT = Pattern.compile("^([\"'])([^\"']*)\\1");
    private static final Pattern PART = Pattern.compile("([\\w.-]+)\\s*=\\s*([\"'])([^\"']*)\\2");
    private static final Pattern REFERENCE = Pattern.compile("version\\.ref\\s*=\\s*([\"'])([^\"']*)\\1|version\\s*=\\s*\\{\\s*ref\\s*=\\s*([\"'])([^\"']*)\\3\\s*}");
    private static final Pattern RICH = Pattern.compile("\\b(strictly|require|prefer)\\s*=\\s*([\"'])([^\"']*)\\2");
    private static final Pattern QUOTED = Pattern.compile("[\"']([^\"']+)[\"']");

    private final Map<String, Library> libraries = new HashMap<>();
    private final Map<String, List<String>> bundles = new HashMap<>();
    private final Map<String, VersionText> plugins = new HashMap<>();
    private final Map<String, String> pluginIds = new HashMap<>();
    private final Map<String, Set<String>> users = new HashMap<>();
    private final Variables variables;

    Catalog(String text, Variables variables) {
        this.variables = variables;
        // Versions can stand below the libraries that use them, so they are read first.
        each(text, "versions", (name, start, end) -> {
            String value = text.substring(start, end);
            Matcher plain = TEXT.matcher(value);
            Matcher rich = RICH.matcher(value);
            if (plain.find()) {
                variables.addCatalog(name, plain.group(2), start + plain.start(2), start + plain.end(2));
            } else if (rich.find()) {
                variables.addCatalog(name, rich.group(3), start + rich.start(3), start + rich.end(3));
            }
        });
        each(text, "libraries", (name, start, end) -> library(alias(name), text.substring(start, end), start));
        each(text, "plugins", (name, start, end) -> plugin(alias(name), text.substring(start, end), start));
        each(text, "bundles", (name, start, end) -> {
            List<String> members = new ArrayList<>();
            Matcher member = QUOTED.matcher(text.substring(start, end));
            while (member.find()) {
                members.add(alias(member.group(1)));
            }
            bundles.put(alias(name), members);
        });
    }

    private interface Entry {
        void read(String name, int start, int end);
    }

    private static void each(String text, String wanted, Entry entry) {
        String section = "";
        int lineStart = 0;
        while (lineStart < text.length()) {
            int lineEnd = text.indexOf('\n', lineStart);
            lineEnd = lineEnd < 0 ? text.length() : lineEnd;
            String line = text.substring(lineStart, lineEnd);
            Matcher header = SECTION.matcher(line);
            Matcher matcher = ENTRY.matcher(line);
            if (header.matches()) {
                section = header.group(1);
            } else if (section.equals(wanted) && !line.stripLeading().startsWith("#") && matcher.matches()) {
                int start = lineStart + matcher.start(2);
                if (matcher.group(2).startsWith("[")) {
                    int close = text.indexOf(']', start); // a list may run over several lines
                    lineEnd = close < 0 ? lineEnd : Math.max(lineEnd, close + 1);
                }
                entry.read(matcher.group(1), start, lineEnd);
            }
            lineStart = lineEnd + 1;
        }
    }

    private void library(String alias, String text, int offset) {
        Matcher plain = TEXT.matcher(text);
        if (plain.find()) {
            String[] parts = plain.group(2).split(":");
            if (parts.length >= 3) {
                int start = offset + plain.start(2) + parts[0].length() + parts[1].length() + 2;
                libraries.put(alias, new Library(parts[0], parts[1], written(parts[2], start), false));
            } else if (parts.length == 2) {
                libraries.put(alias, new Library(parts[0], parts[1], null, false));
            }
            return;
        }
        Map<String, String> parts = parts(text);
        String module = parts.getOrDefault("module", parts.get("group") + ":" + parts.get("name"));
        String[] name = module.split(":");
        if (name.length == 2) {
            libraries.put(alias, new Library(name[0], name[1], version(text, offset), text.contains("strictly")));
            note(text, name[0]);
        }
    }

    private void plugin(String alias, String text, int offset) {
        Matcher plain = TEXT.matcher(text);
        if (plain.find()) {
            int colon = plain.group(2).lastIndexOf(':');
            if (colon > 0) {
                pluginIds.put(alias, plain.group(2).substring(0, colon));
                plugins.put(alias, written(plain.group(2).substring(colon + 1), offset + plain.start(2) + colon + 1));
            }
            return;
        }
        String id = parts(text).get("id");
        pluginIds.put(alias, id);
        note(text, String.valueOf(id));
        plugins.put(alias, version(text, offset));
    }

    private static Map<String, String> parts(String text) {
        Map<String, String> parts = new HashMap<>();
        Matcher part = PART.matcher(text);
        while (part.find()) {
            parts.putIfAbsent(part.group(1), part.group(3));
        }
        return parts;
    }

    private VersionText version(String text, int offset) {
        Matcher reference = REFERENCE.matcher(text);
        if (reference.find()) {
            String name = reference.group(2) != null ? reference.group(2) : reference.group(4);
            Variables.Variable variable = variables.get(Variables.catalogName(name));
            return variable == null ? null : new VersionText(variable.value(), variable,
                    new Span(File.CATALOG, offset + reference.start(), offset + reference.end()), "version = \"", "\"");
        }
        Matcher rich = RICH.matcher(text);
        if (rich.find()) {
            return written(rich.group(3), offset + rich.start(3));
        }
        Matcher part = PART.matcher(text);
        while (part.find()) {
            if (part.group(1).equals("version")) {
                return written(part.group(3), offset + part.start(3));
            }
        }
        return null;
    }

    private static VersionText written(String value, int start) {
        return new VersionText(value, null, new Span(File.CATALOG, start, start + value.length()), "", "");
    }

    private static String alias(String name) {
        return name.replaceAll("[-_]", ".");
    }

    private void note(String text, String group) {
        Matcher reference = REFERENCE.matcher(text);
        if (reference.find()) {
            String name = reference.group(2) != null ? reference.group(2) : reference.group(4);
            users.computeIfAbsent(Variables.catalogName(name), n -> new HashSet<>()).add(group);
        }
    }

    /** The groups of the libraries and plugins that take their version from the given entry. */
    Set<String> users(String version) {
        return users.getOrDefault(version, Set.of());
    }

    Library library(String accessor) {
        return libraries.get(accessor);
    }

    List<String> bundle(String accessor) {
        return bundles.get(accessor);
    }

    /** The version of a plugin that is applied with alias(libs.plugins.x), if it is the wanted one. */
    VersionText plugin(String accessor, String id) {
        return id.equals(pluginIds.get(accessor)) ? plugins.get(accessor) : null;
    }

    boolean isPlugin(String accessor, String id) {
        return id.equals(pluginIds.get(accessor));
    }
}
