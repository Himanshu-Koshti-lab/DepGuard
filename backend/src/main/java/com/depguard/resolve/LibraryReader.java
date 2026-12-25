package com.depguard.resolve;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Reads what single libraries say about themselves, without working out a tree. The Gradle side uses
 * it to apply Gradle's own rules. One reader serves one request and remembers what it has read.
 */
public final class LibraryReader implements AutoCloseable {

    public record Name(String group, String artifact, String version) {
        @Override
        public String toString() {
            return group + ":" + artifact + ":" + version;
        }
    }

    /** "*" stands for any group or any artifact. */
    public record Exclusion(String group, String artifact) {}

    /** @param scope the Maven scope, "compile" when the pom does not say */
    public record Needed(
            Name name, String scope, boolean optional, String type, String classifier, List<Exclusion> exclusions) {}

    /**
     * @param needs     the dependencies in the pom, with parents and managed versions applied
     * @param managed   the dependencyManagement of the pom, which makes it usable as a bom
     * @param movedTo   the library that replaces this one, or null
     * @param metadata  the Gradle module file as JSON text, or null when the library has none
     */
    public record Library(boolean hasJar, List<Needed> needs, List<Needed> managed, Name movedTo, String metadata) {}

    private static final int AT_ONCE = 8;

    private final Function<Name, Library> read;
    private final Function<Name, VersionList> versions;
    private final BiFunction<Name, Map<String, String>, List<Needed>> managed;
    private final Map<Name, CompletableFuture<Library>> libraries = new ConcurrentHashMap<>();
    private final Map<Name, VersionList> versionLists = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(AT_ONCE, task -> {
        Thread thread = new Thread(task, "library-reader");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * @param read     returns null for a library that does not exist
     * @param versions takes a name whose version is ignored, and returns an empty list when nothing is found
     * @param managed  reads the versions a bom sets, with some of its properties replaced. Null when it does not exist
     */
    LibraryReader(
            Function<Name, Library> read,
            Function<Name, VersionList> versions,
            BiFunction<Name, Map<String, String>, List<Needed>> managed) {
        this.read = read;
        this.versions = versions;
        this.managed = managed;
    }

    /** The versions a bom sets, after replacing some of its properties. Returns null when there is no such bom. */
    public List<Needed> managed(Name bom, Map<String, String> properties) {
        return managed.apply(bom, properties);
    }

    /** Starts reading several libraries at the same time, because most of the time goes into waiting. */
    public void prepare(Collection<Name> names) {
        names.forEach(this::start);
    }

    /** Returns null when no repository has this library. */
    public Library library(Name name) {
        try {
            Library found = start(name).join();
            return found == MISSING ? null : found;
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException problem) {
                throw problem;
            }
            throw e;
        }
    }

    public VersionList versions(String group, String artifact) {
        return versionLists.computeIfAbsent(new Name(group, artifact, ""), versions);
    }

    private static final Library MISSING = new Library(false, List.of(), List.of(), null, null);

    private CompletableFuture<Library> start(Name name) {
        return libraries.computeIfAbsent(name, n -> CompletableFuture.supplyAsync(() -> {
            Library found = read.apply(n);
            return found == null ? MISSING : found;
        }, workers));
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
