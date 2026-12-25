package com.depguard.gradle;

import com.depguard.resolve.DepGuardException;
import java.util.HashMap;
import java.util.Map;

/**
 * The files of a Gradle project that say something about versions. Only the build file is required.
 *
 * @param build      build.gradle or build.gradle.kts
 * @param properties gradle.properties, or an empty text
 * @param catalog    gradle/libs.versions.toml, or an empty text
 */
public record GradleProject(String build, String properties, String catalog) {

    enum File {
        BUILD, PROPERTIES, CATALOG
    }

    /** A stretch of text in one of the files. */
    record Span(File file, int start, int end) {}

    public GradleProject {
        build = build == null ? "" : build;
        properties = properties == null ? "" : properties;
        catalog = catalog == null ? "" : catalog;
        if (build.isBlank()) {
            throw DepGuardException.badInput("Paste your build.gradle or build.gradle.kts first.");
        }
        if (build.contains("<project") && build.contains("</project>")) {
            throw DepGuardException.badInput("This is a pom.xml. Paste it on the Maven screen instead.");
        }
    }

    String text(File file) {
        return switch (file) {
            case BUILD -> build;
            case PROPERTIES -> properties;
            case CATALOG -> catalog;
        };
    }

    String text(Span span) {
        return text(span.file()).substring(span.start(), span.end());
    }

    GradleProject with(File file, String text) {
        Map<File, String> all = new HashMap<>(Map.of(File.BUILD, build, File.PROPERTIES, properties, File.CATALOG, catalog));
        all.put(file, text);
        return new GradleProject(all.get(File.BUILD), all.get(File.PROPERTIES), all.get(File.CATALOG));
    }

    GradleProject with(Span span, String replacement) {
        String text = text(span.file());
        return with(span.file(), text.substring(0, span.start()) + replacement + text.substring(span.end()));
    }
}
