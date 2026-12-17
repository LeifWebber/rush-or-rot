package dev.rushorrot.notice;

import dev.rushorrot.core.round.CreeperTicket;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.monster.MonsterForm;
import dev.rushorrot.round.RoundSession;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Words a rejected {@link RoundSession.Reply} for players; its diagnostic message only reaches the log. */
public final class Replies {
    private static final Logger LOGGER = LoggerFactory.getLogger(Replies.class);
    public static final String REVIVAL_FIRST = "你有命运图腾，现在只能去祭坛复生";
    private Replies() {}

    // A role's star floor ({@link MonsterRole#minQuarryStars}) in words: the one source of these lines, which the
    // engine's refusals and the courtyard's own checks both show.

    /** e.g. 苦力怕只追三星以上; only for a role with a star floor. */
    public static String onlyHunts(MonsterRole role) {
        return MonsterForm.label(role) + "只追" + stars(role.minQuarryStars()) + "以上";
    }
    /** e.g. 苦力怕只追三星以上的人类: a hunt refused for the human's stars. */
    public static String lowStars(MonsterRole role) { return onlyHunts(role) + "的人类"; }
    /** e.g. 场上还没有三星以上的人类，苦力怕暂时无人可追: an unlock refused for want of any human worth it. */
    public static String noQuarry(MonsterRole role) {
        int floor = role.minQuarryStars();
        return "场上还没有" + (floor > 0 ? stars(floor) + "以上的" : "") + "人类，" + MonsterForm.label(role) + "暂时无人可追";
    }
    /** 一星 to 九星; a star count outside that has no such words. */
    public static String stars(int stars) {
        if (stars < 1 || stars > 9) throw new IllegalArgumentException("No star words for " + stars);
        return "一二三四五六七八九".charAt(stars - 1) + "星";
    }

    /** Every vault key of the kind waits in the locker ({@link dev.rushorrot.core.round.Refusal#KEYS_STORED}). */
    public static final String KEYS_STORED = "钥匙在寄存柜里，先取出来";

    /** @param rejected wording for a plain rule rejection in the caller's context */
    public static String text(RoundSession.Reply reply, String rejected) {
        return text(reply, rejected, "怪物币不够");
    }

    private static String text(RoundSession.Reply reply, String rejected, String notEnoughCoins) {
        if (reply.success()) throw new IllegalArgumentException("Only a rejection has player wording");
        LOGGER.debug("Player request rejected ({}): {}", reply.refusal(), reply.message());
        return switch (reply.refusal()) {
            case BUSY -> "服务器正忙，稍后再试";
            case NOT_READY -> "挑战世界还在准备中";
            case RESTART_WAIT -> "正在等待重启前已准备的玩家回来";
            case FROZEN -> "本轮即将结束";
            case SUSPENDED -> "比赛已暂停 · 等待管理员处理";
            case LEFT_ASSEMBLY -> "你离开了集结区，准备已取消";
            case REVIVAL_FIRST -> REVIVAL_FIRST;
            case NOT_ENOUGH_COINS -> notEnoughCoins;
            case NOT_ENOUGH_EMERALDS -> Notices.EMERALDS + "不够";
            case NO_ARROWS -> "备箭用完了";
            case HUNT_LOCKED -> "你刚在追猎这名人类时倒下，暂时不能再追他";
            case HUNT_FULL -> "追猎这名人类的怪物已满";
            case KEYS_STORED -> KEYS_STORED;
            case PAUSED -> "比赛已暂停，暂时不能出击";
            // The spending still missing is on the trade's own description; the engine's message only reaches the log.
            case TOTEM_SPEND_SHORT -> "在女巫那里的消费还不够，换不了命运图腾";
            case TOTEM_OUT_OF_STOCK -> "女巫这命运图腾暂时没货";
            case NOTHING_TO_CLAIM -> "已经领过了";
            case CREEPER_LOCKED -> "苦力怕的出击资格已用掉 · 回展位付费解锁";
            case CREEPER_NO_QUARRY -> noQuarry(CreeperTicket.ROLE);
            case CREEPER_LOW_STARS -> lowStars(CreeperTicket.ROLE);
            case REJECTED -> rejected;
        };
    }

    public static void refuse(ServerPlayer player, RoundSession.Reply reply, String rejected) {
        Notices.refuse(player, text(reply, rejected));
    }

    public static void refuse(ServerPlayer player, RoundSession.Reply reply, String rejected, String notEnoughCoins) {
        Notices.refuse(player, text(reply, rejected, notEnoughCoins));
    }
}
