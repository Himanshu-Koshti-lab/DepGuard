package com.depguard.resolve;

/** A problem the person can act on. The message is shown on the page as it is. */
public class DepGuardException extends RuntimeException {

    private final int status;

    private DepGuardException(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public static DepGuardException badInput(String message) {
        return new DepGuardException(400, message, null);
    }

    public static DepGuardException notFound(String message) {
        return new DepGuardException(404, message, null);
    }

    public static DepGuardException unavailable(String message, Throwable cause) {
        return new DepGuardException(502, message, cause);
    }

    /** The HTTP status that fits this problem. */
    public int status() {
        return status;
    }
}
