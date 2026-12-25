package com.depguard.fix;

import com.depguard.fix.FixRounds.Look;
import com.depguard.fix.FixRounds.Move;
import com.depguard.fix.FixRounds.Outcome;
import com.depguard.fix.FixRounds.Place;
import com.depguard.fix.FixRounds.Project;
import com.depguard.fix.FixRounds.Used;
import com.depguard.fix.PomText.Element;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.TreeResult;
import com.depguard.resolve.TreeResult.Node;
import com.depguard.security.VulnerabilityService;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Changes a pom.xml so that its known vulnerabilities go away. The rest of the file stays as it is. */
public class PomFixer {

    private static final Pattern EXPRESSION = Pattern.compile("\\$\\{([^}]+)}");

    private final DependencyTreeService trees;
    private final VulnerabilityService vulnerabilities;

    public PomFixer(DependencyTreeService trees, VulnerabilityService vulnerabilities) {
        this.trees = trees;
        this.vulnerabilities = vulnerabilities;
    }

    /** @param limit the largest step any jar in the tree may take */
    public FixResult fix(String pom, Level limit) {
        Outcome<String> done = new FixRounds<>(new MavenProject(), vulnerabilities, limit).fix(pom);
        return new FixResult(done.files(), done.limit(), done.changes(), done.before(), done.remaining(), done.notices());
    }

    private final class MavenProject implements Project<String> {

        @Override
        public Look look(String pom) {
            TreeResult tree = trees.resolve(pom);
            if (!tree.kind().equals("project")) {
                throw DepGuardException.badInput("Paste a whole pom.xml, from <project> to </project>, to have it fixed.");
            }
            return new Look(usedJars(tree.tree(), new ArrayList<>()), tree.notices());
        }

        @Override
        public Place placeFor(String pom, Move move) {
            return PomFixer.this.placeFor(new PomText(pom), move);
        }

        @Override
        public String apply(String pom, Place place, Move move) {
            return PomFixer.this.apply(new PomText(pom), place, move).toString();
        }

        @Override
        public String releaseFrom(String groupId, String artifactId, String wanted) {
            return trees.releaseFrom(groupId, artifactId, wanted);
        }
    }

    private Place placeFor(PomText file, Move move) {
        Node jar = move.jar();

        Element parent = file.find("parent");
        if (parent != null && releasedTogether(file, parent, move)) {
            return new Place(FixRounds.DECIDES_MANY, "parent", coordinate(file, parent), null);
        }
        List<Element> managed = entries(file, "dependencyManagement", "dependencies");
        for (Element entry : managed) {
            if ("import".equals(file.value(entry.child("scope"))) && releasedTogether(file, entry, move)) {
                String property = ownProperty(file, entry);
                return property != null
                        ? new Place(FixRounds.DECIDES_MANY, "property", property, null)
                        : new Place(FixRounds.DECIDES_MANY, "bom", coordinate(file, entry), null);
            }
        }
        for (Element entry : entries(file, "dependencies")) {
            if (isFor(file, entry, jar) && entry.child("version") != null) {
                return written(file, entry, "version");
            }
        }
        for (Element entry : managed) {
            if (isFor(file, entry, jar) && entry.child("version") != null) {
                return written(file, entry, "managed");
            }
        }
        return new Place(FixRounds.NEW_ENTRY, "added", name(jar), jar.type() + ":" + jar.classifier());
    }

    private Place written(PomText file, Element entry, String where) {
        String property = ownProperty(file, entry);
        return property != null
                ? new Place(FixRounds.IN_FILES, "property", property, null)
                : new Place(FixRounds.IN_FILES, where, coordinate(file, entry), null);
    }

    private PomText apply(PomText file, Place place, Move move) {
        switch (place.where()) {
            case "parent" -> {
                return file.withValue(file.find("parent", "version"), move.to());
            }
            case "property" -> {
                return file.withValue(file.find("properties", place.name()), move.to());
            }
            case "version" -> {
                return withVersions(file, move.to(), place.name(), "dependencies");
            }
            case "bom", "managed" -> {
                return withVersions(file, move.to(), place.name(), "dependencyManagement", "dependencies");
            }
            default -> {
                return withNewEntry(file, move);
            }
        }
    }

    /** The same library can be listed more than once, for example with a classifier. All of them move. */
    private PomText withVersions(PomText file, String version, String name, String... path) {
        PomText result = file;
        for (int i = 0; i < entries(result, path).size(); i++) {
            Element entry = entries(result, path).get(i);
            if (name.equals(coordinate(result, entry)) && entry.child("version") != null) {
                result = result.withValue(entry.child("version"), version);
            }
        }
        return result;
    }

    private PomText withNewEntry(PomText file, Move move) {
        String step = file.indentStep();
        Node jar = move.jar();
        List<String> entry = new ArrayList<>();
        entry.add("<dependency>");
        entry.add(step + "<groupId>" + jar.groupId() + "</groupId>");
        entry.add(step + "<artifactId>" + jar.artifactId() + "</artifactId>");
        entry.add(step + "<version>" + move.to() + "</version>");
        if (jar.type() != null && !jar.type().equals("jar")) {
            entry.add(step + "<type>" + jar.type() + "</type>");
        }
        if (jar.classifier() != null) {
            entry.add(step + "<classifier>" + jar.classifier() + "</classifier>");
        }
        entry.add("</dependency>");

        Element list = file.find("dependencyManagement", "dependencies");
        if (list != null) {
            return file.append(list, entry);
        }
        List<String> wrapped = wrap("dependencies", entry, step);
        Element management = file.find("dependencyManagement");
        if (management != null) {
            return file.append(management, wrapped);
        }
        List<String> block = wrap("dependencyManagement", wrapped, step);
        Element dependencies = file.find("dependencies");
        return dependencies != null ? file.insertBefore(dependencies, block) : file.append(file.project(), block);
    }

    private static List<String> wrap(String name, List<String> lines, String step) {
        List<String> out = new ArrayList<>();
        out.add("<" + name + ">");
        lines.forEach(line -> out.add(step + line));
        out.add("</" + name + ">");
        return out;
    }

    /** True for a parent or bom that carries the jar's version and is published in the version wanted. */
    private boolean releasedTogether(PomText file, Element entry, Move move) {
        String group = resolved(file, entry.child("groupId"));
        String artifact = resolved(file, entry.child("artifactId"));
        String version = resolved(file, entry.child("version"));
        Node jar = move.jar();
        return group != null && artifact != null && jar.version().equals(version)
                && (jar.groupId().equals(group) || jar.groupId().startsWith(group + "."))
                && move.to().equals(trees.releaseFrom(group, artifact, move.to()));
    }

    /**
     * The property an entry takes its version from, if changing that property is safe: it has to be
     * defined in this file, and used for nothing but this family of libraries.
     */
    private String ownProperty(PomText file, Element entry) {
        String version = file.value(entry.child("version"));
        Matcher expression = version == null ? null : EXPRESSION.matcher(version);
        if (expression == null || !expression.matches()) {
            return null;
        }
        String property = expression.group(1);
        if (file.find("properties", property) == null) {
            return null;
        }
        String root = FixRounds.familyRoot(resolved(file, entry.child("groupId")));
        int here = countUses(file, file.project(), "${" + property + "}", root);
        int everywhere = file.toString().split(Pattern.quote("${" + property + "}"), -1).length - 1;
        return here == everywhere ? property : null;
    }

    private int countUses(PomText file, Element element, String expression, String root) {
        int count = 0;
        for (Element child : element.children()) {
            if (child.name().equals("dependency")) {
                boolean sameFamily = root.equals(FixRounds.familyRoot(resolved(file, child.child("groupId"))));
                count += sameFamily && expression.equals(file.value(child.child("version"))) ? 1 : 0;
            } else {
                count += countUses(file, child, expression, root);
            }
        }
        return count;
    }

    private static List<Element> entries(PomText file, String... path) {
        Element list = file.find(path);
        return list == null ? List.of() : list.all("dependency");
    }

    private static boolean isFor(PomText file, Element entry, Node jar) {
        return name(jar).equals(coordinate(file, entry));
    }

    private static String coordinate(PomText file, Element entry) {
        return resolved(file, entry.child("groupId")) + ":" + resolved(file, entry.child("artifactId"));
    }

    /** A value with the properties of this file filled in. */
    private static String resolved(PomText file, Element element) {
        String value = file.value(element);
        for (int depth = 0; value != null && value.contains("${") && depth < 10; depth++) {
            value = EXPRESSION.matcher(value).replaceAll(match -> {
                String key = match.group(1);
                Element property = file.find("properties", key);
                if (property == null && key.startsWith("project.")) {
                    String[] path = key.substring("project.".length()).split("\\.");
                    property = file.find(path);
                    if (property == null) {
                        property = file.find("parent", path[0]); // group and version can come from the parent
                    }
                }
                return Matcher.quoteReplacement(Objects.requireNonNullElse(file.value(property), "?"));
            });
        }
        return value;
    }

    private static List<Used> usedJars(List<Node> nodes, List<Used> found) {
        for (Node node : nodes) {
            if (node.status().equals("used") && !"pom".equals(node.type())) {
                found.add(new Used("", node));
            }
            usedJars(node.children(), found);
        }
        return found;
    }

    private static String name(Node jar) {
        return jar.groupId() + ":" + jar.artifactId();
    }
}
