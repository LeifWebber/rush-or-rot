package dev.rushorrot.dialog;

import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * How wide the vanilla client draws a text, worked out on the server so a dialog can size a text box to its words.
 *
 * <p>The client draws a dialog item body's description in a box exactly the description's {@code width} wide, its words
 * centred in it, and the box right of the item. A short caption in a wide box therefore stands far off its item; {@link
 * #beside} sizes the box to the widest line instead, so the words sit next to the item.
 *
 * <p>The widths are the default font's (assets {@code font/include/default.json}): ASCII from {@code ascii.png}'s glyph
 * table, the space 4, an inline sprite (an item or a head) 8, and any other character at most 9, the widest a unifont
 * glyph (CJK, full-width punctuation) advances. Bold adds 1 a glyph. Every figure is the most the glyph can take, since an
 * estimate that falls short wraps the line, while one a pixel or two over only widens the box by as much.
 */
public final class DialogText {
    /** The padding the client's text widget keeps on each side of its words. */
    private static final int PADDING = 4;
    private static final int SPACE = 4, SPRITE = 8, WIDEST = 9;
    /** Advances of the printable ASCII glyphs in {@code ascii.png}, from {@code '!'}; any other is 6. */
    private static final String NARROW_2 = "!',.:;i|", NARROW_3 = "`l", NARROW_4 = "\"()*I[]t{}", NARROW_5 = "<>fk", WIDE_7 = "@~";

    private DialogText() {}

    /** The description beside a dialog's item: {@code text} in a box just wide enough for it, up to {@code maxWidth}. */
    public static PlainMessage beside(Component text, int maxWidth) {
        return new PlainMessage(text, Math.min(maxWidth, width(text) + 2 * PADDING));
    }

    /** The width the client draws the widest line of {@code text} at, never less than it actually takes. */
    public static int width(Component text) {
        var widest = new int[2]; // [widest finished line, current line]
        text.visit((style, string) -> {
            boolean sprite = style.getFont() instanceof FontDescription.AtlasSprite || style.getFont() instanceof FontDescription.PlayerSprite;
            int bold = style.isBold() ? 1 : 0;
            string.codePoints().forEach(codePoint -> {
                if (codePoint == '\n') {
                    widest[0] = Math.max(widest[0], widest[1]);
                    widest[1] = 0;
                } else {
                    widest[1] += (sprite ? SPRITE : advance(codePoint)) + bold;
                }
            });
            return Optional.empty();
        }, Style.EMPTY);
        return Math.max(widest[0], widest[1]);
    }

    private static int advance(int codePoint) {
        if (codePoint == ' ') return SPACE;
        if (codePoint < '!' || codePoint > '~') return WIDEST;
        char glyph = (char) codePoint;
        if (NARROW_2.indexOf(glyph) >= 0) return 2;
        if (NARROW_3.indexOf(glyph) >= 0) return 3;
        if (NARROW_4.indexOf(glyph) >= 0) return 4;
        if (NARROW_5.indexOf(glyph) >= 0) return 5;
        if (WIDE_7.indexOf(glyph) >= 0) return 7;
        return 6;
    }
}
