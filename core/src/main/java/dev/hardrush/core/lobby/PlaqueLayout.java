package dev.hardrush.core.lobby;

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
