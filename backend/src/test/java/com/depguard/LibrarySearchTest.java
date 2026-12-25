package com.depguard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.depguard.search.LibrarySearch;
import com.depguard.search.SearchResult;
import com.depguard.search.SearchResult.Match;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LibrarySearchTest {

    private HttpServer central;
    private int status = 200;

    /** What Maven Central's search answers, by query. */
    private Map<String, String> answers = Map.of();

    @BeforeEach
    void startServer() throws Exception {
        central = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        central.createContext("/select", exchange -> {
            String raw = exchange.getRequestURI().getRawQuery();
            String q = URLDecoder.decode(raw.substring(raw.indexOf("q=") + 2), StandardCharsets.UTF_8);
            byte[] body = ("{\"responseHeader\":{\"status\":0},\"response\":{\"numFound\":1,\"docs\":["
                    + answers.getOrDefault(q, "") + "]}}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        central.start();
    }

    @AfterEach
    void stopServer() {
        central.stop(0);
    }

    private SearchResult search(String query) {
        return new LibrarySearch(URI.create("http://127.0.0.1:" + central.getAddress().getPort() + "/select")).search(query);
    }

    private static String doc(String g, String a, String p, int releases) {
        return "{\"id\":\"" + g + ":" + a + "\",\"g\":\"" + g + "\",\"a\":\"" + a + "\",\"latestVersion\":\"1\",\"p\":\"" + p
                + "\",\"versionCount\":" + releases + ",\"text\":[\".jar\"]}";
    }

    private static List<String> names(SearchResult result) {
        return result.matches().stream().map(m -> m.groupId() + ":" + m.artifactId()).toList();
    }

    @Test
    void putsTheRealSpringWebAboveLookalikes() {
        // Taken from what Maven Central really answers for "spring web".
        answers = Map.of(
                "spring web", doc("spring", "spring-web", "jar", 1) + "," + doc("io.quarkus", "quarkus-spring-web-parent", "pom", 362),
                "a:spring-web", doc("cn.ipokerface", "spring-web", "jar", 21) + "," + doc("org.springframework", "spring-web", "jar", 300));

        SearchResult result = search("Spring Web");

        assertEquals(new Match("org.springframework", "spring-web", 300), result.matches().get(0));
        assertNull(result.notice());
        assertTrue(names(result).contains("cn.ipokerface:spring-web"));
    }

    @Test
    void ranksUnknownLibrariesByHowOftenTheyWereReleased() {
        answers = Map.of("widget", doc("a.small", "widget", "jar", 1) + "," + doc("b.big", "widget", "jar", 90)
                + "," + doc("c.parent", "widget", "pom", 90));

        assertEquals(List.of("b.big:widget", "c.parent:widget", "a.small:widget"), names(search("widget")));
    }

    @Test
    void findsLibrariesByWhatTheyAreFor() {
        assertEquals("io.jsonwebtoken:jjwt-api", names(search("jwt token")).get(0));
    }

    @Test
    void acceptsAFullName() {
        assertEquals("org.springframework:spring-web", names(search("org.springframework:spring-web")).get(0));
    }

    @Test
    void stillListsWellKnownLibrariesWhenCentralIsDown() {
        status = 503;

        SearchResult result = search("guava");

        assertEquals("com.google.guava:guava", names(result).get(0));
        assertTrue(result.notice().contains("didn't answer"));
    }

    @Test
    void ignoresSearchSyntax() {
        assertEquals(List.of(), search("*:* && ()").matches());
    }
}
