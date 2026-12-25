package com.depguard.repository;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLException;

/**
 * Finds out whether a repository answers before it is used. Without this, a company server that is
 * only reachable over VPN would hold up every single file for the full waiting time.
 */
public class RepositoryCheck {

    public enum Status {
        OK, LOGIN_REFUSED, CERTIFICATE_NOT_TRUSTED, NO_ANSWER;

        /** What to tell the person, starting with the name of the repository. */
        public String describe(RepositorySetting r) {
            return switch (this) {
                case OK -> r.name() + " answers.";
                case LOGIN_REFUSED -> r.hasLogin()
                        ? r.name() + " refused the login. Check the user name and password."
                        : r.name() + " needs a login.";
                case CERTIFICATE_NOT_TRUSTED -> "Java doesn't trust the certificate of " + r.name()
                        + ". The README says how to add a company certificate.";
                case NO_ANSWER -> r.name() + " didn't answer. Check the address, and your VPN if it needs one.";
            };
        }
    }

    private record Remembered(Status status, long until) {}

    private static final long GOOD_FOR = Duration.ofMinutes(2).toNanos();
    private static final long BAD_FOR = Duration.ofSeconds(10).toNanos();

    private final Map<RepositorySetting, Remembered> remembered = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** Checks all at once and answers in the same order. A recent result is used again. */
    public List<Status> check(List<RepositorySetting> repositories) {
        List<CompletableFuture<Status>> running = repositories.stream().map(r -> {
            Remembered last = remembered.get(r);
            return last != null && last.until() - System.nanoTime() > 0
                    ? CompletableFuture.completedFuture(last.status())
                    : ask(r);
        }).toList();
        return running.stream().map(CompletableFuture::join).toList();
    }

    /** Checks one again, whatever was found before. */
    public Status checkNow(RepositorySetting repository) {
        return ask(repository).join();
    }

    private CompletableFuture<Status> ask(RepositorySetting r) {
        if (!r.url().startsWith("http")) {
            return CompletableFuture.completedFuture(Status.OK); // a folder, used by the tests
        }
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(r.url() + "/")).timeout(Duration.ofSeconds(10)).header("User-Agent", "depguard/1.0");
        if (r.hasLogin()) {
            String login = r.username() + ":" + (r.password() == null ? "" : r.password());
            request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(login.getBytes(StandardCharsets.UTF_8)));
        }
        return http.sendAsync(request.build(), HttpResponse.BodyHandlers.discarding())
                // Many servers don't list folders, so any answer but "log in" is a good sign.
                .thenApply(answer -> answer.statusCode() == 401 ? Status.LOGIN_REFUSED : Status.OK)
                .exceptionally(RepositoryCheck::reason)
                .thenApply(status -> {
                    long until = System.nanoTime() + (status == Status.OK ? GOOD_FOR : BAD_FOR);
                    remembered.put(r, new Remembered(status, until));
                    return status;
                });
    }

    private static Status reason(Throwable problem) {
        for (Throwable t = problem; t != null; t = t.getCause()) {
            if (t instanceof SSLException) {
                return Status.CERTIFICATE_NOT_TRUSTED;
            }
            if (t instanceof IOException && t.getCause() == null) {
                break;
            }
        }
        return Status.NO_ANSWER;
    }
}
