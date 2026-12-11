package dev.rushorrot.core.lobby;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a booth plaque floats and how wide it wraps: the text display over a figure on a hunt booth, an archive stand
 * or a podium, in place of a vanilla name tag (which never wraps and shows through walls and other figures).
 *
 * <p>A plaque has two layers. Its headline (a name, the stars, why a target cannot be hunted) is read from afar; its
 * details (whereabouts, a monster's view of the hunt, a record) appear only within {@link #NEAR} blocks. The headline
 * never moves as a viewer walks up: the room for the details is kept free under it ({@code reserve} lines), and the
 * details fill it downwards. Details beyond that room push the headline up instead of falling onto the figure's head.
 *
 * <p>A vanilla text display draws a line {@link #LINE} high, {@link #PIXEL} blocks a font pixel, and stands on its
 * entity's position: the last line's foot is there and the text grows upwards.
 *
 * <p>The server lays the lines out itself ({@link #pack}). A vanilla client wraps a long line only at an ASCII space, or
 * mid-character where there is none, so it would split {@code 已守擂 4 轮} at its spaces and a long name or a Chinese
 * phrase anywhere. A plaque is therefore made of phrases that never break, packed by their {@link #width}, and the
 * client is told never to wrap ({@link #UNWRAPPED}).
 */
public final class PlaqueLayout {
    /** One font pixel, in blocks. */
    public static final double PIXEL = 0.025;
    /** One line of text: nine pixels and one of spacing. */
    public static final double LINE = 10 * PIXEL;
    /** The foot of a plaque over a standing figure, above the figure's feet: just clear of its head. */
    public static final double OVER_HEAD = 2.1;
    /** Details show once a viewer comes this close to a plaque... */
    public static final double NEAR = 12;
    /** ...and go again only beyond this, so a viewer standing at the edge does not make them flicker. */
    public static final double FAR = 13;
    /** A plaque with no neighbour wraps as wide as a vanilla text display does by default. */
    public static final int WIDEST = 200;
    /** Never narrower than this many pixels, about six Chinese characters, however close the neighbours. */
    public static final int NARROWEST = 60;
    /** Left free between two neighbouring plaques. */
    static final double GAP = 0.25;
    /** The line width a plaque's text display is given: wider than any plaque, so the client never wraps a line. */
    public static final int UNWRAPPED = 4096;
    /** A full-width character's advance in the 26.3 client (unifont), and the advance assumed for anything unmeasured. */
    static final int WIDE = 9;

    private PlaqueLayout() {}

    /**
     * The line width, in font pixels, for a plaque whose nearest neighbour on its level stands {@code spacing} blocks
     * away: two neighbours each take half the room between them, less a gap.
     */
    public static int lineWidth(double spacing) {
        if (!Double.isFinite(spacing)) return WIDEST;
        int pixels = (int) Math.floor((spacing - GAP) / PIXEL);
        return Math.clamp(pixels, NARROWEST, WIDEST);
    }

    /**
     * How wide {@code text} draws in the default font, in font pixels, unstyled. ASCII is measured from the 26.3
     * client's glyphs; every other character counts as wide as a Chinese one, so an estimate errs wide.
     */
    public static int width(String text) {
        return text.codePoints().map(PlaqueLayout::advance).sum();
    }

    private static int advance(int c) {
        if (c == ' ') return 4;
        if (c == '·') return 2;
        if (c == '★' || c == '☆') return 8;
        if (c < 0x21 || c > 0x7e) return WIDE;
        if ("!',.:;i|".indexOf(c) >= 0) return 2;
        if ("`l".indexOf(c) >= 0) return 3;
        if ("\"()*I[]t{}".indexOf(c) >= 0) return 4;
        if ("<>fk".indexOf(c) >= 0) return 5;
        if ("@~".indexOf(c) >= 0) return 7;
        return 6;
    }

    /**
     * Lays one logical line's {@code phrases} out on lines at most {@code room} pixels wide: in order, joined by
     * {@code separator} while they fit, a new line where the next would not. A phrase is never split; one wider than the
     * room has a line of its own. Returns how many phrases each line holds.
     */
    public static List<Integer> pack(List<String> phrases, String separator, int room) {
        if (phrases.isEmpty()) throw new IllegalArgumentException("A line has a phrase");
        var counts = new ArrayList<Integer>();
        int used = -1, count = 0, gap = width(separator);
        for (var phrase : phrases) {
            int w = width(phrase);
            if (count > 0 && used + gap + w > room) { counts.add(count); count = 0; used = -1; }
            used = count == 0 ? w : used + gap + w;
            count++;
        }
        counts.add(count);
        return List.copyOf(counts);
    }

    /** Whether the details show to a viewer {@code distance} blocks away, given whether they showed before. */
    public static boolean near(boolean before, double distance) {
        return distance <= (before ? FAR : NEAR);
    }

    /**
     * How far above its base a plaque's foot stands: the full reserved room while the details are hidden, less what
     * the shown details fill.
     */
    public static double lift(int reserve, int details, boolean near) {
        if (reserve < 0 || details < 0) throw new IllegalArgumentException("Negative line count");
        return LINE * (reserve - (near ? Math.min(details, reserve) : 0));
    }
}
