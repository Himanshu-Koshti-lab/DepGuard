package com.depguard.gradle;

import com.depguard.gradle.Declared.Origin;
import com.depguard.gradle.GradleResolver.Component;
import com.depguard.gradle.GradleResolver.Graph;
import com.depguard.gradle.GradleResult.Classpath;
import com.depguard.gradle.Request.Kind;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.LibraryReader;
import com.depguard.resolve.LibraryReader.Exclusion;
import com.depguard.resolve.LibraryReader.Name;
import com.depguard.resolve.LibraryReader.Needed;
import com.depguard.resolve.TreeResult.Jar;
import com.depguard.resolve.TreeResult.Node;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Works out which jars a Gradle project needs, from its files alone. Gradle itself is not started. */
public class GradleService {

    private final DependencyTreeService repositories;

    public GradleService(DependencyTreeService repositories) {
        this.repositories = repositories;
    }

    public GradleResult resolve(GradleProject project) {
        return resolve(new GradleFile(project));
    }

    GradleResult resolve(GradleFile file) {
        Set<String> notices = new LinkedHashSet<>(file.notices);
        List<String> repositoryNotices = new ArrayList<>();
        try (LibraryReader reader = repositories.openReader(repositoryNotices)) {
            notices.addAll(repositoryNotices);
            List<Declared> declared = file.declared.stream().filter(d -> d.request().configuration() != null).toList();
            if (declared.stream().noneMatch(d -> d.origin() == Origin.DEPENDENCY)) {
                throw DepGuardException.badInput(notices.isEmpty()
                        ? "No dependencies found. Paste the whole build.gradle, with its dependencies { } block."
                        : "No dependencies could be read. " + String.join(" ", notices));
            }
            Map<String, String> forced = forced(file, reader, notices);
            List<Declared> complete = fillIn(file, declared, forced, reader, notices);
            List<Classpath> classpaths = new ArrayList<>();
            Set<String> missing = new LinkedHashSet<>();
            for (Classpaths.Kind kind : Classpaths.all(complete.stream().map(d -> d.request().configuration()).toList())) {
                Graph graph = graph(file, complete, kind, forced, reader);
                missing.addAll(graph.missing());
                Classpath classpath = describe(kind, graph, complete);
                if (!classpath.tree().isEmpty()) {
                    classpaths.add(classpath);
                }
            }
            if (!missing.isEmpty() && classpaths.stream().allMatch(c -> c.jars().isEmpty())) {
                throw DepGuardException.notFound(String.join(", ", missing) + (missing.size() == 1 ? " was" : " were")
                        + " not found in " + repositories.repositoryNames() + ".");
            }
            missing.forEach(m -> notices.add(m + " was not found in " + repositories.repositoryNames()
                    + ", so anything it needs is not shown."));
            return new GradleResult(classpaths, List.copyOf(notices), file.managedBySpring(), file.quote());
        }
    }

    private Graph graph(
            GradleFile file, List<Declared> declared, Classpaths.Kind kind, Map<String, String> forced, LibraryReader reader) {
        List<Request> roots = declared.stream().map(Declared::request)
                .filter(r -> Classpaths.of(r.configuration()).contains(kind)).toList();
        List<Exclusion> excluded = file.excluded.stream()
                .filter(e -> e.configuration() == null || e.configuration().equals(kind.key())
                        || Classpaths.of(e.configuration()).contains(kind))
                .map(GradleFile.Excluded::exclusion).toList();
        return new GradleResolver(reader, kind.runtime(), forced).resolve(roots, excluded);
    }

    /** Versions that nobody can ask to change: Spring's version management, and resolutionStrategy.force. */
    private static Map<String, String> forced(GradleFile file, LibraryReader reader, Set<String> notices) {
        Map<String, String> forced = new HashMap<>();
        boolean managed = false;
        for (Declared d : file.declared) {
            if (d.origin() == Origin.MANAGED_BOM) {
                managed = true;
                Name bom = new Name(d.request().group(), d.request().artifact(), d.request().version());
                List<Needed> entries = reader.managed(bom, file.variables.values());
                if (entries == null) {
                    notices.add(bom + " was not found, so the versions it sets are missing here.");
                } else {
                    entries.forEach(n -> forced.put(n.name().group() + ":" + n.name().artifact(), n.name().version()));
                }
            }
        }
        for (Declared d : file.declared) {
            if (d.origin() == Origin.MANAGED) {
                managed = true;
                forced.put(d.request().name(), d.request().version());
            }
        }
        if (managed) {
            // A version written at the dependency itself beats what Spring's plugin manages.
            file.declared.stream()
                    .filter(d -> d.origin() == Origin.DEPENDENCY && d.request().version() != null)
                    .forEach(d -> forced.put(d.request().name(), d.request().version()));
        }
        file.declared.stream().filter(d -> d.origin() == Origin.FORCED)
                .forEach(d -> forced.put(d.request().name(), d.request().version()));
        return forced;
    }

    /** Uses the newest release for a dependency that gets no version from anywhere, as on the Maven screen. */
    private List<Declared> fillIn(
            GradleFile file, List<Declared> declared, Map<String, String> forced, LibraryReader reader, Set<String> notices) {
        List<Declared> complete = new ArrayList<>(declared);
        Set<String> open = new LinkedHashSet<>();
        declared.stream()
                .filter(d -> d.origin() == Origin.DEPENDENCY && d.request().version() == null && !forced.containsKey(d.request().name()))
                .forEach(d -> open.add(d.request().name()));
        if (open.isEmpty()) {
            return complete;
        }
        for (Classpaths.Kind kind : Classpaths.all(declared.stream().map(d -> d.request().configuration()).toList())) {
            graph(file, declared, kind, forced, reader).chosen().forEach((name, version) -> {
                if (version != null) {
                    open.remove(name);
                }
            });
        }
        for (String name : open) {
            String[] parts = name.split(":");
            String newest = reader.versions(parts[0], parts[1]).suggested();
            if (newest == null) {
                notices.add("Skipped " + name + ", because it was not found in " + repositories.repositoryNames() + ".");
                complete.removeIf(d -> d.request().name().equals(name));
            } else {
                notices.add("No version was found for " + name + ", so its newest release, " + newest + ", is used.");
                complete.replaceAll(d -> d.request().name().equals(name) && d.request().version() == null
                        ? d.with(d.request().with(newest)) : d);
            }
        }
        return complete;
    }

    // ---- Turning the graph into something the page can show ----

    private record Edge(String parent, Request request) {}

    private static Classpath describe(Classpaths.Kind kind, Graph graph, List<Declared> declared) {
        // The copy of a library closest to the project shows what it needs. All others are repeats.
        Map<String, Edge> owners = new HashMap<>();
        Deque<Edge> open = new ArrayDeque<>();
        graph.roots().forEach(r -> open.add(new Edge("", r)));
        while (!open.isEmpty()) {
            Edge edge = open.poll();
            Component component = component(graph, edge.request());
            if (component != null && owners.putIfAbsent(component.name(), edge) == null) {
                component.children().forEach(child -> open.add(new Edge(component.name(), child)));
            }
        }
        Set<String> withVersion = new LinkedHashSet<>();
        declared.stream().filter(d -> d.version() != null).forEach(d -> withVersion.add(d.request().name()));

        List<Node> tree = new ArrayList<>();
        List<Jar> jars = new ArrayList<>();
        int[] conflicts = {0};
        Set<String> shown = new LinkedHashSet<>();
        for (Request root : graph.roots()) {
            if (component(graph, root) != null && shown.add(root.name() + "/" + root.kind())) {
                tree.add(node(graph, new Edge("", root), owners, null, root.configuration(), withVersion, jars, conflicts));
            }
        }
        StringBuilder text = new StringBuilder(kind.key()).append('\n');
        for (int i = 0; i < tree.size(); i++) {
            print(tree.get(i), "", i == tree.size() - 1, text);
        }
        return new Classpath(kind.key(), kind.label(), tree, jars, conflicts[0], text.toString());
    }

    private static Component component(Graph graph, Request request) {
        return request.kind() == Kind.CONSTRAINT ? null : graph.components().get(request.name());
    }

    private static Node node(
            Graph graph, Edge edge, Map<String, Edge> owners, String neededBy, String configuration,
            Set<String> withVersion, List<Jar> jars, int[] conflicts) {
        Request request = edge.request();
        Component component = component(graph, request);
        String asked = request.version() == null || GradleVersions.isDynamic(request.version()) ? component.version() : request.version();
        boolean changed = !Objects.equals(asked, component.version());
        conflicts[0] += changed ? 1 : 0;
        boolean owner = owners.get(component.name()) == edge || edge.equals(owners.get(component.name()));
        boolean direct = edge.parent().isEmpty();
        String type = component.platform() ? "platform" : request.type() == null ? "jar" : request.type();
        String scope = direct ? configuration : "compile";
        if (!owner) {
            return new Node(component.group(), component.artifact(), changed ? asked : component.version(), request.classifier(), type,
                    scope, false, changed ? "replaced" : "repeat", changed ? component.version() : null, null, false, null, List.of());
        }
        if (component.hasJar()) {
            String file = component.artifact() + "-" + component.version()
                    + (request.classifier() == null ? "" : "-" + request.classifier()) + "." + extension(request.type());
            jars.add(new Jar(file, component.group(), component.artifact(), component.version(), configuration, neededBy));
        }
        List<Node> children = new ArrayList<>();
        for (Request child : component.children()) {
            if (component(graph, child) != null) {
                children.add(node(graph, new Edge(component.name(), child), owners, component.artifact(), configuration, withVersion, jars, conflicts));
            }
        }
        return new Node(component.group(), component.artifact(), component.version(), request.classifier(), type, scope, false,
                "used", null, changed ? asked : null, direct && !withVersion.contains(component.name()),
                graph.missing().contains(component.name() + ":" + component.version()) ? "missing" : null, children);
    }

    private static String extension(String type) {
        return type == null || type.equals("bundle") || type.equals("test-jar") || type.equals("maven-plugin") ? "jar" : type;
    }

    private static void print(Node node, String indent, boolean last, StringBuilder out) {
        out.append(indent).append(last ? "\\--- " : "+--- ").append(node.groupId()).append(':').append(node.artifactId()).append(':');
        switch (node.status()) {
            case "replaced" -> out.append(node.version()).append(" -> ").append(node.usedVersion()).append(" (*)");
            case "repeat" -> out.append(node.version()).append(" (*)");
            default -> out.append(node.managedFrom() == null ? "" : node.managedFrom() + " -> ").append(node.version());
        }
        out.append(node.problem() == null ? "" : " (not found, so what it needs is not shown)").append('\n');
        for (int i = 0; i < node.children().size(); i++) {
            print(node.children().get(i), indent + (last ? "     " : "|    "), i == node.children().size() - 1, out);
        }
    }
}
