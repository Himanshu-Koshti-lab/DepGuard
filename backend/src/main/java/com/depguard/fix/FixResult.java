package com.depguard.fix;

import com.depguard.security.VulnerabilityReport.AffectedJar;
import java.util.List;

/**
 * @param pom       the fixed pom.xml, identical to the original apart from the changes listed
 * @param limit     the largest step that was allowed: "patch", "minor" or "major"
 * @param before    how many known vulnerabilities the original had
 * @param remaining the jars that still have known vulnerabilities with the fixed file
 */
public record FixResult(
        String pom, String limit, List<Change> changes, int before, List<Leftover> remaining, List<String> notices) {

    /**
     * @param where   "parent", "bom", "property", "version", "managed" for an entry that was already in
     *                dependencyManagement, or "added" for a new one there
     * @param name    the property name, or group:artifact of whatever the version belongs to
     * @param from    the version that was in use before
     * @param level   the size of the step: "patch", "minor" or "major"
     * @param follows the jar this one was moved along with, or null when it was vulnerable itself
     */
    public record Change(String where, String name, String from, String to, String level, String follows) {}

    /**
     * @param reason "no-fix" when no version fixes it, "limit" when the fix is a larger step than
     *               allowed, "side-effect" when the fix would push another jar over the limit, "worse"
     *               when it brings in worse problems than it solves, "no-tree" when no tree is possible,
     *               "pinned" when something in the build keeps the version whatever is changed
     * @param to     the version that would fix what can be fixed, or null
     * @param needs  the size of the step to that version, or null
     * @param also   for "side-effect", the other jar and how far it would move, otherwise null
     */
    public record Leftover(AffectedJar jar, String reason, String to, String needs, Change also) {}
}
