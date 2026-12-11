package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The map pictures a lobby pack carries (issue 151): what the {@code filled_map}s framed in the draft showed when it
 * was published. A pack's tiles refer to a sheet by its index here, never by a server's map id: ids are the server's
 * own, and installing gives every sheet a new one.
 * <p>A sheet is a picture and nothing else. Banner and frame markers, player icons, whether the map tracked anyone and
 * the dimension it was drawn in stay behind; installed, every sheet is a locked map.
 */
public record PackMaps(List<Sheet> sheets) {
    /** A map's picture is always 128×128 pixels. */
    public static final int SIDE = 128, PIXELS = SIDE * SIDE;
    /** Vanilla's largest zoom level, {@code MapItemSavedData.MAX_SCALE}. */
    public static final int MAX_SCALE = 4;
    /** A 16×16 wall of maps. Each sheet is 16 KB in memory and uses up one of the server's map ids per install. */
    public static final int MAX_SHEETS = 256;

    /**
     * @param scale   zoom level, blocks per pixel as a power of two
     * @param centerX the block at the picture's middle; with {@code scale} it only tells a builder what the map shows
     * @param colors  one vanilla map colour per pixel, row by row; any byte is a colour or transparent to a client
     */
    public record Sheet(int scale, int centerX, int centerZ, byte[] colors) {
        public Sheet { colors = colors.clone(); }

        @Override public byte[] colors() { return colors.clone(); }

        // Records compare arrays by identity; packs are compared by content (round-trip tests, equal bytes).
        @Override public boolean equals(Object other) {
            return other instanceof Sheet s && scale == s.scale && centerX == s.centerX && centerZ == s.centerZ && Arrays.equals(colors, s.colors);
        }
        @Override public int hashCode() { return 31 * java.util.Objects.hash(scale, centerX, centerZ) + Arrays.hashCode(colors); }
        @Override public String toString() { return "Sheet[scale=" + scale + ", center=" + centerX + "," + centerZ + ", " + colors.length + " pixels]"; }
    }

    public PackMaps { sheets = List.copyOf(sheets); }

    /** Reasons to refuse these maps in a pack, in Chinese; empty when acceptable. */
    public List<String> problems() {
        var problems = new ArrayList<String>();
        if (sheets.isEmpty() || sheets.size() > MAX_SHEETS) {
            problems.add("地图数量不合法：" + sheets.size() + " 张，最多 " + MAX_SHEETS + " 张");
            return problems;
        }
        for (int i = 0; i < sheets.size(); i++) {
            var sheet = sheets.get(i);
            if (sheet.colors.length != PIXELS) problems.add("第 " + (i + 1) + " 张地图的画面不是 " + SIDE + "×" + SIDE);
            else if (sheet.scale < 0 || sheet.scale > MAX_SCALE) problems.add("第 " + (i + 1) + " 张地图的缩放等级不合法：" + sheet.scale);
            else if (Math.abs((long) sheet.centerX) > PackManifest.MAX_HORIZONTAL_COORDINATE || Math.abs((long) sheet.centerZ) > PackManifest.MAX_HORIZONTAL_COORDINATE)
                problems.add("第 " + (i + 1) + " 张地图的中心超出了世界范围");
            else continue;
            // One reason is enough to refuse the pack; a file of bad sheets must not grow a long message.
            break;
        }
        return List.copyOf(problems);
    }
}
