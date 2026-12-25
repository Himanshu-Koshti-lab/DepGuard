package com.depguard;

import com.depguard.resolve.VersionOrder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

/** A stand-in for OSV.dev that decides by version range which vulnerabilities apply, as the real one does. */
public final class FakeOsv implements AutoCloseable {

    private record Entry(String id, String library, String severity, String introduced, String fixed) {}

    private final List<Entry> entries = new ArrayList<>();
    private final HttpServer server;
    private boolean down;

    public FakeOsv() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/v1/querybatch", this::query);
        server.createContext("/v1/vulns/", this::details);
        server.start();
    }

    /** @param fixed the first version without the problem, or null when there is none */
    public FakeOsv vulnerable(String library, String id, String severity, String introduced, String fixed) {
        entries.add(new Entry(id, library, severity, introduced, fixed));
        return this;
    }

    public void goDown() {
        down = true;
    }

    public URI address() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
    }

    private void query(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        List<String> results = new ArrayList<>();
        for (var element : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("queries")) {
            JsonObject query = element.getAsJsonObject();
            String library = query.getAsJsonObject("package").get("name").getAsString();
            String version = query.get("version").getAsString();
            List<String> hits = entries.stream()
                    .filter(e -> e.library().equals(library)
                            && VersionOrder.compare(version, e.introduced()) >= 0
                            && (e.fixed() == null || VersionOrder.compare(version, e.fixed()) < 0))
                    .map(e -> "{\"id\":\"" + e.id() + "\",\"modified\":\"1\"}")
                    .toList();
            results.add(hits.isEmpty() ? "{}" : "{\"vulns\":[" + String.join(",", hits) + "]}");
        }
        answer(exchange, "{\"results\":[" + String.join(",", results) + "]}");
    }

    private void details(HttpExchange exchange) throws IOException {
        String id = exchange.getRequestURI().getPath().substring("/v1/vulns/".length());
        Entry e = entries.stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        answer(exchange, "{\"id\":\"" + id + "\",\"summary\":\"Problem " + id + "\",\"database_specific\":{\"severity\":\""
                + e.severity() + "\"},\"affected\":[{\"package\":{\"ecosystem\":\"Maven\",\"name\":\"" + e.library()
                + "\"},\"ranges\":[{\"type\":\"ECOSYSTEM\",\"events\":[{\"introduced\":\"" + e.introduced() + "\"}"
                + (e.fixed() == null ? "" : ",{\"fixed\":\"" + e.fixed() + "\"}") + "]}]}]}");
    }

    private void answer(HttpExchange exchange, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(down ? 503 : 200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
