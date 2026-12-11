package dev.rushorrot.core.lobby.workshop;

/**
 * What a player typed into the lobby info dialog, made safe to keep: without section signs and control characters, as
 * vanilla's {@code StringUtil.filterText} drops them from chat. A dialog's values are client data, so nothing is
 * taken as typed.
 */
public final class InfoText {
    private InfoText() {}

    /** One line: line breaks count as spaces, and the ends are stripped. */
    public static String line(String typed) { return filter(typed == null ? "" : typed, false).strip(); }

    /** Several lines: line breaks stay, each line loses its trailing spaces. The ends are left for the caller to strip. */
    public static String text(String typed) {
        var lines = filter(typed == null ? "" : typed.replace("\r\n", "\n"), true).split("\n", -1);
        for (int i = 0; i < lines.length; i++) lines[i] = lines[i].stripTrailing();
        return String.join("\n", lines);
    }

    private static String filter(String text, boolean lineBreaks) {
        var kept = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (c == '\n') kept.append(lineBreaks ? '\n' : ' ');
            else if (c != '§' && !Character.isISOControl(c)) kept.appendCodePoint(c);
        });
        return kept.toString();
    }

    public static int codePoints(String s) { return s.codePointCount(0, s.length()); }
}
