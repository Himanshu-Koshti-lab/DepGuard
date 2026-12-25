package com.depguard.resolve;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.eclipse.aether.version.Version;

/** Picks a sensible default out of everything a library has ever published. */
final class MavenVersions {

    private static final Pattern PREVIEW = Pattern.compile(
            "(?i).*(snapshot|alpha|beta|preview|incubating|[.\\-_](rc|cr|m|b|ea|pre|dev|pr)[.\\-_]?\\d*([.\\-_].*)?)$");

    /** Old uploads such as commons-io 20030203.000550 sort above every real release. */
    private static final Pattern DATE_STAMP = Pattern.compile("(19|20)\\d{6}(\\..*)?");

    private MavenVersions() {}

    static boolean isPreview(String version) {
        return PREVIEW.matcher(version).matches();
    }

    /** @param oldestFirst versions in the order the resolver returns them */
    static VersionList toList(List<Version> oldestFirst) {
        List<String> real = new ArrayList<>();
        List<String> dated = new ArrayList<>();
        for (Version v : oldestFirst) {
            String text = v.toString();
            (DATE_STAMP.matcher(text).matches() ? dated : real).add(text);
        }
        Collections.reverse(real);
        Collections.reverse(dated);
        List<String> all = new ArrayList<>(real);
        all.addAll(dated);
        String suggested = all.stream()
                .filter(v -> !isPreview(v))
                .findFirst()
                .orElse(all.isEmpty() ? null : all.get(0));
        return new VersionList(all, suggested);
    }
}
