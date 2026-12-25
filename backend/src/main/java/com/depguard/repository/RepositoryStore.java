package com.depguard.repository;

import com.depguard.resolve.DepGuardException;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Keeps the list of repositories in a file in the person's home folder. The built-in ones, such as
 * Maven Central, come from application.properties. They can be moved and switched off, not removed.
 */
public class RepositoryStore {

    /**
     * What the page sends. A password of null means "keep the saved one".
     *
     * @param id null for a new repository
     */
    public record Edit(String id, String name, String url, boolean enabled, String username, String password) {}

    /** What the page gets. The password itself never leaves the app. */
    public record View(
            String id, String name, String url, boolean enabled, boolean builtIn, String username, boolean hasPassword) {}

    private record Saved(List<RepositorySetting> repositories) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final List<RepositorySetting> builtIn;
    private final Path file;
    private volatile List<RepositorySetting> current;

    /** @param builtIn id=url pairs separated by commas */
    public RepositoryStore(String builtIn, Path folder) {
        this.builtIn = RepositorySetting.parse(builtIn);
        this.file = folder.resolve("repositories.json");
        this.current = load(savedList(folder));
    }

    /** The repositories to search, in order. */
    public List<RepositorySetting> enabled() {
        return current.stream().filter(RepositorySetting::enabled).toList();
    }

    public List<View> all() {
        return current.stream()
                .map(r -> new View(r.id(), r.name(), r.url(), r.enabled(), isBuiltIn(r.id()), r.username(), r.hasPassword()))
                .toList();
    }

    /** Replaces the whole list, in the order given. */
    public synchronized List<View> replace(List<Edit> edits) {
        if (edits == null || edits.stream().noneMatch(Edit::enabled)) {
            throw DepGuardException.badInput("At least one repository has to stay on.");
        }
        List<RepositorySetting> next = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Edit edit : edits) {
            RepositorySetting setting = read(edit);
            if (!isKnown(setting.id())) {
                setting = withId(setting, freeId(setting.name(), ids));
            }
            if (!ids.add(setting.id())) {
                throw DepGuardException.badInput("The repository " + setting.name() + " is in the list twice.");
            }
            next.add(setting);
        }
        addMissingBuiltIns(next, false);
        save(next);
        current = List.copyOf(next);
        return all();
    }

    /** Checks what was typed and fills in the saved password where it may be used. */
    public RepositorySetting read(Edit edit) {
        RepositorySetting saved = find(current, edit.id());
        if (isBuiltIn(edit.id())) {
            RepositorySetting original = find(builtIn, edit.id());
            return new RepositorySetting(original.id(), original.name(), original.url(), edit.enabled(), null, null);
        }
        String name = edit.name() == null ? "" : edit.name().strip();
        if (name.isEmpty()) {
            throw DepGuardException.badInput("Give the repository a name.");
        }
        String url = address(edit.url());
        String username = edit.username() == null || edit.username().isBlank() ? null : edit.username().strip();
        String password = null;
        if (username != null) {
            password = edit.password();
            if (password == null && saved != null && saved.hasPassword()) {
                // A saved password belongs to one server. It is never sent to another one.
                if (!sameServer(saved.url(), url) || !username.equals(saved.username())) {
                    throw DepGuardException.badInput("Enter the password again, because the address or the user name changed.");
                }
                password = saved.password();
            }
        }
        return new RepositorySetting(edit.id(), name, url, edit.enabled(), username, password);
    }

    private static String address(String typed) {
        String text = typed == null ? "" : typed.strip();
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            throw DepGuardException.badInput("That address can't be read. It should look like https://nexus.example.com/repository/maven-public");
        }
        boolean web = "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
        if (!web || uri.getHost() == null) {
            throw DepGuardException.badInput("The address has to start with https:// and look like https://nexus.example.com/repository/maven-public");
        }
        if (uri.getUserInfo() != null) {
            throw DepGuardException.badInput("Leave the user name and password out of the address, and enter them in their own fields.");
        }
        if (uri.getFragment() != null || uri.getQuery() != null) {
            throw DepGuardException.badInput("That is the address of a web page. Use the address of the repository itself. "
                    + "It usually contains /repository/ or /artifactory/.");
        }
        return text.replaceAll("/+$", "");
    }

    private static boolean sameServer(String a, String b) {
        URI first = URI.create(a);
        URI second = URI.create(b);
        return first.getScheme().equalsIgnoreCase(second.getScheme()) && first.getHost().equalsIgnoreCase(second.getHost())
                && first.getPort() == second.getPort();
    }

    private boolean isBuiltIn(String id) {
        return find(builtIn, id) != null;
    }

    private boolean isKnown(String id) {
        return isBuiltIn(id) || find(current, id) != null;
    }

    private static RepositorySetting find(List<RepositorySetting> list, String id) {
        return list.stream().filter(r -> Objects.equals(r.id(), id)).findFirst().orElse(null);
    }

    private static RepositorySetting withId(RepositorySetting r, String id) {
        return new RepositorySetting(id, r.name(), r.url(), r.enabled(), r.username(), r.password());
    }

    private String freeId(String name, Set<String> taken) {
        String base = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (base.isEmpty()) {
            base = "repository";
        }
        String id = base;
        for (int n = 2; taken.contains(id) || isKnown(id); n++) {
            id = base + "-" + n;
        }
        return id;
    }

    private void addMissingBuiltIns(List<RepositorySetting> list, boolean enabled) {
        for (RepositorySetting r : builtIn) {
            if (find(list, r.id()) == null) {
                list.add(new RepositorySetting(r.id(), r.name(), r.url(), enabled, null, null));
            }
        }
    }

    /** The saved list. Up to version 1.1 the app was called Jar Tree, and a list from then moves to the new folder. */
    private Path savedList(Path folder) {
        Path old = folder.resolveSibling(".jar-tree").resolve("repositories.json");
        if (Files.exists(file) || !Files.exists(old)) {
            return file;
        }
        try {
            Files.createDirectories(folder);
            return Files.move(old, file);
        } catch (IOException e) {
            // It is read where it is. The next save writes it to the new folder.
            return old;
        }
    }

    private List<RepositorySetting> load(Path from) {
        if (!Files.exists(from)) {
            return builtIn;
        }
        try {
            Saved saved = GSON.fromJson(Files.readString(from), Saved.class);
            List<RepositorySetting> list = new ArrayList<>();
            for (RepositorySetting r : saved.repositories()) {
                RepositorySetting original = find(builtIn, r.id());
                // The address of a built-in one always comes from application.properties.
                list.add(original == null ? r : new RepositorySetting(
                        original.id(), original.name(), original.url(), r.enabled(), null, null));
            }
            addMissingBuiltIns(list, true);
            return List.copyOf(list);
        } catch (IOException | JsonParseException | NullPointerException e) {
            // Keeps the damaged file for the person to look at, and starts with the built-in ones.
            try {
                Files.move(from, from.resolveSibling("repositories.damaged.json"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // The next save replaces it.
            }
            return builtIn;
        }
    }

    /** Writes a new file and then swaps it in, so a crash can't leave half a file. Only the owner may read it. */
    private void save(List<RepositorySetting> list) {
        try {
            Files.createDirectories(file.getParent());
            FileAttribute<?>[] onlyOwner = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new FileAttribute<?>[0];
            Path draft = Files.createTempFile(file.getParent(), "repositories", ".tmp", onlyOwner);
            Files.write(draft, GSON.toJson(new Saved(list)).getBytes(StandardCharsets.UTF_8));
            Files.move(draft, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw DepGuardException.unavailable("The list can't be saved in " + file.getParent() + ". Check that this folder can be written to.", e);
        }
    }
}
