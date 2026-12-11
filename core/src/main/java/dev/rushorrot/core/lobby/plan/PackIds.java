package dev.rushorrot.core.lobby.plan;

import java.util.random.RandomGenerator;

/**
 * Pack ids for lobbies that have none yet (a blank or imported draft's first publish, or "publish as a new lobby"):
 * the name spelled in {@link PackManifest#ID}'s characters, then a short random suffix so two servers' first lobbies
 * of the same name do not share a file name.
 */
public final class PackIds {
    /** Lower-case hex digits after the name. */
    public static final int SUFFIX_LENGTH = 4;
    /** Used when nothing of the name survives (a Chinese name, say). */
    public static final String FALLBACK = "lobby";
    private static final int MAX_LENGTH = 32;

    private PackIds() {}

    /** {@code <slug of name>-<4 hex digits>}, at most 32 characters; always matches {@link PackManifest#ID}. */
    public static String fresh(String name, RandomGenerator random) {
        var id = slug(name, MAX_LENGTH - SUFFIX_LENGTH - 1) + "-" + String.format("%0" + SUFFIX_LENGTH + "x", random.nextInt(1 << (4 * SUFFIX_LENGTH)));
        if (!PackManifest.ID.matcher(id).matches()) throw new IllegalStateException("bad generated pack id: " + id);
        return id;
    }

    /**
     * {@code name} in lower case: ASCII letters and digits stay, every run of other ASCII characters (spaces, {@code _},
     * {@code -}, punctuation) becomes one {@code -}, anything else is dropped; no {@code -} at either end, at most
     * {@code maxLength} characters, {@link #FALLBACK} when empty.
     */
    public static String slug(String name, int maxLength) {
        var out = new StringBuilder();
        boolean separator = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x80) continue;
            if (c >= 'A' && c <= 'Z') c = (char) (c - 'A' + 'a');
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                if (separator && !out.isEmpty()) out.append('-');
                separator = false;
                out.append(c);
            } else separator = true;
        }
        if (out.length() > maxLength) out.setLength(maxLength);
        while (!out.isEmpty() && out.charAt(out.length() - 1) == '-') out.setLength(out.length() - 1);
        return out.isEmpty() ? FALLBACK : out.toString();
    }
}
