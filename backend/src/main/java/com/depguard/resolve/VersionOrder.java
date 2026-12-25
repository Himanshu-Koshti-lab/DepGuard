package com.depguard.resolve;

import org.eclipse.aether.util.version.GenericVersionScheme;
import org.eclipse.aether.version.InvalidVersionSpecificationException;
import org.eclipse.aether.version.Version;

/** Compares versions the way Maven does, so that 2.10 comes after 2.9 and 1.0-RC1 before 1.0. */
public final class VersionOrder {

    private static final GenericVersionScheme SCHEME = new GenericVersionScheme();

    private VersionOrder() {}

    public static int compare(String a, String b) {
        try {
            Version first = SCHEME.parseVersion(a);
            return first.compareTo(SCHEME.parseVersion(b));
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalStateException(e);
        }
    }
}
