package com.depguard.gradle;

import com.depguard.gradle.GradleProject.Span;

/**
 * Something the project's files say about one library.
 *
 * @param origin where it is said
 * @param version how the version is written, or null when there is none
 */
record Declared(Origin origin, Request request, VersionText version) {

    enum Origin {
        DEPENDENCY, CONSTRAINT, PLATFORM,
        /** An entry or a bom in Spring's dependencyManagement block. */
        MANAGED, MANAGED_BOM,
        FORCED,
        /** The version of the Spring Boot plugin, which also decides the version of its bom. */
        PLUGIN
    }

    /**
     * How a version is written, so that it can be changed in place.
     *
     * @param variable the variable it comes from, or null when it is written out
     * @param here     the spot at the library itself: the version, or the name of the variable
     * @param before   what has to stand around a written-out version at that spot, such as a quote
     */
    record VersionText(String value, Variables.Variable variable, Span here, String before, String after) {}

    Declared with(Request newRequest) {
        return new Declared(origin, newRequest, version);
    }
}
