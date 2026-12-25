package com.depguard.repository;

import java.util.ArrayList;
import java.util.List;

/**
 * One place jars are looked up in.
 *
 * @param id       a short name for files and logs. Maven Central is always "central"
 * @param name     the name people see
 * @param username null when the repository needs no login
 */
public record RepositorySetting(String id, String name, String url, boolean enabled, String username, String password) {

    public static final String CENTRAL = "central";

    /** Reads id=url pairs separated by commas. */
    public static List<RepositorySetting> parse(String pairs) {
        List<RepositorySetting> list = new ArrayList<>();
        for (String entry : pairs.split(",")) {
            String[] pair = entry.strip().split("=", 2);
            if (pair.length != 2 || pair[0].isBlank() || pair[1].isBlank()) {
                throw new IllegalArgumentException(
                        "depguard.repositories must be id=url pairs separated by commas, but found: " + entry);
            }
            String id = pair[0].strip();
            String name = switch (id) {
                case CENTRAL -> "Maven Central";
                case "google" -> "Google's Maven repository";
                default -> id;
            };
            list.add(new RepositorySetting(id, name, pair[1].strip(), true, null, null));
        }
        return List.copyOf(list);
    }

    public boolean hasLogin() {
        return username != null && !username.isEmpty();
    }

    boolean hasPassword() {
        return password != null && !password.isEmpty();
    }

    /** Leaves the password out, so that it can't end up in a log. */
    @Override
    public String toString() {
        return id + " (" + url + (hasLogin() ? ", with login" : "") + (enabled ? "" : ", off") + ")";
    }
}
