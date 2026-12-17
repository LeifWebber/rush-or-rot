package dev.rushorrot.core.round;

/**
 * What a human holding a 命运图腾 in the round's nether reads on the action bar (docs/plan/命运图腾与下界要塞.md 3 定位栏与
 * 动作栏, 4 物品说明和个人提示): the standing line about the fortress the locator bar's deep red bowtie points at, and the
 * one-shot lines when that changes for a reason the player did not cause. Markup; every "命运图腾" turns gold at the outlet.
 */
public final class TotemFortressText {
    /** The search has not settled yet; no bowtie meanwhile. */
    public static final String SEARCHING = "正在寻找下界要塞";
    /** Every candidate as far as the search looks is read and none has a blaze spawner left; no bowtie, and no fall back to a revealed one. */
    public static final String NONE = "下界找不到带烈焰人刷怪笼的要塞 · 收起图腾查看已公布的要塞";
    /** The fortress the bowtie pointed at lost its last blaze spawner; the bowtie moves on. */
    public static final String CAGES_GONE = "目标要塞的烈焰人刷怪笼已全部被摧毁";
    /** The last totem in hand was spent, and the bowtie went back to a revealed fortress. */
    public static final String SPENT = TotemText.NAME + "已用尽 · 定位栏改指已公布的下界要塞";
    /** Entering the nether with a totem, none of it in hand. */
    public static final String TAKE_UP = "拿起" + TotemText.NAME + " · 定位仍有烈焰人刷怪笼的下界要塞";
    /** Entering the nether with a totem in hand: what the bowtie now stands for; the coordinates follow. */
    public static final String HELD = "深红蝴蝶结指向最近仍有烈焰人刷怪笼的下界要塞";

    private TotemFortressText() {}

    /**
     * "下界要塞 **x y z** · 距离 **N** 格", with the height gap past {@link WaypointText#HEIGHT_GAP}: the fortress's
     * anchor at ({@code x}, {@code y}, {@code z}) seen from a viewer {@code dx}, {@code dz} away horizontally and
     * {@code dy} below it ({@link WaypointText#bearing}).
     */
    public static String bearing(int x, int y, int z, double dx, double dz, int dy) {
        return WaypointText.place("下界要塞", x, y, z) + WaypointText.bearing(dx, dz, dy);
    }
}
