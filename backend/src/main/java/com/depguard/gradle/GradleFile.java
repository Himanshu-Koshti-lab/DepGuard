package com.depguard.gradle;

import com.depguard.gradle.Declared.Origin;
import com.depguard.gradle.Declared.VersionText;
import com.depguard.gradle.GradleProject.File;
import com.depguard.gradle.GradleProject.Span;
import com.depguard.gradle.Request.Kind;
import com.depguard.gradle.Script.Part;
import com.depguard.gradle.Script.Statement;
import com.depguard.resolve.LibraryReader.Exclusion;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a Gradle project's files say about libraries. The build is read, not run. */
final class GradleFile {

    static final String BOOT = "org.springframework.boot";
    static final String BOOT_BOM = "spring-boot-dependencies";
    private static final String KOTLIN = "org.jetbrains.kotlin";

    /** @param configuration the configuration the rule is for, or null for all */
    record Excluded(String configuration, Exclusion exclusion) {}

    final GradleProject project;
    final Script script;
    final Variables variables;
    final List<Declared> declared = new ArrayList<>();
    final List<Excluded> excluded = new ArrayList<>();
    final Set<String> notices = new LinkedHashSet<>();

    /** True when Spring's plugin sets versions, which then beat whatever libraries ask for. */
    final boolean springManagement;

    private final Catalog catalog;
    private VersionText bootVersion;
    private int otherProjects;

    GradleFile(GradleProject project) {
        this.project = project;
        this.script = new Script(project.build());
        this.variables = new Variables(script, project);
        this.catalog = new Catalog(project.catalog(), variables);
        this.springManagement = applies("io.spring.dependency-management");
        bootPlugin();
        kotlinLibrary();
        top(script.whole());
        if (bootVersion != null && springManagement) {
            // Spring's plugin adds this bom by itself. Boms named in the file come later and win.
            declared.add(0, new Declared(Origin.MANAGED_BOM, bootBom(Kind.PLATFORM), bootVersion));
        }
        if (otherProjects > 0) {
            notices.add("This build also uses " + (otherProjects == 1 ? "another project" : otherProjects + " other projects")
                    + " of yours. What they bring in is not shown. Paste their build files to see them.");
        }
    }

    /** True when Spring's plugin decides on versions, whether through its block or by being applied. */
    boolean managedBySpring() {
        return springManagement || declared.stream().anyMatch(d -> d.origin() == Origin.MANAGED || d.origin() == Origin.MANAGED_BOM);
    }

    /** The groups of everything in the catalog that uses a version, whether this build needs it or not. */
    Set<String> catalogUsers(String version) {
        return catalog.users(version);
    }

    /** Every top-level block with a name, such as all dependencies { } blocks. */
    List<Part> blocks(String name) {
        return script.statements(script.whole()).stream()
                .filter(s -> s.name().equals(name) && s.body() != null).map(Statement::body).toList();
    }

    // ---- Plugins ----

    private boolean applies(String id) {
        if (Pattern.compile("[\"']" + Pattern.quote(id) + "[\"']").matcher(script.code).find()) {
            return true;
        }
        Matcher alias = PLUGIN_ALIAS.matcher(script.code);
        while (alias.find()) {
            if (catalog.isPlugin(alias.group(1), id)) {
                return true;
            }
        }
        return false;
    }

    private static final Pattern PLUGIN_ALIAS = Pattern.compile("\\blibs\\.plugins\\.([\\w.]+)");

    private VersionText pluginVersion(String id, String shortForm) {
        Matcher direct = Pattern.compile("(?:\\bid\\s*\\(?\\s*[\"']" + Pattern.quote(id) + "[\"']\\s*\\)?"
                + (shortForm == null ? "" : "|" + shortForm) + ")\\s*version\\s*\\(?\\s*").matcher(script.code);
        if (direct.find()) {
            int start = direct.end();
            int end = start;
            if (start < script.shape.length() && "\"'".indexOf(script.shape.charAt(start)) >= 0) {
                end = script.shape.indexOf(script.shape.charAt(start), start + 1) + 1;
            } else {
                while (end < script.shape.length() && ")\r\n; \t".indexOf(script.shape.charAt(end)) < 0) {
                    end++;
                }
            }
            return end <= start ? null : version(new Part(start, end));
        }
        Matcher alias = PLUGIN_ALIAS.matcher(script.code);
        while (alias.find()) {
            VersionText found = catalog.plugin(alias.group(1), id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private void bootPlugin() {
        bootVersion = pluginVersion(BOOT, null);
        if (bootVersion == null) {
            // The old way: buildscript { dependencies { classpath 'org.springframework.boot:spring-boot-gradle-plugin:x' } }
            Matcher old = Pattern.compile("\\bclasspath\\s*\\(?\\s*(?=[\"']" + Pattern.quote(BOOT + ":spring-boot-gradle-plugin:") + ")")
                    .matcher(script.code);
            if (old.find()) {
                Part line = script.trim(old.end(), endOfArgument(old.end()));
                Coordinate c = coordinate(line);
                bootVersion = c == null ? null : c.version();
            }
        }
        if (bootVersion != null) {
            declared.add(new Declared(Origin.PLUGIN, bootBom(Kind.CONSTRAINT), bootVersion));
        }
    }

    private int endOfArgument(int i) {
        while (i < script.shape.length() && ")\r\n;".indexOf(script.shape.charAt(i)) < 0) {
            i++;
        }
        return i;
    }

    private Request bootBom(Kind kind) {
        return Request.library(BOOT, BOOT_BOM, bootVersion.value()).as(kind);
    }

    /** The Kotlin plugin adds the standard library in its own version. */
    private void kotlinLibrary() {
        VersionText kotlin = pluginVersion(KOTLIN + ".jvm", "\\bkotlin\\s*\\(\\s*\"jvm\"\\s*\\)");
        if (kotlin != null) {
            declared.add(new Declared(Origin.DEPENDENCY, configured(
                    Request.library(KOTLIN, "kotlin-stdlib", kotlin.value()), "implementation"), kotlin));
        }
        this.kotlinVersion = kotlin;
    }

    private VersionText kotlinVersion;

    // ---- Blocks ----

    private void top(Part part) {
        for (Statement s : script.statements(part)) {
            switch (s.name()) {
                case "dependencies" -> inBody(s, body -> dependencies(body, Kind.LIBRARY));
                case "dependencyManagement" -> inBody(s, this::springBlock);
                case "allprojects", "subprojects" -> inBody(s, this::top);
                case "configurations" -> inBody(s, this::configurations);
                case "configurations.all", "configurations.configureEach" -> inBody(s, body -> rules(body, null));
                case "configurations.all*.exclude" -> exclusions(List.of(s)).forEach(e -> excluded.add(new Excluded(null, e)));
                default -> {
                    if (s.name().startsWith("configurations.") && s.body() != null) {
                        rules(s.body(), s.name().substring("configurations.".length()));
                    }
                }
            }
        }
    }

    private static void inBody(Statement s, java.util.function.Consumer<Part> action) {
        if (s.body() != null) {
            action.accept(s.body());
        }
    }

    private void configurations(Part body) {
        for (Statement s : script.statements(body)) {
            if (s.name().equals("all*.exclude")) {
                exclusions(List.of(s)).forEach(e -> excluded.add(new Excluded(null, e)));
            } else if (s.body() != null) {
                boolean all = s.name().equals("all") || s.name().equals("configureEach");
                rules(s.body(), all ? null : s.name());
            }
        }
    }

    private void rules(Part body, String configuration) {
        List<Statement> statements = script.statements(body);
        exclusions(statements).forEach(e -> excluded.add(new Excluded(configuration, e)));
        for (Statement s : statements) {
            if (s.name().equals("resolutionStrategy") && s.body() != null) {
                script.statements(s.body()).forEach(this::strategy);
            } else if (s.name().startsWith("resolutionStrategy.")) {
                strategy(new Statement(s.name().substring("resolutionStrategy.".length()), s.start(), s.end(), s.arguments(), s.body()));
            }
        }
    }

    private void strategy(Statement s) {
        if (s.name().equals("force")) {
            for (Part argument : s.arguments()) {
                Coordinate c = coordinate(argument);
                if (c != null && c.version() != null) {
                    declared.add(new Declared(Origin.FORCED, Request.library(c.group(), c.artifact(), c.version().value()), c.version()));
                }
            }
        } else if (s.name().equals("eachDependency") || s.name().equals("dependencySubstitution")) {
            notices.add("This build changes versions with its own code (" + s.name() + "). That code is not run here, so some versions can differ.");
        }
    }

    private void springBlock(Part body) {
        for (Statement s : script.statements(body)) {
            if (s.name().equals("imports") && s.body() != null) {
                for (Statement bom : script.statements(s.body())) {
                    if (bom.name().equals("mavenBom") && !bom.arguments().isEmpty()) {
                        Coordinate c = coordinate(bom.arguments().get(0));
                        if (c != null && c.version() != null) {
                            declared.add(new Declared(Origin.MANAGED_BOM,
                                    Request.library(c.group(), c.artifact(), c.version().value()).as(Kind.PLATFORM), c.version()));
                        } else if (c == null || !c.artifact().equals(BOOT_BOM)) {
                            unread(bom.arguments().get(0));
                        }
                    }
                }
            } else if (s.name().equals("dependencies") && s.body() != null) {
                for (Statement entry : script.statements(s.body())) {
                    if (entry.name().equals("dependency")) {
                        coordinates(entry.arguments()).forEach(this::managed);
                    } else if (entry.name().equals("dependencySet") && entry.body() != null) {
                        Named set = named(entry.arguments());
                        VersionText version = set.version();
                        for (Statement member : script.statements(entry.body())) {
                            if (member.name().equals("entry") && set.group() != null && version != null && !member.arguments().isEmpty()) {
                                managed(new Coordinate(set.group(), text(member.arguments().get(0)), version, null, null));
                            }
                        }
                    }
                }
            }
        }
    }

    private void managed(Coordinate c) {
        if (c.version() != null) {
            declared.add(new Declared(Origin.MANAGED, Request.library(c.group(), c.artifact(), c.version().value()), c.version()));
        }
    }

    // ---- Dependencies ----

    private static final Set<String> NOT_DEPENDENCIES = Set.of("def", "val", "var", "if", "else", "for", "modules", "components",
            "attributesSchema", "artifactTypes", "println", "final", "String", "because");

    private void dependencies(Part body, Kind kind) {
        for (Statement s : script.statements(body)) {
            if (s.name().equals("constraints") && s.body() != null) {
                dependencies(s.body(), Kind.CONSTRAINT);
                continue;
            }
            if (s.name().equals("if") || s.name().equals("else")) {
                notices.add("The dependencies inside an \"if\" are not shown, because the build is read and not run.");
                continue;
            }
            if (NOT_DEPENDENCIES.contains(s.name()) || s.name().contains(".") || s.arguments().isEmpty()) {
                continue;
            }
            String configuration = s.name();
            List<Part> arguments = s.arguments();
            if (configuration.equals("add") && arguments.size() > 1) {
                configuration = text(arguments.get(0));
                arguments = arguments.subList(1, arguments.size());
            }
            Part closure = s.body();
            if (isNamed(arguments)) {
                Named n = named(arguments);
                if (n.group() != null && n.artifact() != null) {
                    add(new Coordinate(n.group(), n.artifact(), n.version(), n.classifier(), n.type()), configuration, kind, closure);
                } else {
                    unread(new Part(arguments.get(0).start(), arguments.get(arguments.size() - 1).end()));
                }
            } else if ((arguments.size() == 2 || arguments.size() == 3) && arguments.stream().limit(2)
                    .allMatch(a -> script.code.charAt(a.start()) == '"' && !text(a).contains(":"))) {
                // Kotlin: implementation("group", "artifact", "version")
                add(new Coordinate(text(arguments.get(0)), text(arguments.get(1)),
                        arguments.size() == 3 ? version(arguments.get(2)) : null, null, null), configuration, kind, closure);
            } else {
                for (Part argument : arguments) {
                    argument(argument, configuration, kind, closure);
                }
            }
        }
    }

    private static final Pattern CALL = Pattern.compile("(?:project\\.|dependencies\\.)*(platform|enforcedPlatform|kotlin|project|testFixtures|files|fileTree|gradleApi|localGroovy|gradleTestKit|npm)\\s*\\(");
    private static final Pattern LIBS = Pattern.compile("libs((?:\\.\\w+)+?)(?:\\.get\\(\\))?");

    private void argument(Part argument, String configuration, Kind kind, Part closure) {
        String text = script.text(argument);
        Matcher call = CALL.matcher(text);
        if (call.lookingAt()) {
            Part inner = script.trim(argument.start() + call.end(), script.close(argument.start() + call.end() - 1) - 1);
            switch (call.group(1)) {
                case "platform" -> argument(inner, configuration, kind == Kind.CONSTRAINT ? kind : Kind.PLATFORM, closure);
                case "enforcedPlatform" -> argument(inner, configuration, Kind.ENFORCED_PLATFORM, closure);
                case "kotlin" -> kotlinModule(inner, configuration, kind, closure);
                case "project", "testFixtures" -> otherProjects++;
                default -> { } // Files on disk and Gradle's own classes are not libraries from a repository.
            }
            return;
        }
        if (text.endsWith("BOM_COORDINATES")) {
            if (bootVersion == null) {
                unread(argument);
            } else {
                Kind platform = kind == Kind.LIBRARY ? Kind.PLATFORM : kind;
                declared.add(new Declared(Origin.PLATFORM, configured(bootBom(platform), configuration), bootVersion));
            }
            return;
        }
        Matcher libs = LIBS.matcher(text);
        if (libs.matches()) {
            fromCatalog(libs.group(1).substring(1), argument, configuration, kind, closure);
            return;
        }
        if (text.startsWith("projects.")) {
            otherProjects++;
            return;
        }
        Coordinate c = coordinate(argument);
        if (c == null) {
            unread(argument);
        } else {
            add(c, configuration, kind, closure);
        }
    }

    private void fromCatalog(String accessor, Part argument, String configuration, Kind kind, Part closure) {
        List<String> names = List.of(accessor);
        if (accessor.startsWith("bundles.")) {
            names = catalog.bundle(accessor.substring("bundles.".length()));
        }
        if (names == null || names.stream().anyMatch(n -> catalog.library(n) == null)) {
            notices.add(project.catalog().isBlank()
                    ? "This build takes libraries from a version catalog. Add your libs.versions.toml to see them."
                    : "Skipped " + script.text(argument) + ", because it is not in the libs.versions.toml you added.");
            return;
        }
        for (String name : names) {
            Catalog.Library library = catalog.library(name);
            add(new Coordinate(library.group(), library.artifact(), library.version(), null, null), configuration, kind, closure,
                    library.strict());
        }
    }

    private void kotlinModule(Part inner, String configuration, Kind kind, Part closure) {
        List<Part> arguments = new ArrayList<>();
        script.split(inner.start(), inner.end(), arguments);
        if (!arguments.isEmpty()) {
            VersionText version = arguments.size() > 1 ? version(arguments.get(1)) : kotlinVersion;
            add(new Coordinate(KOTLIN, "kotlin-" + text(arguments.get(0)), version, null, null), configuration, kind, closure);
        }
    }

    private void add(Coordinate c, String configuration, Kind kind, Part closure) {
        add(c, configuration, kind, closure, false);
    }

    private void add(Coordinate c, String configuration, Kind kind, Part closure, boolean strictAlready) {
        VersionText version = c.version();
        boolean strict = strictAlready;
        boolean transitive = c.type() == null; // "a:b:1@jar" means the file alone
        List<Exclusion> exclusions = List.of();
        if (closure != null) {
            List<Statement> inside = script.statements(closure);
            exclusions = exclusions(inside);
            transitive &= !Pattern.compile("\\b(?:transitive|isTransitive)\\s*=\\s*false").matcher(script.text(closure)).find();
            for (Statement s : inside) {
                if (s.name().equals("version") && s.body() != null) {
                    for (Statement rich : script.statements(s.body())) {
                        if (List.of("strictly", "require", "prefer").contains(rich.name()) && !rich.arguments().isEmpty()) {
                            version = version(rich.arguments().get(0));
                            strict |= rich.name().equals("strictly");
                        }
                    }
                }
            }
        }
        String value = version == null ? null : version.value();
        if (value != null && value.endsWith("!!")) { // short for strictly
            value = value.substring(0, value.length() - 2);
            strict = true;
            Span here = version.here();
            version = new VersionText(value, version.variable(),
                    new Span(here.file(), here.start(), here.end() - (version.variable() == null ? 2 : 0)), version.before(), version.after());
        }
        Request request = new Request(c.group(), c.artifact(), value, kind, strict, transitive, c.classifier(),
                c.type(), exclusions, configuration);
        Origin origin = switch (kind) {
            case LIBRARY -> Origin.DEPENDENCY;
            case CONSTRAINT -> Origin.CONSTRAINT;
            default -> Origin.PLATFORM;
        };
        declared.add(new Declared(origin, request, version));
    }

    private static Request configured(Request r, String configuration) {
        return new Request(r.group(), r.artifact(), r.version(), r.kind(), r.strict(), r.transitive(), r.classifier(), r.type(),
                r.exclusions(), configuration);
    }

    private void unread(Part part) {
        String text = script.text(part).replaceAll("\\s+", " ");
        if (text.length() > 80) {
            text = text.substring(0, 80) + "…";
        }
        notices.add("Skipped " + text + ", because its value is not in the files you pasted.");
    }

    private List<Exclusion> exclusions(List<Statement> statements) {
        List<Exclusion> found = new ArrayList<>();
        for (Statement s : statements) {
            if (!s.name().equals("exclude") && !s.name().endsWith("*.exclude")) {
                continue;
            }
            if (isNamed(s.arguments())) {
                String group = null;
                String module = null;
                for (Part argument : s.arguments()) {
                    Matcher m = NAMED.matcher(script.text(argument));
                    if (m.lookingAt()) {
                        String value = text(script.trim(argument.start() + m.end(), argument.end()));
                        group = m.group(1).equals("group") ? value : group;
                        module = m.group(1).equals("module") ? value : module;
                    }
                }
                found.add(new Exclusion(group, module));
            } else if (!s.arguments().isEmpty()) {
                found.add(new Exclusion(text(s.arguments().get(0)), s.arguments().size() > 1 ? text(s.arguments().get(1)) : null));
            }
        }
        return found;
    }

    // ---- Coordinates and versions ----

    private record Coordinate(String group, String artifact, VersionText version, String classifier, String type) {}

    private record Named(String group, String artifact, VersionText version, String classifier, String type) {}

    private static final Pattern NAMED = Pattern.compile("(group|name|version|classifier|ext|module)\\s*[:=]\\s*(?!=)");

    private boolean isNamed(List<Part> arguments) {
        return !arguments.isEmpty() && arguments.stream().allMatch(a -> NAMED.matcher(script.text(a)).lookingAt());
    }

    private Named named(List<Part> arguments) {
        String group = null;
        String name = null;
        String classifier = null;
        String type = null;
        VersionText version = null;
        for (Part argument : arguments) {
            Matcher m = NAMED.matcher(script.text(argument));
            if (!m.lookingAt()) {
                continue;
            }
            Part value = script.trim(argument.start() + m.end(), argument.end());
            switch (m.group(1)) {
                case "group" -> group = text(value);
                case "name" -> name = text(value);
                case "classifier" -> classifier = text(value);
                case "ext" -> type = text(value);
                case "version" -> version = version(value);
                default -> { }
            }
        }
        return new Named(group, name, version, classifier, type);
    }

    private List<Coordinate> coordinates(List<Part> arguments) {
        if (isNamed(arguments)) {
            Named n = named(arguments);
            return n.group() == null || n.artifact() == null ? List.of()
                    : List.of(new Coordinate(n.group(), n.artifact(), n.version(), null, null));
        }
        List<Coordinate> found = new ArrayList<>();
        for (Part argument : arguments) {
            Coordinate c = coordinate(argument);
            if (c == null) {
                unread(argument);
            } else {
                found.add(c);
            }
        }
        return found;
    }

    /** Reads "group:artifact:version", or returns null when it is something else or can't be worked out. */
    private Coordinate coordinate(Part part) {
        Variables.Value value = variables.evaluate(script, part);
        String text = value.text.toString();
        String type = null;
        int at = text.lastIndexOf('@');
        if (at > 0) {
            type = text.substring(at + 1);
            text = text.substring(0, at);
        }
        List<String> parts = Arrays.asList(text.split(":", -1));
        if (!value.known || parts.size() < 2 || parts.size() > 4 || !parts.get(0).matches("[\\w.\\-]+")
                || !parts.get(1).matches("[\\w.\\-]+")) {
            return null;
        }
        VersionText version = null;
        if (parts.size() > 2 && !parts.get(2).isEmpty()) {
            int from = parts.get(0).length() + parts.get(1).length() + 2;
            version = version(value, parts.get(2), from, from + parts.get(2).length());
        }
        return new Coordinate(parts.get(0), parts.get(1), version, parts.size() > 3 ? parts.get(3) : null, type);
    }

    private VersionText version(Part part) {
        Variables.Value value = variables.evaluate(script, part);
        return value.known && !value.text.isEmpty() ? version(value, value.text.toString(), 0, value.text.length()) : null;
    }

    private VersionText version(Variables.Value value, String text, int from, int to) {
        String variable = value.variableAt(from, to);
        int[] source = value.sourceOf(from, to);
        if (source == null) {
            return new VersionText(text, variables.get(variable), null, "", "");
        }
        // A bare name, as in 'a:b:' + version, needs quotes when a written-out version takes its place.
        boolean bare = script.shape.charAt(source[0]) != ' ' && variable != null && !insideString(source[0]);
        String quote = quote();
        return new VersionText(text, variables.get(variable), new Span(File.BUILD, source[0], source[1]),
                bare ? quote : "", bare ? quote : "");
    }

    private boolean insideString(int position) {
        return script.code.charAt(position) != script.shape.charAt(position);
    }

    private String text(Part part) {
        return variables.evaluate(script, part).text.toString();
    }

    /** The kind of quote this file prefers. */
    String quote() {
        long single = script.shape.chars().filter(c -> c == '\'').count();
        long both = script.shape.chars().filter(c -> c == '"').count();
        return single > both ? "'" : "\"";
    }
}
