package com.depguard;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Serves a repository folder over http, like a company's Nexus or Artifactory. */
public final class FakeRepository implements AutoCloseable {

    private final HttpServer server;

    /** The paths asked for, and the logins that came with them. */
    public final List<String> paths = new CopyOnWriteArrayList<>();
    public final List<String> logins = new CopyOnWriteArrayList<>();

    /**
     * @param login   "user:password", or null when anyone may read
     * @param refusal the status for a missing or wrong login. Some servers use 404 to give nothing away
     */
    public FakeRepository(Path folder, String login, int refusal) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        String expected = login == null ? null
                : "Basic " + Base64.getEncoder().encodeToString(login.getBytes(StandardCharsets.UTF_8));
        server.createContext("/repository/maven", exchange -> {
            String path = exchange.getRequestURI().getPath().substring("/repository/maven".length());
            String sent = exchange.getRequestHeaders().getFirst("Authorization");
            paths.add(path);
            if (sent != null) {
                logins.add(sent);
            }
            Path file = folder.resolve("." + path).normalize();
            boolean allowed = expected == null || expected.equals(sent);
            int status = !allowed ? refusal : Files.isRegularFile(file) ? 200 : 404;
            if (status == 401) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"company\"");
            }
            byte[] body = status == 200 ? Files.readAllBytes(file) : new byte[0];
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/repository/maven";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
