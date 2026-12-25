package com.depguard.gradle;

import com.depguard.resolve.TreeResult.Jar;
import com.depguard.resolve.TreeResult.Node;
import java.util.List;

/**
 * @param classpaths what Gradle works out separately, because the versions can differ: what the
 *                   project runs with, what it compiles with, its tests, and code generators
 * @param springManagement true when Spring's plugin sets versions, so that a constraint has no effect
 * @param quote            the kind of quote the build file uses, for suggestions that fit in
 */
public record GradleResult(List<Classpath> classpaths, List<String> notices, boolean springManagement, String quote) {

    /**
     * @param key   the name Gradle uses, such as "runtimeClasspath"
     * @param label the name shown on the page
     * @param text  the tree in the style of "gradle dependencies"
     */
    public record Classpath(String key, String label, List<Node> tree, List<Jar> jars, int conflicts, String text) {}
}
