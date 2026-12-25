package com.depguard.gradle;

import com.depguard.resolve.LibraryReader.Exclusion;
import java.util.List;

/**
 * One thing a Gradle build, or a library in it, asks for.
 *
 * @param version       null when the version has to come from somewhere else, such as a platform
 * @param kind          whether this brings in a jar, a platform, or only an opinion about a version
 * @param strict        true when no other version may be used
 * @param transitive    false when the things it needs are left out
 * @param configuration the Gradle configuration for requests from the build file, otherwise null
 */
record Request(
        String group,
        String artifact,
        String version,
        Kind kind,
        boolean strict,
        boolean transitive,
        String classifier,
        String type,
        List<Exclusion> exclusions,
        String configuration) {

    enum Kind {
        LIBRARY,
        PLATFORM,
        ENFORCED_PLATFORM,
        /** Takes part in choosing a version, but only if something else asks for the library. */
        CONSTRAINT
    }

    static Request library(String group, String artifact, String version) {
        return new Request(group, artifact, version, Kind.LIBRARY, false, true, null, null, List.of(), null);
    }

    String name() {
        return group + ":" + artifact;
    }

    Request with(String newVersion) {
        return new Request(group, artifact, newVersion, kind, strict, transitive, classifier, type, exclusions, configuration);
    }

    Request as(Kind newKind) {
        return new Request(group, artifact, version, newKind, strict, transitive, classifier, type, exclusions, configuration);
    }
}
