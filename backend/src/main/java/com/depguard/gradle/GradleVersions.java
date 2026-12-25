package com.depguard.gradle;

import com.depguard.resolve.VersionList;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Orders and matches versions the way Gradle does, which differs from Maven in some corners. */
public final class GradleVersions {

    /** Words with a fixed place, lowest first. Any other word comes between "dev" and "rc". */
    private static final List<String> SPECIAL = List.of("rc", "snapshot", "final", "ga", "release", "sp");

    private static final Pattern RANGE = Pattern.compile("[\\[(\\]].*[\\])\\[]");
    private static final Pattern PARTS = Pattern.compile("[.\\-_+]|(?<=\\d)(?=[^\\d.\\-_+])|(?<=[^\\d.\\-_+])(?=\\d)");

    public static final Comparator<String> ORDER = GradleVersions::compare;

    private GradleVersions() {}

    public static int compare(String a, String b) {
        String[] x = PARTS.split(a);
        String[] y = PARTS.split(b);
        for (int i = 0; i < Math.min(x.length, y.length); i++) {
            int step = x[i].equals(y[i]) ? 0 : comparePart(x[i], y[i]);
            // Gradle treats RC and rc as the same, whatever comes after them.
            if (step != 0 || (!x[i].equals(y[i]) && !isNumber(x[i]))) {
                return step;
            }
        }
        if (x.length == y.length) {
            return 0;
        }
        // 1.1.0 is higher than 1.1, but 1.1-beta is lower.
        boolean firstIsLonger = x.length > y.length;
        String extra = firstIsLonger ? x[y.length] : y[x.length];
        return isNumber(extra) == firstIsLonger ? 1 : -1;
    }

    private static int comparePart(String a, String b) {
        boolean numberA = isNumber(a);
        boolean numberB = isNumber(b);
        if (numberA && numberB) {
            return new java.math.BigInteger(a).compareTo(new java.math.BigInteger(b));
        }
        if (numberA != numberB) {
            return numberA ? 1 : -1;
        }
        return place(a) != 0 || place(b) != 0 ? Integer.compare(place(a), place(b)) : a.compareTo(b);
    }

    private static int place(String word) {
        String lower = word.toLowerCase(Locale.ROOT);
        return lower.equals("dev") ? -1 : SPECIAL.indexOf(lower) + 1;
    }

    private static boolean isNumber(String part) {
        return !part.isEmpty() && part.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /** True for 1.+, latest.release and ranges such as [1.0,2.0). */
    static boolean isDynamic(String version) {
        return version.endsWith("+") || version.startsWith("latest.") || RANGE.matcher(version).matches();
    }

    /** Picks the highest published version a dynamic version allows, or null. */
    static String pick(String wanted, VersionList published) {
        return published.versions().stream().filter(v -> matches(wanted, v)).max(ORDER).orElse(null);
    }

    static boolean matches(String wanted, String version) {
        if (wanted.startsWith("latest.")) {
            return !wanted.equals("latest.release") || !version.toLowerCase(Locale.ROOT).contains("snapshot");
        }
        if (wanted.endsWith("+")) {
            String start = wanted.substring(0, wanted.length() - 1);
            return version.startsWith(start) || (start.endsWith(".") && version.equals(start.substring(0, start.length() - 1)));
        }
        if (!RANGE.matcher(wanted).matches()) {
            return wanted.equals(version);
        }
        String inner = wanted.substring(1, wanted.length() - 1);
        List<String> ends = new ArrayList<>(List.of(inner.split(",", -1)));
        if (ends.size() == 1) {
            return ends.get(0).strip().equals(version);
        }
        String low = ends.get(0).strip();
        String high = ends.get(1).strip();
        boolean lowIn = wanted.charAt(0) == '[';
        boolean highIn = wanted.endsWith("]");
        if (!low.isEmpty() && (lowIn ? compare(version, low) < 0 : compare(version, low) <= 0)) {
            return false;
        }
        // An open end leaves out previews of that version too: 2.0-rc is not in [1.0,2.0).
        return high.isEmpty() || (highIn ? compare(version, high) <= 0
                : compare(version, high) < 0 && !version.startsWith(high + "-"));
    }
}
