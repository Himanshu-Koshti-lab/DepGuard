package com.depguard.gradle;

import com.depguard.fix.FixRounds;
import com.depguard.fix.FixRounds.Look;
import com.depguard.fix.FixRounds.Move;
import com.depguard.fix.FixRounds.Outcome;
import com.depguard.fix.FixRounds.Place;
import com.depguard.fix.FixRounds.Project;
import com.depguard.fix.FixRounds.Used;
import com.depguard.fix.Level;
import com.depguard.gradle.Declared.Origin;
import com.depguard.gradle.Declared.VersionText;
import com.depguard.gradle.GradleProject.File;
import com.depguard.gradle.GradleProject.Span;
import com.depguard.gradle.Script.Part;
import com.depguard.gradle.Script.Statement;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.TreeResult.Node;
import com.depguard.security.VulnerabilityService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Changes the files of a Gradle project so that their known vulnerabilities go away. A version is
 * raised where it is set: in the build file, in gradle.properties or in the version catalog. Only a
 * jar that is in none of them gets a new entry, a constraint.
 */
public class GradleFixer {

    private final GradleService gradle;
    private final DependencyTreeService repositories;
    private final VulnerabilityService vulnerabilities;

    public GradleFixer(GradleService gradle, DependencyTreeService repositories, VulnerabilityService vulnerabilities) {
        this.gradle = gradle;
        this.repositories = repositories;
        this.vulnerabilities = vulnerabilities;
    }

    /** @param limit the largest step any jar in the tree may take */
    public GradleFixResult fix(GradleProject project, Level limit) {
        Outcome<GradleProject> done = new FixRounds<>(new Files(), vulnerabilities, limit).fix(project);
        return new GradleFixResult(done.files(), done.limit(), done.changes(), done.before(), done.remaining(), done.notices());
    }

    private final class Files implements Project<GradleProject> {

        private final Map<GradleProject, List<Used>> seen = new HashMap<>();

        @Override
        public Look look(GradleProject files) {
            GradleResult result = gradle.resolve(files);
            List<Used> jars = new ArrayList<>();
            result.classpaths().forEach(c -> collect(c.key(), c.tree(), jars));
            seen.put(files, jars);
            return new Look(jars, result.notices());
        }

        private void collect(String classpath, List<Node> nodes, List<Used> into) {
            for (Node node : nodes) {
                if (node.status().equals("used") && !node.type().equals("platform")) {
                    into.add(new Used(classpath, node));
                }
                collect(classpath, node.children(), into);
            }
        }

        @Override
        public Place placeFor(GradleProject files, Move move) {
            return place(new GradleFile(files), move, seen.getOrDefault(files, List.of()));
        }

        @Override
        public GradleProject apply(GradleProject files, Place place, Move move) {
            return change(new GradleFile(files), place, move.to(), move.used().name());
        }

        @Override
        public String releaseFrom(String groupId, String artifactId, String wanted) {
            return repositories.releaseFrom(groupId, artifactId, wanted);
        }
    }

    private static final List<Origin> SET_MANY = List.of(Origin.PLUGIN, Origin.PLATFORM, Origin.MANAGED_BOM);

    private Place place(GradleFile file, Move move, List<Used> jars) {
        String name = move.used().name();
        // The Spring Boot plugin, a platform or a bom that carries this version and was published in the new one.
        for (Origin origin : SET_MANY) {
            for (Declared d : file.declared) {
                if (d.origin() == origin && canChange(file, d) && releasedTogether(d, move)) {
                    return written(file, d, FixRounds.DECIDES_MANY);
                }
            }
        }
        // What is forced wins over everything else, so that is where the change has to be made.
        for (Origin origin : List.of(Origin.FORCED, Origin.DEPENDENCY, Origin.MANAGED, Origin.CONSTRAINT)) {
            for (Declared d : file.declared) {
                if (d.origin() == origin && d.request().name().equals(name) && canChange(file, d) && reaches(d, move)) {
                    return written(file, d, FixRounds.IN_FILES);
                }
            }
        }
        return new Place(FixRounds.NEW_ENTRY, "added", name,
                file.managedBySpring() ? "spring" : configurationFor(file, move, jars));
    }

    /** An entry for another classpath has no say here, for example an annotation processor. */
    private static boolean reaches(Declared d, Move move) {
        String configuration = d.request().configuration();
        return configuration == null
                || Classpaths.of(configuration).stream().anyMatch(kind -> kind.key().equals(move.used().classpath()));
    }

    private boolean releasedTogether(Declared d, Move move) {
        Request r = d.request();
        Node jar = move.jar();
        return jar.version().equals(d.version().value())
                && (jar.groupId().equals(r.group()) || jar.groupId().startsWith(r.group() + "."))
                && move.to().equals(repositories.releaseFrom(r.group(), r.artifact(), move.to()));
    }

    private static boolean canChange(GradleFile file, Declared d) {
        return d.version() != null && (d.version().here() != null || ownVariable(file, d) != null);
    }

    private static Place written(GradleFile file, Declared d, int round) {
        Variables.Variable variable = ownVariable(file, d);
        if (variable != null) {
            return new Place(round, "property", variable.name().replaceFirst("^catalog:", ""), variable.name());
        }
        String where = switch (d.origin()) {
            case PLUGIN -> "plugin";
            case PLATFORM, MANAGED_BOM -> "bom";
            case DEPENDENCY -> "version";
            case FORCED -> "forced";
            case MANAGED -> "managed";
            case CONSTRAINT -> "constraint";
        };
        return new Place(round, where, d.request().name(), d.origin().name());
    }

    private GradleProject change(GradleFile file, Place place, String version, String jar) {
        if (place.round() == FixRounds.NEW_ENTRY) {
            String[] name = jar.split(":");
            return place.detail().equals("spring")
                    ? addToSpringManagement(file, name[0] + ":" + name[1] + ":" + version)
                    : addConstraint(file, place.detail(), name[0] + ":" + name[1] + ":" + version);
        }
        if (place.where().equals("property")) {
            return file.project.with(file.variables.get(place.detail()).span(), version);
        }
        // Later spots first, so that the positions of the earlier ones stay right.
        GradleProject changed = file.project;
        List<VersionText> spots = file.declared.stream()
                .filter(d -> d.origin().name().equals(place.detail()) && d.request().name().equals(place.name()))
                .filter(d -> d.version() != null && d.version().here() != null && ownVariable(file, d) == null)
                .map(Declared::version)
                .distinct()
                .sorted(Comparator.comparingInt((VersionText v) -> v.here().start()).reversed())
                .toList();
        for (VersionText spot : spots) {
            changed = changed.with(spot.here(), spot.before() + version + spot.after());
        }
        return changed;
    }

    /**
     * The variable an entry takes its version from, if changing it is safe: nothing but this family of
     * libraries may use it.
     */
    private static Variables.Variable ownVariable(GradleFile file, Declared d) {
        Variables.Variable variable = d.version() == null ? null : d.version().variable();
        if (variable == null) {
            return null;
        }
        String family = FixRounds.familyRoot(d.request().group());
        List<Declared> users = file.declared.stream()
                .filter(x -> x.version() != null && variable.equals(x.version().variable())).toList();
        if (users.stream().anyMatch(x -> !FixRounds.familyRoot(x.request().group()).equals(family))) {
            return null;
        }
        if (variable.span().file() == File.CATALOG) {
            boolean alone = file.catalogUsers(variable.name()).stream()
                    .allMatch(group -> FixRounds.familyRoot(group).equals(family) || group.startsWith(family));
            return alone && uses(file, variable) == 0 ? variable : null;
        }
        long spots = users.stream().map(x -> x.version().here()).distinct().count();
        return uses(file, variable) <= spots ? variable : null;
    }

    /** How often the build file mentions a variable, apart from the place that sets it. */
    private static int uses(GradleFile file, Variables.Variable variable) {
        String name = variable.name();
        String mention;
        if (variable.span().file() == File.CATALOG) {
            mention = "libs\\.versions\\." + Pattern.quote(name.replaceFirst("^catalog:", "")) + "(?![\\w])";
        } else {
            int dot = name.lastIndexOf('.');
            String indexed = dot < 0 ? "" : "|(?<![\\w.])" + Pattern.quote(name.substring(0, dot)) + "\\s*\\[\\s*[\"']"
                    + Pattern.quote(name.substring(dot + 1)) + "[\"']\\s*]";
            mention = "(?<![\\w\\-])" + Pattern.quote(name) + "(?![\\w\\-])" + indexed;
        }
        Matcher m = Pattern.compile(mention).matcher(file.script.code);
        int count = 0;
        while (m.find()) {
            String after = file.script.code.substring(m.end(), Math.min(file.script.code.length(), m.end() + 60));
            boolean sets = variable.span().file() == File.BUILD && m.end() <= variable.span().start()
                    && file.script.code.substring(m.end(), variable.span().start()).matches("[\"'\\]\\s:=,({]*(?:String)?[\\s=]*(?:by\\s+extra\\s*[({]\\s*)?[\"']?\\s*");
            boolean fetches = after.matches("(?s)\\s*(?::\\s*String\\??\\s*)?by\\s+project\\b.*");
            count += sets || fetches ? 0 : 1;
        }
        return count;
    }

    /** The configuration a constraint has to be added to, so that it reaches the jar. */
    private static String configurationFor(GradleFile file, Move move, List<Used> jars) {
        String classpath = move.used().classpath();
        List<String> used = file.declared.stream().map(d -> d.request().configuration()).filter(c -> c != null).distinct().toList();
        if (classpath.equals(Classpaths.PROCESSORS.key())) {
            return used.stream().filter(c -> Classpaths.of(c).contains(Classpaths.PROCESSORS)).findFirst().orElse("annotationProcessor");
        }
        if (classpath.equals(Classpaths.TEST.key())) {
            // The tests see everything the project needs, so one entry for the project serves both.
            boolean testsOnly = jars.stream().noneMatch(j -> isMain(j.classpath()) && j.name().equals(move.used().name())
                    && j.jar().version().equals(move.jar().version()));
            return testsOnly ? "testImplementation" : "implementation";
        }
        return isMain(classpath) ? "implementation" : classpath;
    }

    private static boolean isMain(String classpath) {
        return classpath.equals(Classpaths.RUNTIME.key()) || classpath.equals(Classpaths.COMPILE.key());
    }

    // ---- Adding lines ----

    private static GradleProject addConstraint(GradleFile file, String configuration, String coordinate) {
        String quote = file.quote();
        List<String> entry = List.of(configuration + "(" + quote + coordinate + quote + ")");
        List<Part> blocks = file.blocks("dependencies");
        if (blocks.isEmpty()) {
            return append(file, List.of("", "dependencies {", "    constraints {", "        " + entry.get(0), "    }", "}"));
        }
        for (Part block : blocks) {
            Part constraints = inner(file, block, "constraints");
            if (constraints != null) {
                return insert(file, constraints, entry);
            }
        }
        return insert(file, blocks.get(blocks.size() - 1), wrap(file, "constraints", entry));
    }

    private static GradleProject addToSpringManagement(GradleFile file, String coordinate) {
        String quote = file.quote();
        List<String> entry = List.of("dependency(" + quote + coordinate + quote + ")");
        List<Part> blocks = file.blocks("dependencyManagement");
        if (blocks.isEmpty()) {
            List<String> block = wrap(file, "dependencyManagement", wrap(file, "dependencies", entry));
            List<String> lines = new ArrayList<>(List.of(""));
            lines.addAll(block);
            return append(file, lines);
        }
        Part block = blocks.get(blocks.size() - 1);
        Part list = inner(file, block, "dependencies");
        return list != null ? insert(file, list, entry) : insert(file, block, wrap(file, "dependencies", entry));
    }

    private static Part inner(GradleFile file, Part block, String name) {
        return file.script.statements(block).stream()
                .filter(s -> s.name().equals(name) && s.body() != null).map(Statement::body).findFirst().orElse(null);
    }

    private static List<String> wrap(GradleFile file, String name, List<String> lines) {
        List<String> out = new ArrayList<>();
        out.add(name + " {");
        lines.forEach(line -> out.add(indentStep(file) + line));
        out.add("}");
        return out;
    }

    /** Adds lines at the end of a block, indented like the lines that are there. */
    private static GradleProject insert(GradleFile file, Part block, List<String> lines) {
        String text = file.project.build();
        String newLine = text.contains("\r\n") ? "\r\n" : "\n";
        String indent = null;
        for (Statement s : file.script.statements(block)) {
            int lineStart = text.lastIndexOf('\n', s.start() - 1) + 1;
            if (lineStart > block.start() - 1 && text.substring(lineStart, s.start()).isBlank()) {
                indent = text.substring(lineStart, s.start());
                break;
            }
        }
        int closing = text.lastIndexOf('\n', block.end() - 1) + 1;
        boolean ownLine = closing > block.start() && text.substring(closing, block.end()).isBlank();
        String outer = ownLine ? text.substring(closing, block.end()) : lineIndent(text, block.start());
        if (indent == null) {
            indent = outer + indentStep(file);
        }
        StringBuilder added = new StringBuilder();
        for (String line : lines) {
            added.append(indent).append(line).append(newLine);
        }
        int at = ownLine ? closing : block.end();
        String before = ownLine ? "" : newLine;
        String after = ownLine ? "" : outer;
        return file.project.with(new Span(File.BUILD, at, at), before + added + after);
    }

    private static GradleProject append(GradleFile file, List<String> lines) {
        String text = file.project.build();
        String newLine = text.contains("\r\n") ? "\r\n" : "\n";
        String gap = text.endsWith("\n") ? "" : newLine;
        return file.project.with(new Span(File.BUILD, text.length(), text.length()), gap + String.join(newLine, lines) + newLine);
    }

    private static String lineIndent(String text, int position) {
        String line = text.substring(text.lastIndexOf('\n', position - 1) + 1, position);
        return line.substring(0, line.length() - line.stripLeading().length());
    }

    private static String indentStep(GradleFile file) {
        Matcher m = Pattern.compile("(?m)^([ \\t]+)\\S").matcher(file.script.code);
        return m.find() ? m.group(1) : "    ";
    }
}
