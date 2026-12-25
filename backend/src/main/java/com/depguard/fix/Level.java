package com.depguard.fix;

import com.depguard.resolve.DepGuardException;
import java.util.Locale;

/** How big the step from one version to another is. Patch is the smallest, major the largest. */
public enum Level {
    PATCH,
    MINOR,
    MAJOR;

    /** Minor is the default, because by convention only major versions break existing code. */
    public static Level of(String name) {
        if (name == null || name.isBlank()) {
            return MINOR;
        }
        try {
            return valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw DepGuardException.badInput("The update size has to be patch, minor or major, not " + name + ".");
        }
    }

    /** 2.14.1 to 2.14.2 is a patch, to 2.17.0 is minor, and to 3.0 is major. */
    static Level between(String from, String to) {
        String[] a = from.split("[.\\-_+]");
        String[] b = to.split("[.\\-_+]");
        if (!part(a, 0).equals(part(b, 0))) {
            return MAJOR;
        }
        return part(a, 1).equals(part(b, 1)) ? PATCH : MINOR;
    }

    private static String part(String[] parts, int index) {
        return index < parts.length && !parts[index].isEmpty() ? parts[index] : "0";
    }

    String label() {
        return name().toLowerCase(Locale.ROOT);
    }
}
