package com.depguard.security;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.eclipse.aether.util.version.GenericVersionScheme;
import org.eclipse.aether.version.InvalidVersionSpecificationException;
import org.eclipse.aether.version.Version;

/** One entry of the OSV.dev database, with only the parts used here. */
record OsvRecord(
        String id,
        String summary,
        String withdrawn,
        List<String> aliases,
        List<Affected> affected,
        @SerializedName("database_specific") Extra extra) {

    record Extra(String severity) {}

    record Affected(@SerializedName("package") Library library, List<Range> ranges) {}

    record Library(String ecosystem, String name) {}

    record Range(String type, List<Event> events) {}

    record Event(String introduced, String fixed, @SerializedName("last_affected") String lastAffected) {}

    private static final GenericVersionScheme VERSIONS = new GenericVersionScheme();

    /** The CVE number if there is one, because that is the name people know. */
    String name() {
        if (aliases != null) {
            for (String alias : aliases) {
                if (alias.startsWith("CVE-")) {
                    return alias;
                }
            }
        }
        return id;
    }

    String severity() {
        String level = extra == null || extra.severity() == null ? "" : extra.severity().toLowerCase(Locale.ROOT);
        return switch (level) {
            case "critical", "high", "low" -> level;
            case "moderate", "medium" -> "medium";
            default -> "unrated";
        };
    }

    /**
     * Finds the fix on the release line the given version belongs to. One problem is often fixed in
     * several lines, for example in 2.3.1, 2.12.2 and 2.15.0.
     *
     * @return the version with the fix, or null when this version is not affected or has no fix
     */
    String fixFor(String library, String version) {
        Version used = parse(version);
        for (Affected entry : affected == null ? List.<Affected>of() : affected) {
            if (entry.library() == null || !"Maven".equals(entry.library().ecosystem())
                    || !library.equals(entry.library().name()) || entry.ranges() == null) {
                continue;
            }
            for (Range range : entry.ranges()) {
                String fix = fixInRange(range, used);
                if (fix != null) {
                    return fix;
                }
            }
        }
        return null;
    }

    private static String fixInRange(Range range, Version used) {
        if (range.events() == null || "GIT".equals(range.type())) {
            return null;
        }
        // Events come in pairs: a version that brings the problem in, then the one that ends it.
        boolean inside = false;
        for (Event event : range.events()) {
            if (event.introduced() != null) {
                inside = event.introduced().equals("0") || used.compareTo(parse(event.introduced())) >= 0;
            } else if (event.fixed() != null) {
                if (inside && used.compareTo(parse(event.fixed())) < 0) {
                    return event.fixed();
                }
                inside = false;
            } else if (event.lastAffected() != null) {
                inside = false;
            }
        }
        return null;
    }

    /**
     * The first version free of every problem in the list. Moving to one fix can land on a version
     * another problem still affects, so this keeps climbing until nothing applies.
     */
    static String fixForAll(List<OsvRecord> records, String library, String version) {
        String current = version;
        for (int step = 0; step < 100; step++) {
            String from = current;
            List<String> fixes = new ArrayList<>(records.stream()
                    .map(r -> r.fixFor(library, from))
                    .filter(Objects::nonNull)
                    .toList());
            if (step == 0 && fixes.size() < records.size()) {
                return null;
            }
            if (fixes.isEmpty()) {
                return current;
            }
            current = fixes.stream().max((a, b) -> parse(a).compareTo(parse(b))).orElseThrow();
        }
        return null;
    }

    private static Version parse(String version) {
        try {
            return VERSIONS.parseVersion(version);
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalStateException(e);
        }
    }
}
