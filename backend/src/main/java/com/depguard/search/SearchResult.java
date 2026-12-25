package com.depguard.search;

import java.util.List;

/**
 * @param matches best match first
 * @param notice  set when Maven Central could not be searched and only the built-in list was used
 */
public record SearchResult(List<Match> matches, String notice) {

    /** @param releases how many versions Maven Central knows about, or 0 when that is not known */
    public record Match(String groupId, String artifactId, int releases) {}
}
