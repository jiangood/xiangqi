package com.happy.xiangqi.core;

/**
 * Version-tag comparison for the update check.
 *
 * <p>Release tags look like {@code v1.0.35}; {@code versionName} looks like {@code 1.0.35}. Only
 * the leading numeric prefix is compared, so a tag such as {@code 1.0.36-beta} still orders after
 * {@code 1.0.35} and is not mistaken for {@code 1.0.36.1}. Missing trailing parts count as zero,
 * which makes {@code 1.0} and {@code 1.0.0} the same version.
 *
 * <p>Pure Java on purpose: the JVM unit test pins the ordering without an Android runtime.
 */
public final class AppVersion {

    private AppVersion() {
    }

    /** Drop a leading {@code v}/{@code V} and surrounding whitespace. Null becomes empty. */
    public static String normalize(String tag) {
        if (tag == null) {
            return "";
        }
        String v = tag.trim();
        if (!v.isEmpty() && (v.charAt(0) == 'v' || v.charAt(0) == 'V')) {
            v = v.substring(1).trim();
        }
        return v;
    }

    /**
     * True when {@code latest} is a later release than {@code current}.
     *
     * <p>An unparsable {@code latest} never counts as newer, so a malformed release tag cannot
     * make the app nag.
     */
    public static boolean isNewer(String latest, String current) {
        int[] newer = segments(latest);
        int[] older = segments(current);
        if (newer.length == 0) {
            return false;
        }
        int count = Math.max(newer.length, older.length);
        for (int i = 0; i < count; i++) {
            int a = i < newer.length ? newer[i] : 0;
            int b = i < older.length ? older[i] : 0;
            if (a != b) {
                return a > b;
            }
        }
        return false;
    }

    /** Numeric prefix split on dots; {@code 1.0.35-beta.1} contributes {@code [1, 0, 35]}. */
    private static int[] segments(String version) {
        String v = normalize(version);
        int end = 0;
        while (end < v.length()
                && (Character.isDigit(v.charAt(end)) || v.charAt(end) == '.')) {
            end++;
        }
        v = v.substring(0, end);
        if (v.isEmpty() || v.equals(".")) {
            return new int[0];
        }
        String[] parts = v.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                out[i] = 0;
                continue;
            }
            // Cap the digits so a bogus tag cannot overflow parseInt.
            String digits = part.substring(0, Math.min(part.length(), 9));
            out[i] = Integer.parseInt(digits);
        }
        return out;
    }
}
