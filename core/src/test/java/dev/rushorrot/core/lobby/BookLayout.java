package dev.rushorrot.core.lobby;

/** How many lines a vanilla written-book page takes, for tests of book texts (rule book, workshop manual). */
public final class BookLayout {
    /** What one vanilla book page shows; a written book never scrolls. */
    public static final int PAGE_LINES = 14;
    private BookLayout() {}

    /**
     * An approximation of the vanilla book layout: CJK glyphs and full-width punctuation advance 9 pixels, ASCII
     * uses the default font's advances, and an overflowing line breaks after its last space when it has one.
     * Key placeholders are measured as a typical key name.
     */
    public static int wrappedLines(String page) {
        int lines = 0;
        for (var paragraph : page.replaceAll("\\{key:[^}]*}", "Shift").split("\n", -1)) {
            lines++;
            int width = 0, sinceSpace = -1;
            for (int i = 0; i < paragraph.length(); i++) {
                char c = paragraph.charAt(i);
                int advance = advance(c);
                if (width + advance > 114) {
                    lines++;
                    width = sinceSpace >= 0 ? sinceSpace : 0;
                    sinceSpace = -1;
                }
                width += advance;
                if (c == ' ') sinceSpace = 0;
                else if (sinceSpace >= 0) sinceSpace += advance;
            }
        }
        return lines;
    }

    private static int advance(char c) {
        if (c >= 128) return 9;
        return switch (c) {
            case 'i', '!', '.', ',', ':', ';', '|', '\'' -> 2;
            case 'l', '`' -> 3;
            case ' ', 't', 'I', '[', ']', '(', ')', '{', '}', '*', '"' -> 4;
            case 'f', 'k', '<', '>' -> 5;
            default -> 6;
        };
    }
}
