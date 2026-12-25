package com.depguard.gradle;

import com.depguard.gradle.Request.Kind;
import com.depguard.resolve.LibraryReader.Exclusion;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reads a Gradle module file and picks the part that fits a normal Java project. */
final class GradleMetadata {

    /** @param hasJar false for a variant that only points to another library */
    record Variant(List<Request> requests, boolean hasJar) {}

    private record Module(List<Entry> variants) {}

    private record Entry(
            String name,
            Map<String, JsonElement> attributes,
            @SerializedName("available-at") At availableAt,
            List<Dependency> dependencies,
            List<Dependency> dependencyConstraints,
            List<Object> files) {

        String attribute(String key) {
            JsonElement value = attributes == null ? null : attributes.get(key);
            return value == null || value.isJsonNull() ? null : value.getAsString();
        }
    }

    private record At(String group, String module, String version) {}

    private record Dependency(
            String group,
            String module,
            Version version,
            List<Excluded> excludes,
            Map<String, JsonElement> attributes,
            ThirdParty thirdPartyCompatibility) {}

    private record Version(String requires, String strictly, String prefers) {
        String wanted() {
            return strictly != null ? strictly : requires != null ? requires : prefers;
        }
    }

    private record Excluded(String group, String module) {}

    private record ThirdParty(Artifact artifactSelector) {}

    private record Artifact(String name, String type, String extension, String classifier) {}

    private static final Gson GSON = new Gson();
    private static final String CATEGORY = "org.gradle.category";

    private GradleMetadata() {}

    /**
     * @param runtime true for what is needed to run, false for what is needed to compile
     * @return null when the file has nothing that fits, so the pom has to be used
     */
    static Variant read(String json, boolean platform, boolean runtime) {
        Module module;
        try {
            module = GSON.fromJson(json, Module.class);
        } catch (JsonParseException e) {
            return null;
        }
        if (module == null || module.variants() == null) {
            return null;
        }
        Entry best = null;
        int bestScore = -1;
        for (Entry entry : module.variants()) {
            int score = score(entry, platform, runtime);
            if (score > bestScore) {
                best = entry;
                bestScore = score;
            }
        }
        if (best == null) {
            return null;
        }
        List<Request> requests = new ArrayList<>();
        if (best.availableAt() != null) {
            At at = best.availableAt();
            requests.add(Request.library(at.group(), at.module(), at.version()));
            return new Variant(requests, false);
        }
        for (Dependency d : orEmpty(best.dependencies())) {
            requests.add(request(d, false));
        }
        for (Dependency d : orEmpty(best.dependencyConstraints())) {
            requests.add(request(d, true));
        }
        return new Variant(requests, !platform && best.files() != null && !best.files().isEmpty());
    }

    /** Below zero means that the variant does not fit at all. */
    private static int score(Entry entry, boolean platform, boolean runtime) {
        String category = entry.attribute(CATEGORY);
        boolean isPlatform = "platform".equals(category);
        if (isPlatform != platform || (!platform && category != null && !category.equals("library"))) {
            return -1;
        }
        String usage = entry.attribute("org.gradle.usage");
        boolean api = usage != null && usage.startsWith("java-api");
        boolean run = usage != null && usage.startsWith("java-runtime");
        if (usage != null && !api && !run && !usage.startsWith("kotlin")) {
            return -1;
        }
        // The compile side falls back to the runtime side, but not the other way round.
        if (runtime && api) {
            return -1;
        }
        String kotlin = entry.attribute("org.jetbrains.kotlin.platform.type");
        if (kotlin != null && !kotlin.equals("jvm")) {
            return -1;
        }
        String bundling = entry.attribute("org.gradle.dependency.bundling");
        if (bundling != null && !bundling.equals("external")) {
            return -1;
        }
        int score = 10;
        score += (runtime ? run : api) ? 100 : 0;
        score += "standard-jvm".equals(entry.attribute("org.gradle.jvm.environment")) ? 20 : 0;
        score -= "android".equals(entry.attribute("org.gradle.jvm.environment")) ? 5 : 0;
        score += kotlin != null ? 2 : 0;
        String elements = entry.attribute("org.gradle.libraryelements");
        score += elements == null || elements.startsWith("jar") ? 5 : 0;
        return score;
    }

    private static Request request(Dependency d, boolean constraint) {
        JsonElement category = d.attributes() == null ? null : d.attributes().get(CATEGORY);
        String kindName = category == null ? "" : category.getAsString();
        Kind kind = switch (kindName) {
            case "platform" -> Kind.PLATFORM;
            case "enforced-platform" -> Kind.ENFORCED_PLATFORM;
            default -> constraint ? Kind.CONSTRAINT : Kind.LIBRARY;
        };
        if (constraint) {
            kind = Kind.CONSTRAINT;
        }
        List<Exclusion> exclusions = orEmpty(d.excludes()).stream().map(e -> new Exclusion(e.group(), e.module())).toList();
        Artifact artifact = d.thirdPartyCompatibility() == null ? null : d.thirdPartyCompatibility().artifactSelector();
        Version version = d.version();
        return new Request(d.group(), d.module(), version == null ? null : version.wanted(), kind,
                version != null && version.strictly() != null, true,
                artifact == null ? null : artifact.classifier(), artifact == null ? null : artifact.type(), exclusions, null);
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
