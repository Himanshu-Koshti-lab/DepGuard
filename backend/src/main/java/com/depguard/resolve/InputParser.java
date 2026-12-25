package com.depguard.resolve;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.DependencyManagement;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.codehaus.plexus.util.xml.pull.XmlPullParserException;

/**
 * Turns whatever the person typed or pasted into a pom, so everything after this point has a single
 * kind of input. Understands a whole pom.xml, {@code <dependency>} blocks, Gradle dependency lines
 * and plain {@code group:artifact:version} coordinates.
 */
final class InputParser {

    record Parsed(String title, String kind, Model model, List<String> notices) {}

    private static final Set<String> SCOPES = Set.of("compile", "runtime", "provided", "test", "system");
    private static final Set<String> TYPES =
            Set.of("jar", "pom", "war", "ear", "aar", "zip", "bundle", "test-jar", "maven-plugin", "ejb");

    private static final Pattern XML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern DEPENDENCY_BLOCK =
            Pattern.compile("<dependency>.*?</dependency>", Pattern.DOTALL);

    private static final String PART = "[A-Za-z0-9_.\\-]+";
    private static final Pattern COORDINATE =
            Pattern.compile(PART + ":" + PART + "(?::[^\\s:'\"@]+){0,4}(?:@[a-z\\-]+)?");
    private static final Pattern GRADLE_LINE = Pattern.compile(
            "^\\s*([A-Za-z]+)[\\s(]+(?:(?:enforcedPlatform|platform)\\s*\\(\\s*)?['\"]([^'\"]+)['\"].*$");
    private static final Pattern GRADLE_NAMED = Pattern.compile("^\\s*([A-Za-z]+)[\\s(]+group\\s*[:=]\\s*['\"]([^'\"]+)['\"]"
            + "\\s*,\\s*name\\s*[:=]\\s*['\"]([^'\"]+)['\"](?:\\s*,\\s*version\\s*[:=]\\s*['\"]([^'\"]+)['\"])?.*$");
    private static final Pattern GRADLE_BOOT_PLUGIN = Pattern.compile(
            "id\\s*\\(?\\s*['\"]org\\.springframework\\.boot['\"]\\s*\\)?\\s*version\\s*\\(?\\s*['\"]([^'\"]+)['\"]");

    private InputParser() {}

    static Parsed parse(String input) {
        String text = input == null ? "" : input.strip();
        if (text.isEmpty()) {
            throw DepGuardException.badInput("Enter a dependency such as org.slf4j:slf4j-api:2.0.17, or paste a pom.xml.");
        }
        if (text.contains("<project")) {
            return wholePom(text);
        }
        if (text.contains("<dependency>")) {
            return dependencyBlocks(text);
        }
        return lines(text);
    }

    private static Parsed wholePom(String text) {
        Model model = read(text);
        String group = model.getGroupId();
        if (group == null && model.getParent() != null) {
            group = model.getParent().getGroupId();
        }
        List<String> notices = new ArrayList<>();
        if (!model.getModules().isEmpty()) {
            notices.add("This pom.xml belongs to a project with " + model.getModules().size()
                    + " modules. Only the dependencies in this file are shown. Paste a module's own pom.xml to see that module.");
        }
        String title = group == null ? model.getArtifactId() : group + ":" + model.getArtifactId();
        return new Parsed(title == null ? "Your project" : title, "project", model, notices);
    }

    private static Parsed dependencyBlocks(String text) {
        StringBuilder blocks = new StringBuilder();
        Matcher matcher = DEPENDENCY_BLOCK.matcher(XML_COMMENT.matcher(text).replaceAll(""));
        while (matcher.find()) {
            blocks.append(matcher.group());
        }
        if (blocks.isEmpty()) {
            throw DepGuardException.badInput("That <dependency> block has no closing </dependency> tag. Copy the whole block and try again.");
        }
        Model model = read("<project><dependencies>" + blocks + "</dependencies></project>");
        return fromDependencies(model.getDependencies(), List.of(), List.of());
    }

    private static Parsed lines(String text) {
        List<Dependency> dependencies = new ArrayList<>();
        List<Dependency> boms = new ArrayList<>();
        List<String> notices = new ArrayList<>();
        boolean gradle = false;

        Matcher boot = GRADLE_BOOT_PLUGIN.matcher(text);
        if (boot.find()) {
            boms.add(bom("org.springframework.boot", "spring-boot-dependencies", boot.group(1)));
            gradle = true;
        }

        for (String raw : text.split("\\R")) {
            String line = raw.replaceAll("(^|\\s)//.*$", "").strip();
            if (line.isEmpty()) {
                continue;
            }
            Matcher named = GRADLE_NAMED.matcher(line);
            Matcher quoted = GRADLE_LINE.matcher(line);
            if (named.matches()) {
                Dependency d = dependency(named.group(2), named.group(3), named.group(4));
                d.setScope(gradleScope(named.group(1)));
                dependencies.add(d);
                gradle = true;
            } else if (quoted.matches() && quoted.group(2).contains(":")) {
                gradle = true;
                String coordinate = quoted.group(2);
                if (coordinate.contains("$")) {
                    notices.add("Skipped " + coordinate + " because its version is a variable set elsewhere in the build.");
                    continue;
                }
                Dependency d = coordinate(coordinate);
                if (d == null) {
                    continue;
                }
                if (line.contains("latform(") || line.contains("mavenBom")) {
                    boms.add(bom(d.getGroupId(), d.getArtifactId(), d.getVersion()));
                } else {
                    d.setScope(gradleScope(quoted.group(1)));
                    dependencies.add(d);
                }
            } else {
                Dependency d = coordinate(line.replaceAll("^['\"]|['\"],?$", ""));
                if (d != null) {
                    dependencies.add(d);
                }
            }
        }
        if (dependencies.isEmpty()) {
            throw DepGuardException.badInput(notices.isEmpty()
                    ? "No dependency found in that text. Use the form group:artifact:version, such as org.slf4j:slf4j-api:2.0.17, or paste a pom.xml."
                    : String.join(" ", notices));
        }
        if (gradle && dependencies.size() > 1) {
            notices.add("When two versions of a library clash, this tree uses Maven's rule (the one closest to your project wins). "
                    + "Gradle uses the newest, so some versions can differ in a Gradle build.");
        }
        return fromDependencies(dependencies, boms, notices);
    }

    private static Parsed fromDependencies(List<Dependency> dependencies, List<Dependency> boms, List<String> notices) {
        Model model = new Model();
        model.setModelVersion("4.0.0");
        model.setGroupId("depguard.local");
        model.setArtifactId("input");
        model.setVersion("1");
        model.setDependencies(new ArrayList<>(dependencies));
        if (!boms.isEmpty()) {
            DependencyManagement management = new DependencyManagement();
            management.setDependencies(new ArrayList<>(boms));
            model.setDependencyManagement(management);
        }
        boolean single = dependencies.size() == 1;
        Dependency first = dependencies.get(0);
        String title = single
                ? first.getGroupId() + ":" + first.getArtifactId()
                : dependencies.size() + " dependencies";
        return new Parsed(title, single ? "dependency" : "list", model, new ArrayList<>(notices));
    }

    /** Reads group:artifact, optionally followed by type, classifier, version and scope. */
    private static Dependency coordinate(String text) {
        if (!COORDINATE.matcher(text).matches()) {
            return null;
        }
        String type = null;
        int at = text.indexOf('@');
        if (at >= 0) {
            type = text.substring(at + 1);
            text = text.substring(0, at);
        }
        List<String> parts = new ArrayList<>(List.of(text.split(":")));
        String scope = null;
        if (parts.size() > 3 && SCOPES.contains(parts.get(parts.size() - 1))) {
            scope = parts.remove(parts.size() - 1);
        }
        Dependency d = dependency(parts.get(0), parts.get(1), null);
        List<String> rest = parts.subList(2, parts.size());
        if (rest.size() > 1 && TYPES.contains(rest.get(0))) {
            // Maven order: type, then classifier if there is one, then version.
            type = rest.get(0);
            d.setVersion(rest.get(rest.size() - 1));
            if (rest.size() == 3) {
                d.setClassifier(rest.get(1));
            }
        } else if (!rest.isEmpty()) {
            // Gradle order: version, then classifier if there is one.
            d.setVersion(rest.get(0));
            if (rest.size() > 1) {
                d.setClassifier(rest.get(1));
            }
        }
        if (type != null) {
            d.setType(type);
        }
        d.setScope(scope);
        return d;
    }

    private static Dependency dependency(String group, String artifact, String version) {
        Dependency d = new Dependency();
        d.setGroupId(group);
        d.setArtifactId(artifact);
        d.setVersion(version);
        return d;
    }

    private static Dependency bom(String group, String artifact, String version) {
        Dependency d = dependency(group, artifact, version);
        d.setType("pom");
        d.setScope("import");
        return d;
    }

    private static String gradleScope(String configuration) {
        String name = configuration.toLowerCase(Locale.ROOT);
        if (name.startsWith("test") || name.startsWith("androidtest")) {
            return "test";
        }
        if (name.contains("runtimeonly")) {
            return "runtime";
        }
        if (name.contains("compileonly") || name.contains("provided") || name.contains("annotationprocessor")
                || name.equals("developmentonly")) {
            return "provided";
        }
        return "compile";
    }

    private static Model read(String xml) {
        try {
            return new MavenXpp3Reader().read(new StringReader(xml), false);
        } catch (XmlPullParserException e) {
            throw DepGuardException.badInput("That XML can't be read. Problem near line " + e.getLineNumber()
                    + ". Check that the whole file was copied.");
        } catch (IOException e) {
            throw DepGuardException.badInput("That XML ends too early. Check that the whole file was copied.");
        }
    }
}
