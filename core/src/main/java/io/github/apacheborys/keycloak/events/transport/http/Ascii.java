package io.github.apacheborys.keycloak.events.transport.http;

/** Case folding for ASCII protocol tokens (schemes, host names, header names) only. */
final class Ascii {

    private Ascii() {}

    /** Maps {@code A-Z} to {@code a-z} and leaves every other character as it is. */
    static String lower(String value) {
        char[] chars = value.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] >= 'A' && chars[i] <= 'Z') {
                chars[i] = (char) (chars[i] + ('a' - 'A'));
            }
        }
        return new String(chars);
    }

    /** Whether every character is printable ASCII. */
    static boolean printable(String value) {
        return value.chars().allMatch(c -> c > 0x20 && c < 0x7f);
    }
}
