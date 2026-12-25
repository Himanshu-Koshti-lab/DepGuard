package com.depguard.resolve;

import java.util.List;

/**
 * @param title     what was resolved, such as "org.slf4j:slf4j-api:2.0.17" or a project name
 * @param kind      "dependency", "list" or "project"
 * @param tree      the direct dependencies, each with everything below it
 * @param jars      the final jars, one entry each, in the order Maven puts them on the classpath
 * @param conflicts how many times a library was asked for in a version that was not used
 * @param notices   things the person should know, such as a version that had to be guessed
 * @param text      the tree as plain text, in the style of "mvn dependency:tree"
 */
public record TreeResult(
        String title,
        String kind,
        List<Node> tree,
        List<Jar> jars,
        int conflicts,
        List<String> notices,
        String text) {

    /**
     * @param status      "used" for the copy that ends up in the project, "repeat" when the same
     *                    version is already used elsewhere, "replaced" when another version won
     * @param usedVersion the version that won, only set when status is "replaced"
     * @param managedFrom the version originally asked for, when dependencyManagement changed it
     * @param versionLeftOut true for a direct dependency whose version is not in the file itself, but
     *                    comes from a parent or dependencyManagement
     * @param problem     why what this library needs may not be shown: "missing" when no repository has
     *                    it, "unreadable" when its pom has errors, null when all is well
     */
    public record Node(
            String groupId,
            String artifactId,
            String version,
            String classifier,
            String type,
            String scope,
            boolean optional,
            String status,
            String usedVersion,
            String managedFrom,
            boolean versionLeftOut,
            String problem,
            List<Node> children) {}

    /**
     * @param neededBy the library this jar was brought in for, or null when it was asked for directly
     */
    public record Jar(
            String file, String groupId, String artifactId, String version, String scope, String neededBy) {}
}
