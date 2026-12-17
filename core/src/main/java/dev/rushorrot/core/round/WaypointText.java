package dev.rushorrot.core.round;

/**
 * How far a waypoint lies, as every held pointer says it on the action bar: the 遗落之地 and 要塞指针 compasses and
 * 命运图腾's nether fortress line (docs/plan/命运图腾与下界要塞.md 5 取点). The distance is horizontal, like a compass
 * needle and a locator bar bowtie, which cannot tell a deep cave or a cliff top from the spot; a height gap beyond
 * {@link #HEIGHT_GAP} says which way to go. Markup.
 */
public final class WaypointText {
    /** A height gap beyond this many blocks is spelled out. */
    public static final int HEIGHT_GAP = 8;

    private WaypointText() {}

    /** "{@code name} **x y z**": where a waypoint is. */
    public static String place(String name, int x, int y, int z) { return name + " **" + x + " " + y + " " + z + "**"; }

    /**
     * " · 距离 **N** 格", and " · 上方／下方 **M** 格" when the gap is wider than {@link #HEIGHT_GAP}: from a viewer
     * {@code dx}, {@code dz} blocks away horizontally (to the target block's centre) and {@code dy} blocks below it (the
     * target block's y minus the viewer's block y, so negative is below the viewer). The distance is rounded.
     */
    public static String bearing(double dx, double dz, int dy) {
        String text = " · 距离 **" + Math.round(Math.sqrt(dx * dx + dz * dz)) + "** 格";
        if (Math.abs(dy) > HEIGHT_GAP) text += " · " + (dy < 0 ? "下方 " : "上方 ") + "**" + Math.abs(dy) + "** 格";
        return text;
    }
}
