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
 * <p>A plaque needs the room over the figure's head. Where a block there leaves less, the plaque first gives up the
 * empty lines it keeps for details, and stands at the figure's feet once even its text no longer fits ({@link #place}).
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
    /**
     * The room over a stand, from the figure's feet up, that leaves a headline and two lines of details over its head:
     * the third block up is free.
     */
    public static final double ROOMY = OVER_HEAD + 3 * LINE;
    /** The foot of a plaque moved to its figure's feet, above them. */
    public static final double AT_FEET = 0.1;
    /**
     * ...and this far in front of the figure, the way it faces: clear of its body, and never past the blocks the body
     * stands in, which are free, since a stand is on a block's centre, edge or corner.
     */
    public static final double IN_FRONT = 0.45;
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
     * Where a plaque stands and how many detail lines it keeps free under its headline.
     *
     * @param atFeet in front of the figure's feet rather than over its head
     */
    public record Placement(boolean atFeet, int reserve) {}

    /**
     * Where a plaque of {@code headline} and {@code details} lines goes when {@code room} blocks are free over its base
     * ({@link Double#POSITIVE_INFINITY}: open sky). With room for everything it stands over the head and keeps its
     * {@code reserve}. With less it keeps as much of the reserve as fits, never less than its details take, so the
     * headline still does not move as a viewer walks up. Without room for its own lines it stands at the figure's feet,
     * keeping just the room its details take.
     */
    public static Placement place(double room, int reserve, int headline, int details) {
        if (reserve < 0 || details < 0) throw new IllegalArgumentException("Negative line count");
        if (headline < 1) throw new IllegalArgumentException("A plaque has a headline");
        if (Double.isNaN(room)) throw new IllegalArgumentException("Unknown room");
        // A hair over, so a ceiling exactly a line away still holds that line.
        long fits = room == Double.POSITIVE_INFINITY ? Long.MAX_VALUE : (long) Math.floor(room / LINE + 1e-6);
        if (fits >= headline + Math.max(reserve, details)) return new Placement(false, reserve);
        if (fits >= headline + details) return new Placement(false, (int) fits - headline);
        return new Placement(true, details);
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
