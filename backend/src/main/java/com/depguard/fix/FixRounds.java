package com.depguard.fix;

import com.depguard.fix.FixResult.Change;
import com.depguard.fix.FixResult.Leftover;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.TreeResult.Node;
import com.depguard.resolve.VersionOrder;
import com.depguard.security.VulnerabilityReport;
import com.depguard.security.VulnerabilityReport.AffectedJar;
import com.depguard.security.VulnerabilityReport.JarName;
import com.depguard.security.VulnerabilityReport.Vulnerability;
import com.depguard.security.VulnerabilityService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Makes known vulnerabilities go away by raising versions, for any kind of build.
 *
 * <p>It works in rounds. Each round works out the real tree, checks it, makes the changes that reach
 * furthest, and starts over, because one change often settles several jars: first a parent or bom,
 * then versions written in the files, and only then new entries. The result is always a build whose
 * tree was worked out and checked again, never a guess.
 *
 * @param <F> the files of the project. Two equal values have to stand for the same text
 */
public final class FixRounds<F> {

    /** @param classpath sets jars apart that a build works out separately. Always "" for Maven */
    public record Used(String classpath, Node jar) {
        public String name() {
            return jar.groupId() + ":" + jar.artifactId();
        }

        private String key() {
            return classpath + "|" + name();
        }
    }

    public record Look(List<Used> jars, List<String> notices) {}

    /**
     * One spot in the files where a version can be changed.
     *
     * @param round  0 for what decides many versions, 1 for a version in the files, 2 for a new entry
     * @param where  what kind of spot it is, for the page
     * @param detail anything else needed to find the spot again
     */
    public record Place(int round, String where, String name, String detail) {}

    /** @param follows the jar this one moves along with, or null when it is vulnerable itself */
    public record Move(Used used, String to, String follows) {
        public Node jar() {
            return used.jar();
        }

        private String key() {
            return used.key() + ":" + jar().version() + ">" + to;
        }
    }

    /** What a kind of build has to know about itself. */
    public interface Project<F> {
        /** Works out the tree. Throws DepGuardException when there is none. */
        Look look(F files);

        Place placeFor(F files, Move move);

        F apply(F files, Place place, Move move);

        /** The wanted version if it was published, otherwise the next finished release, or null. */
        String releaseFrom(String groupId, String artifactId, String wanted);
    }

    /** @param before how many known vulnerabilities there were at first */
    public record Outcome<F>(
            F files, String limit, List<Change> changes, int before, List<Leftover> remaining, List<String> notices) {}

    public static final int DECIDES_MANY = 0;
    public static final int IN_FILES = 1;
    public static final int NEW_ENTRY = 2;

    private static final int MAX_ROUNDS = 12;
    private static final int MAX_RETRIES = 12;
    private static final List<String> SEVERITIES = List.of("critical", "high", "medium");

    /** Groups whose libraries are each released on their own, so an equal version means nothing. */
    private static final Set<String> RELEASED_ALONE = Set.of(
            "org.apache.commons", "org.webjars", "org.webjars.npm", "org.webjars.bower", "org.codehaus.plexus");

    /** The files after a round, with what is still wrong with them. */
    private record State<F>(F files, Map<Place, Change> changes, Look look, VulnerabilityReport report) {

        /** Fewer critical ones count first, then high, then medium, then the rest. */
        int compareTo(State<F> other) {
            int[] mine = counts();
            int[] theirs = other.counts();
            for (int i = 0; i < mine.length; i++) {
                if (mine[i] != theirs[i]) {
                    return Integer.compare(mine[i], theirs[i]);
                }
            }
            return 0;
        }

        private int[] counts() {
            int[] counts = new int[SEVERITIES.size() + 1];
            for (AffectedJar jar : report.jars()) {
                for (Vulnerability v : jar.vulnerabilities()) {
                    int index = SEVERITIES.indexOf(v.severity());
                    counts[index < 0 ? SEVERITIES.size() : index]++;
                }
            }
            return counts;
        }

        int total() {
            return report.jars().stream().mapToInt(j -> j.vulnerabilities().size()).sum();
        }
    }

    /** Why a jar was held back. */
    private record Held(String reason, Change also) {}

    /**
     * @param suspects the jars moved right after the best state, when nothing after it was acceptable
     * @param tooFar   the jars that those moves pushed further than allowed
     * @param broken   true when those moves left no possible tree
     * @param pinned   the jars that stayed where they were although their version was changed
     */
    private record Run<F>(
            State<F> best,
            Set<String> suspects,
            List<Change> tooFar,
            boolean broken,
            Set<String> pinned,
            Map<String, String> origins) {}

    private final Project<F> project;
    private final VulnerabilityService vulnerabilities;
    private final Level limit;
    private final Map<F, State<F>> known = new HashMap<>();
    private State<F> original;

    /**
     * @param limit the largest step any jar in the tree may take, whether its version is changed here
     *              or moves as a result of such a change
     */
    public FixRounds(Project<F> project, VulnerabilityService vulnerabilities, Level limit) {
        this.project = project;
        this.vulnerabilities = vulnerabilities;
        this.limit = limit;
    }

    public Outcome<F> fix(F files) {
        original = state(files, Map.of());
        Map<String, Held> held = new HashMap<>();
        Run<F> run = settle(held.keySet());
        run.pinned().forEach(name -> held.put(name, new Held("pinned", null)));
        State<F> best = run.best();
        // A fixed version can bring in jars with worse problems, or push another jar over the limit.
        // Then find out which move did it, and hold that jar back so that the others still get fixed.
        int retries = 0;
        while (!run.suspects().isEmpty() && retries < MAX_RETRIES) {
            Run<F> next = null;
            String culprit = null;
            for (String suspect : run.suspects()) {
                Set<String> without = new HashSet<>(held.keySet());
                without.add(suspect);
                Run<F> other = settle(without);
                retries++;
                if (next == null || other.best().compareTo(next.best()) < 0) {
                    next = other;
                    culprit = suspect;
                }
            }
            List<Change> caused = new ArrayList<>(run.tooFar());
            caused.removeAll(next.tooFar());
            held.put(culprit, run.broken() ? new Held("no-tree", null)
                    : caused.isEmpty() ? new Held("worse", null) : new Held("side-effect", caused.get(0)));
            next.pinned().forEach(name -> held.putIfAbsent(name, new Held("pinned", null)));
            run = next;
            if (run.best().compareTo(best) <= 0) {
                best = run.best();
            }
        }

        Map<String, String> origins = run.origins();
        List<Leftover> remaining = best.report().jars().stream().map(jar -> leftover(jar, origins, held)).toList();
        return new Outcome<>(best.files(), limit.label(), List.copyOf(best.changes().values()), original.total(),
                remaining, best.look().notices());
    }

    /** Runs until no change is without effect, so that none of those stays in the files. */
    private Run<F> settle(Set<String> held) {
        Set<String> all = new HashSet<>(held);
        Set<String> pinned = new LinkedHashSet<>();
        while (true) {
            Run<F> run = run(all);
            if (run.pinned().isEmpty()) {
                return new Run<>(run.best(), run.suspects(), run.tooFar(), run.broken(), pinned, run.origins());
            }
            pinned.addAll(run.pinned());
            all.addAll(run.pinned());
        }
    }

    private Run<F> run(Set<String> held) {
        Map<Place, Change> changes = new LinkedHashMap<>();
        Map<String, Move> families = new HashMap<>();
        Map<String, String> origins = new HashMap<>();
        Set<String> tried = new HashSet<>();
        Set<String> suspects = new LinkedHashSet<>();
        List<Change> tooFar = List.of();
        State<F> now = original;
        State<F> best = original;

        for (int round = 0; round < MAX_ROUNDS; round++) {
            List<Used> jars = now.look().jars();
            jars.forEach(jar -> origins.putIfAbsent(jar.key(), jar.jar().version()));

            F current = now.files();
            List<Move> moves = moves(jars, now.report(), families, origins);
            Predicate<Move> allowed = m -> !held.contains(m.used().name()) && !tried.contains(m.key())
                    && Level.between(origins.get(m.used().key()), m.to()).compareTo(limit) <= 0;
            moves.removeIf(allowed.negate());
            moves.replaceAll(m -> relativeInFile(current, m, jars, allowed));
            Map<Place, Move> planned = plan(current, moves);
            if (planned.isEmpty()) {
                break;
            }
            planned.values().forEach(m -> tried.add(m.key()));
            if (now == best) {
                suspects.clear();
                planned.values().forEach(m -> suspects.add(m.used().name()));
            }
            F files = current;
            for (Map.Entry<Place, Move> entry : planned.entrySet()) {
                Place place = entry.getKey();
                Move move = entry.getValue();
                String old = move.jar().version();
                files = project.apply(files, place, move);
                Change change = new Change(place.where(), place.name(), old, move.to(),
                        Level.between(old, move.to()).label(), move.follows());
                changes.merge(place, change, (first, next) -> new Change(first.where(), first.name(), first.from(),
                        next.to(), Level.between(first.from(), next.to()).label(), first.follows()));
                families.put(family(move.jar()) + "@" + old, move);
            }
            try {
                now = state(files, changes);
            } catch (DepGuardException e) {
                if (e.status() == 502) {
                    throw e;
                }
                return new Run<>(best, suspects, List.of(), true, Set.of(), origins);
            }
            Set<String> pinned = new LinkedHashSet<>();
            for (Move move : planned.values()) {
                if (now.look().jars().stream().anyMatch(j -> j.key().equals(move.used().key())
                        && j.jar().version().equals(move.jar().version()))) {
                    pinned.add(move.used().name());
                }
            }
            if (!pinned.isEmpty()) {
                return new Run<>(best, suspects, List.of(), false, pinned, origins);
            }
            tooFar = tooFar(now);
            if (tooFar.isEmpty() && now.compareTo(best) <= 0) {
                best = now;
            }
        }
        return now == best
                ? new Run<>(best, Set.of(), List.of(), false, Set.of(), origins)
                : new Run<>(best, suspects, tooFar, false, Set.of(), origins);
    }

    /** The jars that ended up further from their original version than allowed, for whatever reason. */
    private List<Change> tooFar(State<F> now) {
        Map<String, String> before = new HashMap<>();
        original.look().jars().forEach(jar -> before.putIfAbsent(jar.key(), jar.jar().version()));
        Set<Change> found = new LinkedHashSet<>();
        for (Used used : now.look().jars()) {
            String version = used.jar().version();
            String from = before.getOrDefault(used.key(), version);
            Level step = Level.between(from, version);
            if (step.compareTo(limit) > 0) {
                found.add(new Change("tree", used.name(), from, version, step.label(), null));
            }
        }
        return List.copyOf(found);
    }

    /** Works out the tree and checks it. Files seen before are not checked again. */
    private State<F> state(F files, Map<Place, Change> changes) {
        State<F> seen = known.get(files);
        if (seen == null) {
            Look look = project.look(files);
            seen = new State<>(files, Map.of(), look, vulnerabilities.check(look.jars().stream()
                    .map(u -> new JarName(u.jar().groupId(), u.jar().artifactId(), u.jar().version()))
                    .toList()));
            known.put(files, seen);
        }
        return new State<>(files, new LinkedHashMap<>(changes), seen.look(), seen.report());
    }

    /** What has to move: every vulnerable jar with a fix, and jars left behind by an earlier move. */
    private List<Move> moves(
            List<Used> jars, VulnerabilityReport report, Map<String, Move> families, Map<String, String> origins) {
        Map<String, AffectedJar> affected = new HashMap<>();
        report.jars().forEach(jar -> affected.put(jar.groupId() + ":" + jar.artifactId() + ":" + jar.version(), jar));

        List<Move> moves = new ArrayList<>();
        for (Used used : jars) {
            Node jar = used.jar();
            String origin = origins.get(used.key());
            AffectedJar problem = affected.get(used.name() + ":" + jar.version());
            String to = problem == null ? null : target(problem, origin, limit);
            if (to != null) {
                moves.add(new Move(used, to, null));
                continue;
            }
            Move ahead = families.get(family(jar) + "@" + jar.version());
            if (ahead != null && Level.between(origin, ahead.to()).compareTo(limit) <= 0
                    && ahead.to().equals(project.releaseFrom(jar.groupId(), jar.artifactId(), ahead.to()))) {
                moves.add(new Move(used, ahead.to(), ahead.follows() == null ? ahead.jar().artifactId() : ahead.follows()));
            }
        }
        return moves;
    }

    /**
     * A jar that is not in the files would need a new entry. If a jar released together with it is in
     * the files, raising that one usually brings the right version along, so that is tried first.
     */
    private Move relativeInFile(F files, Move move, List<Used> jars, Predicate<Move> allowed) {
        if (project.placeFor(files, move).round() != NEW_ENTRY) {
            return move;
        }
        String leader = move.follows() == null ? move.jar().artifactId() : move.follows();
        for (Used used : jars) {
            Node jar = used.jar();
            Move relative = new Move(used, move.to(), leader);
            if (used.classpath().equals(move.used().classpath()) && jar.version().equals(move.jar().version())
                    && family(jar).equals(family(move.jar())) && allowed.test(relative)
                    && project.placeFor(files, relative).round() != NEW_ENTRY
                    && move.to().equals(project.releaseFrom(jar.groupId(), jar.artifactId(), move.to()))) {
                return relative;
            }
        }
        return move;
    }

    /**
     * The version to move a vulnerable jar to: the one that fixes all that can be fixed, or, when
     * that is too large a step, the one that fixes the most within the limit.
     */
    private String target(AffectedJar jar, String origin, Level allowed) {
        List<String> wanted = new ArrayList<>();
        if (jar.bestVersion() != null) {
            wanted.add(jar.bestVersion());
        }
        jar.vulnerabilities().stream()
                .map(Vulnerability::fixedIn)
                .filter(Objects::nonNull)
                .sorted((a, b) -> VersionOrder.compare(b, a))
                .forEach(wanted::add);
        for (String version : wanted) {
            String release = project.releaseFrom(jar.groupId(), jar.artifactId(), version);
            if (release != null && Level.between(origin, release).compareTo(allowed) <= 0) {
                return release;
            }
        }
        return null;
    }

    private Leftover leftover(AffectedJar jar, Map<String, String> origins, Map<String, Held> held) {
        String name = jar.groupId() + ":" + jar.artifactId();
        String origin = origins.entrySet().stream()
                .filter(e -> e.getKey().endsWith("|" + name)).map(Map.Entry::getValue)
                .min(VersionOrder::compare).orElse(jar.version());
        String within = target(jar, origin, limit);
        String to = within != null ? within : target(jar, origin, Level.MAJOR);
        if (to == null) {
            return new Leftover(jar, "no-fix", null, null, null);
        }
        Held why = within == null ? new Held("limit", null) : held.getOrDefault(name, new Held("worse", null));
        return new Leftover(jar, why.reason(), to, Level.between(origin, to).label(), why.also());
    }

    /** Finds the spot in the files for each move, and keeps the ones that belong in this round. */
    private Map<Place, Move> plan(F files, List<Move> moves) {
        Map<Place, Move> all = new LinkedHashMap<>();
        for (Move move : moves) {
            // Two jars can share a spot, such as one property. The higher version then serves both.
            all.merge(project.placeFor(files, move), move, (a, b) -> VersionOrder.compare(a.to(), b.to()) >= 0 ? a : b);
        }
        int round = all.keySet().stream().mapToInt(Place::round).min().orElse(0);
        all.keySet().removeIf(p -> p.round() != round);
        return all;
    }

    /** Jars that share this and a version are released together, such as log4j-core and log4j-api. */
    private static String family(Node jar) {
        return RELEASED_ALONE.contains(jar.groupId()) ? jar.groupId() + ":" + jar.artifactId() : familyRoot(jar.groupId());
    }

    public static String familyRoot(String group) {
        if (group == null) {
            return "";
        }
        String[] parts = group.split("\\.");
        return parts.length <= 3 ? group : String.join(".", parts[0], parts[1], parts[2]);
    }
}
