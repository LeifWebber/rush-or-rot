package dev.rushorrot.core.round;

import java.util.List;

/**
 * What a player is told a 命运图腾 does, in one place: the mouse-over of every "命运图腾" in chat and the first lines of
 * a human's totem description (docs/plan/命运图腾与下界要塞.md 4). The lines are ordered by where the player is when
 * they need them, so the sentence for holding the totem is not the first.
 */
public final class TotemText {
    public static final String NAME = "命运图腾";
    public static final String CARRY = "随身携带 · 抢夺与幸运，每枚一级，最高 III";
    public static final String BOUNTY = "身上有图腾时，悬赏威胁值上升";
    /** The line that tells how to use the totem in hand; the held-item hint shows this one. */
    public static final String HELD = "拿在手上 · 抵挡一次致命伤，消耗一枚";
    public static final String NETHER = "下界手持 · 定位仍有烈焰人刷怪笼的下界要塞";
    public static final String ALTAR = "营地祭坛 · 消耗一枚，重新成为人类";
    public static final List<String> TIPS = List.of(CARRY, BOUNTY, HELD, NETHER, ALTAR);

    private TotemText() {}
}
