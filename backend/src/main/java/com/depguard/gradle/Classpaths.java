package com.depguard.gradle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Knows which Gradle configuration ends up on which classpath. */
final class Classpaths {

    /** @param runtime true when it is something to run, so that runtime-only libraries count as well */
    record Kind(String key, String label, boolean runtime) {}

    static final Kind RUNTIME = new Kind("runtimeClasspath", "Runtime", true);
    static final Kind COMPILE = new Kind("compileClasspath", "Compile", false);
    static final Kind TEST = new Kind("testRuntimeClasspath", "Tests", true);
    static final Kind PROCESSORS = new Kind("annotationProcessor", "Annotation processors", true);

    private static final Set<String> CODE_GENERATORS = Set.of("annotationProcessor", "testAnnotationProcessor", "kapt", "kaptTest", "ksp", "kspTest");

    private Classpaths() {}

    /** The classpaths a configuration is part of. An unknown one stands for itself. */
    static List<Kind> of(String configuration) {
        if (CODE_GENERATORS.contains(configuration)) {
            return List.of(PROCESSORS);
        }
        switch (configuration) {
            case "developmentOnly":
                return List.of(RUNTIME);
            case "testAndDevelopmentOnly":
                return List.of(RUNTIME, TEST);
            case "providedCompile":
                return List.of(RUNTIME, COMPILE, TEST);
            case "providedRuntime", "runtime":
                return List.of(RUNTIME, TEST);
            default:
        }
        String name = configuration.toLowerCase(Locale.ROOT);
        if (name.contains("test")) {
            return List.of(TEST);
        }
        if (name.endsWith("implementation") || name.endsWith("api") || name.equals("compile")) {
            return List.of(RUNTIME, COMPILE, TEST);
        }
        if (name.endsWith("runtimeonly")) {
            return List.of(RUNTIME, TEST);
        }
        if (name.endsWith("compileonly") || name.endsWith("compileonlyapi")) {
            return List.of(COMPILE);
        }
        return List.of(new Kind(configuration, configuration, true));
    }

    /** All classpaths the given configurations fill, in the order they are shown. */
    static List<Kind> all(List<String> configurations) {
        List<Kind> found = new ArrayList<>();
        for (Kind usual : List.of(RUNTIME, COMPILE, TEST, PROCESSORS)) {
            if (configurations.stream().anyMatch(c -> of(c).contains(usual))) {
                found.add(usual);
            }
        }
        configurations.stream().flatMap(c -> of(c).stream()).filter(k -> !found.contains(k)).distinct().forEach(found::add);
        return found;
    }
}
