package com.depguard.gradle;

import com.depguard.gradle.Request.Kind;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.LibraryReader;
import com.depguard.resolve.LibraryReader.Exclusion;
import com.depguard.resolve.LibraryReader.Library;
import com.depguard.resolve.LibraryReader.Name;
import com.depguard.resolve.LibraryReader.Needed;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Works out one Gradle classpath. Gradle does not care how far a library is from the project, as Maven
 * does. The newest version anyone asks for wins, and only the libraries that this version needs count.
 *
 * <p>That can only be settled by repeating: choosing a version changes what is needed, which can
 * change the choice. So the whole graph is walked with the versions chosen so far, until a walk
 * confirms every choice.
 */
final class GradleResolver {

    /** One library in the result. children are the requests that led on from it, in order. */
    record Component(String group, String artifact, String version, boolean platform, boolean hasJar, List<Request> children) {
        String name() {
            return group + ":" + artifact;
        }
    }

    /** @param chosen the version in use, by group:artifact */
    record Graph(Map<String, Component> components, List<Request> roots, Map<String, String> chosen, Set<String> missing) {}

    private static final int MAX_WALKS = 2000;

    private final LibraryReader reader;
    private final boolean runtime;

    /** Versions that override whatever is asked for, such as resolutionStrategy.force. */
    private final Map<String, String> forced;

    /** @param runtime true for a classpath to run with, false for one to compile with */
    GradleResolver(LibraryReader reader, boolean runtime, Map<String, String> forced) {
        this.reader = reader;
        this.runtime = runtime;
        this.forced = forced;
    }

    private record Step(Request request, Set<Exclusion> exclusions) {}

    private record Visit(String name, boolean platform, Set<Exclusion> exclusions) {}

    private static final class Walk {
        final Map<String, List<Request>> asked = new LinkedHashMap<>();
        final Set<String> needed = new LinkedHashSet<>();

        /** The version each library was looked at in, which is the first one asked for until something changes it. */
        final Map<String, String> used = new HashMap<>();
        final Map<String, Component> components = new LinkedHashMap<>();
        final Map<String, Set<Request>> children = new HashMap<>();
        final Set<String> missing = new LinkedHashSet<>();
    }

    /** @param excludedEverywhere rules for the whole classpath, which also take out what the build itself asks for */
    Graph resolve(List<Request> asked, List<Exclusion> excludedEverywhere) {
        List<Request> roots = asked.stream()
                .filter(r -> r.kind() == Kind.CONSTRAINT || excludedEverywhere.stream().noneMatch(e -> matches(e, r)))
                .toList();
        Map<String, String> chosen = new HashMap<>();
        Map<String, String> enforced = new HashMap<>(forced);
        Set<Map<String, String>> seen = new HashSet<>();
        boolean circling = false;
        for (int round = 0; round < MAX_WALKS; round++) {
            Walk walk = walk(roots, excludedEverywhere, chosen, enforced);
            // Like Gradle: a version nobody asks for any more is given up at once, but of the libraries
            // that need a newer version only the first one moves. That can settle the others as well.
            Map<String, String> next = new HashMap<>();
            boolean raised = false;
            for (String name : walk.needed) {
                String now = walk.used.get(name);
                String wanted = choose(name, walk.asked.get(name), enforced);
                boolean higher = now == null || (wanted != null && GradleVersions.compare(wanted, now) > 0);
                if (Objects.equals(now, wanted) || (higher && raised) || (!higher && circling)) {
                    next.put(name, now);
                } else {
                    next.put(name, wanted);
                    raised |= higher;
                }
            }
            if (next.equals(walk.used) && walk.used.equals(chosen)) {
                walk.components.replaceAll((name, c) -> new Component(c.group(), c.artifact(), c.version(), c.platform(),
                        c.hasJar(), List.copyOf(walk.children.getOrDefault(name, Set.of()))));
                return new Graph(walk.components, roots, chosen, walk.missing);
            }
            // Two choices can keep undoing each other. From then on versions only go up, which ends it.
            circling |= !next.equals(chosen) && !seen.add(next);
            chosen = next;
        }
        throw DepGuardException.badInput("The versions in this build keep changing each other, so no tree can be worked out.");
    }

    /** Follows every request from the build, using the versions chosen so far. */
    private Walk walk(
            List<Request> roots, List<Exclusion> excludedEverywhere, Map<String, String> chosen, Map<String, String> enforced) {
        Walk walk = new Walk();
        Map<String, List<Set<Exclusion>>> visited = new HashMap<>();
        walk.used.putAll(chosen);
        List<Step> level = roots.stream().map(r -> new Step(r, Set.copyOf(excludedEverywhere))).toList();
        while (!level.isEmpty()) {
            reader.prepare(level.stream()
                    .map(Step::request)
                    .filter(r -> r.kind() != Kind.CONSTRAINT)
                    .map(r -> new Name(r.group(), r.artifact(), version(r, walk, enforced)))
                    .filter(n -> n.version() != null)
                    .collect(Collectors.toSet()));
            List<Step> next = new ArrayList<>();
            for (Step step : level) {
                Request request = step.request();
                walk.asked.computeIfAbsent(request.name(), n -> new ArrayList<>()).add(request);
                if (request.kind() == Kind.CONSTRAINT) {
                    continue;
                }
                walk.needed.add(request.name());
                String version = version(request, walk, enforced);
                if (version == null) {
                    continue; // Nothing says which version yet. A platform found later in this walk may.
                }
                walk.used.put(request.name(), version);
                follow(request, version, step.exclusions(), walk, visited, enforced, next);
            }
            level = next;
        }
        walk.used.keySet().retainAll(walk.needed);
        return walk;
    }

    private void follow(
            Request request,
            String version,
            Set<Exclusion> inherited,
            Walk walk,
            Map<String, List<Set<Exclusion>>> visited,
            Map<String, String> enforced,
            List<Step> next) {
        boolean platform = request.kind() != Kind.LIBRARY;
        Name name = new Name(request.group(), request.artifact(), version);
        Library library = reader.library(name);
        if (library == null) {
            walk.missing.add(name.toString());
            walk.components.putIfAbsent(request.name(),
                    new Component(request.group(), request.artifact(), version, platform, false, List.of()));
            return;
        }
        Contents contents = contents(library, request.kind());
        walk.components.merge(request.name(),
                new Component(request.group(), request.artifact(), version, platform, contents.hasJar() && !platform, List.of()),
                (a, b) -> a.platform() ? b : a);
        if (!request.transitive()) {
            return;
        }
        Set<Exclusion> exclusions = new HashSet<>(inherited);
        exclusions.addAll(request.exclusions());

        // A library reached twice was only explored for nothing if the earlier way excluded no more.
        List<Set<Exclusion>> before = visited.computeIfAbsent(request.name() + "/" + request.kind(), n -> new ArrayList<>());
        if (before.stream().anyMatch(exclusions::containsAll)) {
            return;
        }
        before.add(exclusions);

        for (Request need : contents.requests()) {
            // An excluded library is left out on this way in, and so is any opinion about its version.
            if (exclusions.stream().anyMatch(e -> matches(e, need))) {
                continue;
            }
            if (need.kind() != Kind.CONSTRAINT) {
                walk.children.computeIfAbsent(request.name(), n -> new LinkedHashSet<>()).add(need);
            } else if (request.kind() == Kind.ENFORCED_PLATFORM && need.version() != null) {
                enforced.putIfAbsent(need.name(), need.version());
            }
            next.add(new Step(need, exclusions));
        }
    }

    private record Contents(List<Request> requests, boolean hasJar) {}

    private Contents contents(Library library, Kind kind) {
        boolean platform = kind != Kind.LIBRARY;
        if (library.movedTo() != null) {
            Name to = library.movedTo();
            return new Contents(List.of(Request.library(to.group(), to.artifact(), to.version()).as(kind)), false);
        }
        if (library.metadata() != null) {
            GradleMetadata.Variant variant = GradleMetadata.read(library.metadata(), platform, runtime);
            if (variant != null) {
                return new Contents(variant.requests(), variant.hasJar());
            }
        }
        if (platform) {
            return new Contents(library.managed().stream()
                    .filter(n -> !n.name().version().isEmpty())
                    .map(n -> request(n, Kind.CONSTRAINT))
                    .toList(), false);
        }
        List<Request> requests = library.needs().stream()
                .filter(n -> !n.optional())
                .filter(n -> n.scope().equals("compile") || (runtime && n.scope().equals("runtime")))
                .map(n -> request(n, Kind.LIBRARY))
                .toList();
        return new Contents(requests, library.hasJar());
    }

    private static Request request(Needed n, Kind kind) {
        return new Request(n.name().group(), n.name().artifact(), n.name().version().isEmpty() ? null : n.name().version(),
                kind, false, true, n.classifier(), n.type(), n.exclusions(), null);
    }

    private String version(Request request, Walk walk, Map<String, String> enforced) {
        String version = enforced.get(request.name());
        if (version == null) {
            version = walk.used.get(request.name());
        }
        if (version == null) {
            version = choose(request.name(), walk.asked.getOrDefault(request.name(), List.of(request)), enforced);
        }
        return version == null ? null : settle(request.name(), version);
    }

    private String choose(String name, Collection<Request> asked, Map<String, String> enforced) {
        if (enforced.containsKey(name)) {
            return settle(name, enforced.get(name));
        }
        List<Request> strict = asked.stream().filter(r -> r.strict() && r.version() != null).toList();
        Collection<Request> deciding = strict.isEmpty() ? asked : strict;
        List<String> versions = deciding.stream().map(Request::version).filter(Objects::nonNull).toList();
        List<String> candidates = new ArrayList<>(versions.stream().filter(v -> !GradleVersions.isDynamic(v)).toList());
        // A range is content with a version somebody else asks for. Only without one it takes the newest it allows.
        for (String wanted : versions.stream().filter(GradleVersions::isDynamic).toList()) {
            if (wanted.startsWith("latest.") || candidates.stream().noneMatch(v -> GradleVersions.matches(wanted, v))) {
                candidates.add(settle(name, wanted));
            }
        }
        return candidates.stream().max(GradleVersions.ORDER).orElse(null);
    }

    /** Turns a version such as 1.+ into the one it stands for. */
    private String settle(String name, String version) {
        if (!GradleVersions.isDynamic(version)) {
            return version;
        }
        String[] parts = name.split(":");
        String found = GradleVersions.pick(version, reader.versions(parts[0], parts[1]));
        return found == null ? version : found;
    }

    private static boolean matches(Exclusion exclusion, Request request) {
        return matches(exclusion.group(), request.group()) && matches(exclusion.artifact(), request.artifact());
    }

    private static boolean matches(String pattern, String value) {
        return pattern == null || pattern.equals("*") || pattern.equals(value);
    }
}
