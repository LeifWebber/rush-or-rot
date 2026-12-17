package dev.rushorrot.core.round;

import java.util.List;

/**
 * What a player is told a 命运图腾 does, in one place: the mouse-over of every "命运图腾" in chat and a human's totem
 * description ({@link #TIPS}), and the lines a human reads on the action bar when the totem starts or keeps blessing
 * them. The {@link #TIPS} never name the totem, so the mouse-over built from them never nests another.
 */
public final class TotemText {
    public static final String NAME = "命运图腾";
    public static final String LUCK = "提供「幸运」效果，最高 III 层";
    public static final String LOOTING = "提供全局的「抢夺」加成，最高 III 层";
    public static final String NETHER = "在下界会感应要塞的位置";
    public static final String SAVE = "也能提供复生以及不死图腾的效力";
    public static final List<String> TIPS = List.of(LUCK, LOOTING, NETHER, SAVE);
    /**
     * Flashed while a human takes the totem into the main hand outside the nether; in the nether the fortress bearing
     * speaks for it instead.
     */
    public static final String HELD = NAME + "正在持续护佑你";
    /** A human just gained totems; {@link TotemClaims#gainHint} adds what it did to the bounty. */
    public static final String GAINED = NAME + "开始护佑你";

    private TotemText() {}
}
