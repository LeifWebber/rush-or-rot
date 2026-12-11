package dev.rushorrot.core.book;

import java.util.Objects;

/**
 * Plain text only. Never parse player input as JSON, selectors, legacy styles, or commands.
 *
 * <p>Widths are pixel estimates of the vanilla default font, rounded up so a row that fits here never wraps in the
 * client. Calibration (Minecraft 26.3): the book's text area is {@code BookViewScreen.TEXT_WIDTH} 114 pixels wide; ASCII
 * advances are those of {@code textures/font/ascii.png} (glyph width plus one, the space 4 from
 * {@code font/include/space.json}); a CJK character is a 16-pixel unifont glyph drawn at half size plus one, 9; the
 * widest glyph in the bitmap fonts is 10, which every other character is assumed to be; an inline player head is
 * {@code PlayerGlyphProvider}'s 8 plus a pixel of margin; bold adds one per character. A row keeps to
 * {@link #LINE_WIDTH}, twelve CJK characters, leaving six pixels of slack.
 */
public final class SafeBookText {
    /** Widest row a composed page uses, in pixels: twelve CJK characters. */
    public static final int LINE_WIDTH = 108;
    /** An inline player head, in pixels. */
    public static final int HEAD_WIDTH = 9;
    private static final int CJK_WIDTH = 9;
    private static final int OTHER_WIDTH = 10;
    /** Advances of printable ASCII from {@code ' '} (32) to {@code '~'} (126). */
    private static final int[] ASCII = new int[95];
    static {
        java.util.Arrays.fill(ASCII, 6);
        set(4, " It[]{}()*\"");
        set(2, "!',.:;|i");
        set(3, "`l");
        set(5, "<>fk");
        set(7, "@~");
    }
    private static void set(int width, String characters) { for (char c : characters.toCharArray()) ASCII[c - 32] = width; }

    private SafeBookText() { }

    public static String literal(String input, int maxCodePoints) {
        Objects.requireNonNull(input, "input");
        if (maxCodePoints < 1 || maxCodePoints > 4_096) throw new IllegalArgumentException("Invalid text bound");
        var out = new StringBuilder();
        int accepted = 0;
        int index = 0;
        // Only inspect a bounded prefix even if a caller supplies an untrusted enormous string.
        for (; index < input.length() && accepted < maxCodePoints; ) {
            int point = input.codePointAt(index);
            index += Character.charCount(point);
            if (unsafe(point)) {
                out.append(' ');
            } else {
                out.appendCodePoint(point);
            }
            accepted++;
        }
        if (index < input.length()) out.append('…');
        String value = out.toString().strip();
        return value.isEmpty() ? "未知" : value;
    }

    /** True when {@code text} is what {@link #literal} could return: no formatting code, control or lone surrogate. */
    public static boolean isLiteral(String text) {
        for (int index = 0; index < text.length(); ) {
            int point = text.codePointAt(index);
            index += Character.charCount(point);
            if (unsafe(point)) return false;
        }
        return true;
    }

    /** Estimated width of {@code text} on a book page, in pixels. */
    public static int width(String text, boolean bold) {
        int total = 0;
        for (int index = 0; index < text.length(); ) {
            int point = text.codePointAt(index);
            index += Character.charCount(point);
            total += width(point) + (bold ? 1 : 0);
        }
        return total;
    }

    /** {@code text} cut with an ellipsis so it is at most {@code maxWidth} pixels wide; itself when it fits. */
    public static String fit(String text, int maxWidth, boolean bold) {
        if (width(text, bold) <= maxWidth) return text;
        int budget = maxWidth - width("…", bold);
        var out = new StringBuilder();
        int used = 0;
        for (int index = 0; index < text.length(); ) {
            int point = text.codePointAt(index);
            int next = width(point) + (bold ? 1 : 0);
            if (used + next > budget) break;
            out.appendCodePoint(point);
            used += next;
            index += Character.charCount(point);
        }
        return out.toString().stripTrailing() + "…";
    }

    private static int width(int point) {
        if (point >= 32 && point <= 126) return ASCII[point - 32];
        if (point == '·') return 2;
        if (point == '…') return 8;
        return Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN || point >= 0x3000 && point <= 0x30FF
                || point >= 0xFF01 && point <= 0xFF60 || point >= 0xAC00 && point <= 0xD7A3 ? CJK_WIDTH : OTHER_WIDTH;
    }

    private static boolean unsafe(int point) {
        int type = Character.getType(point);
        return point == '§' || Character.isISOControl(point) || type == Character.FORMAT
                || type == Character.SURROGATE || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
}
