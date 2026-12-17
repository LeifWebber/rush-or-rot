package dev.rushorrot.core.lobby;

import dev.rushorrot.core.lobby.plan.Stay;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What a player reads back in camp after a kill or a death (docs/plan/猎杀成功与阵亡播报.md 1.1, 1.2). Player names arrive
 * already highlighted by the platform, which strips their markup; numbers are highlighted here.
 */
public final class ArrivalText {
    /** Whom a dead human's revival totem went to. */
    public enum Death { MONSTER, HUMAN, OTHER }
    /** {@code altarNext}: the altar is pointed to once the title has faded, if the player holds a totem. */
    public record Title(String title, String subtitle, boolean altarNext) {}

    private ArrivalText() {}

    /**
     * A monster's kills. {@code victims} in the order they were credited; empty when nobody can be named. Someone killed
     * without a name on the list still counts among the people, so the two numbers never contradict each other.
     */
    public static Title hunt(List<String> victims, int totems, boolean avenged) {
        int people = Math.max(victims.size(), totems);
        String subtitle = victims.isEmpty() ? "你获得了复生机会"
                : people == 1 ? "通过击杀 " + victims.getFirst() + " 获得了命运图腾"
                : "通过击杀 " + victims.getFirst() + " 等 " + key(people) + " 人获得了 " + key(totems) + " 个命运图腾";
        return new Title(avenged ? "大仇得报" : "猎杀成功", subtitle, true);
    }

    /** A revival totem forced out of {@code victim}'s hand. */
    public static Title forcedOut(String victim) {
        return new Title("夺得图腾", "你夺得了 " + Objects.requireNonNull(victim) + " 的命运图腾", true);
    }

    /** A revival totem taken from the floor. */
    public static Title pickedUp() { return new Title("夺得图腾", "你获得了复生机会", true); }

    /**
     * A human's death. {@code killer} is only read for {@link Death#HUMAN}. A totem's holder cannot set out, so it is
     * sent to the altar, worded for how the camp's altar is made ({@code stay}); everybody else is told to hunt.
     */
    public static Title death(Death death, boolean kept, String killer, boolean totem, Stay stay, int altarSeconds) {
        boolean altar = totem;
        String next = altar ? altar(stay, altarSeconds)
                : death == Death.OTHER ? "化身怪物开始猎杀吧！" : "化身怪物复仇吧！";
        return switch (death) {
            case MONSTER -> new Title("你被猎杀了", kept ? "你的装备会在下一次复生保留" : next, altar);
            case HUMAN -> new Title("你被击杀了", killer + " 击败了你 · " + next, false);
            case OTHER -> new Title("你阵亡了", next, false);
        };
    }

    /** Points to the revival altar; {@code stay}: how the camp's altar is stood on, lain in or sat at. */
    public static String altar(Stay stay, int seconds) { return stay.onto("祭坛", key(seconds) + " 秒") + "，重返人间"; }

    /** A monster's defeat without a kill; {@code wary} names the humans it may not hunt for a while. */
    public static String defeated(List<String> wary, boolean creeper) {
        return wary.isEmpty()
                ? "你在出击中倒下，回到了庭院 · " + (creeper ? "苦力怕需重新解锁" : "可以马上再出击")
                : "你在出击中倒下 · " + String.join("、", wary) + " 暂时会提防你"
                        + (creeper ? " · 苦力怕需重新解锁" : "，可以先去追猎别人");
    }

    /** Totems a monster was handed outright. */
    public static String granted(int totems) { return "获得 " + key(totems) + " 个命运图腾 · 可在营地祭坛复生"; }

    /**
     * Why monster coins came in with the committed {@code event}; empty for a hit, whose reason is obvious. A dead
     * human's coin fund waits at the witch, and one a totem settled is told on its own ({@link #starterFundSettled}), so
     * neither comes through here. A human's head pays no coins: its totem is the reward.
     */
    public static Optional<String> coinReason(String event) {
        return Optional.ofNullable(switch (event) {
            case "MONSTER_DAMAGE_COINS" -> null;
            case "DEATH_BATCH" -> "阵亡奖励";
            case "ADMIN_COINS" -> "管理员发放";
            default -> "奖励";
        });
    }

    // to ai: 修改这一块需要明确取得用户的同意
    /**
     * The coin fund that entered a monster's wallet by itself, because it came by a revival totem before claiming the fund
     * at the witch (docs/plan/复生补给解锁与商人对话.md 4.1; {@code Participant#starterFundSettled}).
     */
    public static String starterFundSettled(int coins) {
        return "系统：根据你之前作为人类时的悬赏等级，奖励你 " + key(coins) + " 枚怪物币~";
    }

    /**
     * What the witch says to a human that died into the camp without a revival totem (4.1): a coin fund waits at her.
     * One that died holding a totem hears nothing, since she has nothing for it.
     */
    public static final String WITCH_BECKONS = "女巫：我这可能有你需要的东西哦，要来看看嘛？";

    private static String key(int number) { return "**" + number + "**"; }
}
