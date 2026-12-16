package dev.rushorrot.locator;

import dev.rushorrot.core.round.RoundSnapshot;
import java.util.UUID;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.ARGB;

/**
 * The colours of the locator bar during a round (issue #115 §2): three hue bands are reserved for markers that are not
 * players, gold for the floor totems ({@link TotemWaypoints}), the End's purple for the revealed End portals
 * ({@code docs/plan/末地传送门公布.md}) and a deep red for the nether fortresses ({@link FortressWaypoints},
 * {@code docs/plan/命运图腾与下界要塞.md} §3). Every player's marker, dot or bowtie, is named a colour by the server instead
 * of the client's own from the UUID, whose hue may be anything: the participants in the order they entered play
 * ({@link RoundSnapshot#joinOrder}) take {@link #PALETTE}'s colours in turn, and anyone else (a participant past the
 * palette, a player who is no participant) its own colour moved out of every band ({@link #fallback}). A colour stays
 * with its participant for the round, through reconnects, changes of identity and restarts, since the join order does.
 */
public final class MarkerColors {
    /** A band of hues kept from players' markers, in degrees, edges included (an edge itself is outside). */
    record Band(float low, float high) {
        /**
         * Whether {@code hue} is this band's: strictly inside it, with a hair of slack for float rounding. A band whose
         * {@code high} passes 360° wraps on through 0°.
         */
        boolean contains(float hue) {
            return inside(hue) || inside(hue + 360f);
        }

        private boolean inside(float hue) { return hue > low + 1e-3f && hue < high - 1e-3f; }

        /**
         * {@code rgb} with its hue moved out of this band: a hue strictly inside goes to the nearer edge, keeping
         * saturation and brightness; any other colour, and a grey (no hue), is returned as it is.
         */
        int avoid(int rgb) {
            rgb &= 0xFFFFFF;
            float[] hsv = hsv(rgb);
            float hue = hsv[0];
            if (Float.isNaN(hue) || !contains(hue)) return rgb;
            if (!inside(hue)) hue += 360f; // Past 0° in a band that wraps.
            boolean nearLow = hue - low <= high - hue;
            // Eight-bit channels round the hue a little; step outward until the result itself is clear of the band.
            for (float extra = 0; ; extra += .5f) {
                int moved = rgb(nearLow ? low - extra : high + extra, hsv[1], hsv[2]);
                float movedHue = hue(moved);
                if (Float.isNaN(movedHue) || !contains(movedHue) || extra >= 30) return moved;
            }
        }
    }

    /** The floor totems' colour: vanilla's gold, the colour of their name and glow. No player's marker comes near it. */
    public static final int GOLD = TextColor.GOLD.getValue() & 0xFFFFFF;
    /** The hues kept for gold: gold's own is 40°. */
    static final Band GOLD_BAND = new Band(5f, 75f);
    /**
     * The revealed End portals' colour, and of the words "末地传送门" where the action bar tells of them: the End's purple
     * (275°). No player's marker comes near it.
     */
    public static final int END_PURPLE = 0xB040FF;
    /** The hues kept for the End's purple: violet, purple and magenta, clear of blue (230°) and rose (340°). */
    static final Band END_BAND = new Band(250f, 330f);
    /**
     * The revealed nether fortresses' colour (357°): the deep red of nether bricks, brightened, since their own dark red
     * hardly shows on the locator bar's dark background. A human holding a 命运图腾 is a bowtie in their player colour too,
     * so the shape alone cannot tell the two apart. No player's marker comes near it.
     */
    public static final int FORTRESS_RED = 0xB3262E;
    /**
     * The hues kept for the fortresses' deep red: rose, red and red-orange. It overlaps the End's band below and gold's
     * above, so the hues kept run unbroken from 250° through 0° to 75° and no edge between two bands lets a red through.
     */
    static final Band FORTRESS_BAND = new Band(320f, 370f);
    private static final Band[] BANDS = {GOLD_BAND, END_BAND, FORTRESS_BAND};

    /**
     * Nine colours clear of every band, in the order they are handed out: the first few, all a small round uses, as far
     * apart as they go. Cyan, green, white, blue, lime, grey, sky blue, sea green, pale lime.
     */
    static final int[] PALETTE = {
            0x30E0F0, 0x30E040, 0xF0F0F0, 0x4060FF, 0xA0FF40, 0x909090, 0x50A0FF, 0x30F0B0, 0xCAE68A,
    };

    private MarkerColors() {}

    /** {@code player}'s colour in {@code round}: its palette colour by join order, or its {@link #fallback}. */
    public static int of(RoundSnapshot round, UUID player) {
        int slot = round.joinOrder().indexOf(player);
        return slot >= 0 && slot < PALETTE.length ? PALETTE[slot] : fallback(player);
    }

    /**
     * The colour a vanilla client gives {@code player}'s dot ({@link #vanilla}), its hue moved out of every band
     * ({@link #avoid}).
     */
    static int fallback(UUID player) { return avoid(vanilla(player)); }

    /** Whether {@code hue} lies in any band kept from players. */
    static boolean reserved(float hue) {
        for (var band : BANDS) if (band.contains(hue)) return true;
        return false;
    }

    /**
     * {@code rgb} with its hue moved to the nearest hue outside every band, keeping saturation and brightness; any other
     * colour, and a grey, is returned as it is. The bands touch, so moving out of one may not be moving out of all: the
     * search goes on past a neighbour's edge.
     */
    static int avoid(int rgb) {
        rgb &= 0xFFFFFF;
        float[] hsv = hsv(rgb);
        if (Float.isNaN(hsv[0]) || !reserved(hsv[0])) return rgb;
        for (float step = .5f; step <= 180; step += .5f) {
            for (float hue : new float[] {hsv[0] - step, hsv[0] + step}) {
                int moved = rgb(hue, hsv[1], hsv[2]);
                float movedHue = hue(moved);
                if (Float.isNaN(movedHue) || !reserved(movedHue)) return moved;
            }
        }
        return rgb;
    }

    /**
     * The colour a vanilla client draws a player's dot in when the server names none, and the player has no team colour
     * ({@code LocatorBar}: {@code ARGB.setBrightness(ARGB.color(255, uuid.hashCode()), 0.9f)}). RGB without alpha.
     */
    static int vanilla(UUID player) { return ARGB.setBrightness(ARGB.color(255, player.hashCode()), 0.9f) & 0xFFFFFF; }

    /** Hue in degrees [0, 360); NaN for a grey. */
    static float hue(int rgb) { return hsv(rgb)[0]; }

    private static float[] hsv(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        float saturation = max == 0 ? 0 : delta / max, value = max / 255f;
        if (delta == 0) return new float[] {Float.NaN, saturation, value};
        float hue;
        if (max == r) hue = (g - b) / delta;
        else if (max == g) hue = 2 + (b - r) / delta;
        else hue = 4 + (r - g) / delta;
        hue *= 60f;
        if (hue < 0) hue += 360f;
        return new float[] {hue, saturation, value};
    }

    private static int rgb(float hue, float saturation, float value) {
        float h = ((hue % 360f) + 360f) % 360f / 60f;
        int sector = (int) Math.floor(h) % 6;
        float f = h - (float) Math.floor(h);
        float p = value * (1 - saturation), q = value * (1 - saturation * f), t = value * (1 - saturation * (1 - f));
        float r, g, b;
        switch (sector) {
            case 0 -> { r = value; g = t; b = p; }
            case 1 -> { r = q; g = value; b = p; }
            case 2 -> { r = p; g = value; b = t; }
            case 3 -> { r = p; g = q; b = value; }
            case 4 -> { r = t; g = p; b = value; }
            default -> { r = value; g = p; b = q; }
        }
        return Math.round(r * 255) << 16 | Math.round(g * 255) << 8 | Math.round(b * 255);
    }
}
