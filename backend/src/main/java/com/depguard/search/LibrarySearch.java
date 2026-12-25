package com.depguard.search;

import com.depguard.search.SearchResult.Match;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Finds libraries by name.
 *
 * <p>Maven Central's own search ranks by text match and upload date. Searching it for "spring web"
 * returns a hundred small projects and not Spring's own spring-web. So results are ranked again here:
 * exact names first, then libraries with a long release history, with a built-in list of widely used
 * libraries to settle the common cases.
 */
public class LibrarySearch {

    private static final int LIMIT = 20;

    private record Known(String groupId, String artifactId, String words) {}

    private record Doc(String g, String a, String p, int versionCount) {}

    private record Docs(List<Doc> docs) {}

    private record Answer(Docs response) {}

    private static final class Candidate {
        final String groupId;
        final String artifactId;
        String packaging = "jar";
        int releases;
        int knownRank = -1;

        Candidate(String groupId, String artifactId) {
            this.groupId = groupId;
            this.artifactId = artifactId;
        }
    }

    private final URI endpoint;
    private final List<Known> known = loadKnown();
    private final Set<String> knownGroups = new LinkedHashSet<>();
    private final Gson gson = new Gson();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public LibrarySearch(URI endpoint) {
        this.endpoint = endpoint;
        known.forEach(k -> knownGroups.add(k.groupId()));
    }

    public SearchResult search(String query) {
        // Only name characters are kept, so nothing typed here can act as search syntax.
        String cleaned = query.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.:\\-]+", " ").strip();
        List<String> words = List.of(cleaned.split("[\\s:\\-]+")).stream().filter(w -> !w.isEmpty()).toList();
        if (words.isEmpty()) {
            return new SearchResult(List.of(), null);
        }
        // "spring web" and "org.springframework:spring web" both point at an artifact called spring-web.
        String name = cleaned.substring(cleaned.lastIndexOf(':') + 1).strip().replaceAll("\\s+", "-");

        Map<String, Candidate> candidates = new LinkedHashMap<>();
        for (int i = 0; i < known.size(); i++) {
            Known k = known.get(i);
            if (words.stream().allMatch(k.words()::contains)) {
                candidate(candidates, k.groupId(), k.artifactId()).knownRank = i;
            }
        }

        String notice = null;
        CompletableFuture<List<Doc>> byText = fetch(String.join(" ", words));
        CompletableFuture<List<Doc>> byName = name.isEmpty() ? CompletableFuture.completedFuture(List.of()) : fetch("a:" + name);
        try {
            for (CompletableFuture<List<Doc>> answer : List.of(byName, byText)) {
                for (Doc doc : answer.join()) {
                    Candidate c = candidate(candidates, doc.g(), doc.a());
                    c.releases = Math.max(c.releases, doc.versionCount());
                    c.packaging = doc.p() == null ? "jar" : doc.p();
                }
            }
        } catch (CompletionException e) {
            notice = "Maven Central's search didn't answer, so only well-known libraries are listed. "
                    + "You can still enter a full name such as org.slf4j:slf4j-api.";
        }

        List<Match> matches = candidates.values().stream()
                .sorted(Comparator.comparingDouble((Candidate c) -> -score(c, name, words)))
                .limit(LIMIT)
                .map(c -> new Match(c.groupId, c.artifactId, c.releases))
                .toList();
        return new SearchResult(matches, notice);
    }

    private double score(Candidate c, String name, List<String> words) {
        String artifact = c.artifactId.toLowerCase(Locale.ROOT);
        double score = 4 * Math.log(c.releases + 1) / Math.log(2);
        if (artifact.equals(name)) {
            score += 40;
        } else if (artifact.startsWith(name)) {
            score += 15;
        }
        if (words.stream().allMatch(artifact::contains)) {
            score += 10;
        }
        if (c.knownRank >= 0) {
            score += 60 + 10.0 * (known.size() - c.knownRank) / known.size();
        } else if (knownGroups.contains(c.groupId)) {
            score += 15;
        }
        if (c.packaging.equals("pom") || c.packaging.contains("plugin") || c.packaging.contains("archetype")) {
            score -= 20;
        }
        return score;
    }

    private static Candidate candidate(Map<String, Candidate> all, String groupId, String artifactId) {
        return all.computeIfAbsent(groupId + ":" + artifactId, key -> new Candidate(groupId, artifactId));
    }

    private CompletableFuture<List<Doc>> fetch(String query) {
        URI uri = URI.create(endpoint + "?rows=100&wt=json&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(12))
                .header("Accept", "application/json")
                .header("User-Agent", "depguard/1.0")
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(this::read);
    }

    private List<Doc> read(HttpResponse<String> response) {
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Search answered with status " + response.statusCode());
        }
        try {
            Answer answer = gson.fromJson(response.body(), Answer.class);
            if (answer == null || answer.response() == null || answer.response().docs() == null) {
                throw new IllegalStateException("Search sent an answer in an unknown form");
            }
            return answer.response().docs();
        } catch (JsonParseException e) {
            throw new IllegalStateException("Search sent an answer that is not JSON", e);
        }
    }

    /** Each line is group:artifact, then optional extra words people use for it. */
    private static List<Known> loadKnown() {
        List<Known> list = new ArrayList<>();
        try (InputStream in = LibrarySearch.class.getResourceAsStream("/well-known-libraries.txt");
                BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] name = line.strip().split("\\s+", 2)[0].split(":");
                list.add(new Known(name[0], name[1], line.toLowerCase(Locale.ROOT)));
            }
        } catch (IOException e) {
            throw new IllegalStateException("The list of well-known libraries can't be read", e);
        }
        return list;
    }
}
