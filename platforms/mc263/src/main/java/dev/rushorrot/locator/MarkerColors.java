package dev.rushorrot.locator;

import dev.rushorrot.core.round.RoundSnapshot;
import java.util.UUID;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.ARGB;

/**
 * The colours of the locator bar during a round (issue #115 §2): gold is the floor totems' alone. Every player's marker,
 * dot or bowtie, is named a colour by the server instead of the client's own from the UUID, whose hue may be anything:
 * the participants in the order they entered play ({@link RoundSnapshot#joinOrder}) take {@link #PALETTE}'s colours in
 * turn, and anyone else (a participant past the palette, a player who is no participant) its own colour moved out of
 * gold's hues ({@link #fallback}). A colour stays with its participant for the round, through reconnects, changes of
 * identity and restarts, since the join order does.
 */
public final class MarkerColors {
    /** The floor totems' colour: vanilla's gold, the colour of their name and glow. No player's marker comes near it. */
    public static final int GOLD = TextColor.GOLD.getValue() & 0xFFFFFF;
    /** The hues kept for gold, in degrees, edges included: gold's own is 40°. */
    static final float GOLD_BAND_LOW = 5f, GOLD_BAND_HIGH = 75f;

    /**
     * Twelve colours clear of {@link #GOLD_BAND_LOW}–{@link #GOLD_BAND_HIGH}, in the order they are handed out: the first
     * few, all a small round uses, as far apart as they go. Red, cyan, green, violet, sky blue, magenta, lime, white,
     * blue, rose, sea green, indigo.
     */
    static final int[] PALETTE = {
            0xFF4040, 0x30E0F0, 0x30E040, 0xB040FF, 0x50A0FF, 0xFF40D0,
            0xA0FF40, 0xF0F0F0, 0x4060FF, 0xFF4080, 0x30F0B0, 0x7050FF,
    };

    private MarkerColors() {}

    /** {@code player}'s colour in {@code round}: its palette colour by join order, or its {@link #fallback}. */
    public static int of(RoundSnapshot round, UUID player) {
        int slot = round.joinOrder().indexOf(player);
        return slot >= 0 && slot < PALETTE.length ? PALETTE[slot] : fallback(player);
    }

    /** The colour a vanilla client gives {@code player}'s dot ({@link #vanilla}), its hue moved out of gold's ({@link #avoidGold}). */
    static int fallback(UUID player) { return avoidGold(vanilla(player)); }

    /**
     * The colour a vanilla client draws a player's dot in when the server names none, and the player has no team colour
     * ({@code LocatorBar}: {@code ARGB.setBrightness(ARGB.color(255, uuid.hashCode()), 0.9f)}). RGB without alpha.
     */
    static int vanilla(UUID player) { return ARGB.setBrightness(ARGB.color(255, player.hashCode()), 0.9f) & 0xFFFFFF; }

    /**
     * {@code rgb} with its hue moved out of gold's band: a hue strictly inside {@link #GOLD_BAND_LOW}–{@link #GOLD_BAND_HIGH}
     * goes to the nearer edge, keeping saturation and brightness; any other colour, and a grey (no hue), is returned as it
     * is. A hue exactly on an edge is outside.
     */
    static int avoidGold(int rgb) {
        rgb &= 0xFFFFFF;
        float[] hsv = hsv(rgb);
        float hue = hsv[0];
        if (Float.isNaN(hue) || !inBand(hue)) return rgb;
        boolean low = hue - GOLD_BAND_LOW <= GOLD_BAND_HIGH - hue;
        // Eight-bit channels round the hue a little; step outward until the result itself is clear of the band.
        for (float extra = 0; ; extra += .5f) {
            int moved = rgb(low ? GOLD_BAND_LOW - extra : GOLD_BAND_HIGH + extra, hsv[1], hsv[2]);
            float movedHue = hue(moved);
            if (Float.isNaN(movedHue) || !inBand(movedHue) || extra >= 30) return moved;
        }
    }

    /** Whether {@code hue} is gold's: strictly inside the band, with a hair of slack for float rounding. */
    static boolean inBand(float hue) { return hue > GOLD_BAND_LOW + 1e-3f && hue < GOLD_BAND_HIGH - 1e-3f; }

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
