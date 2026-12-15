package dev.rushorrot.core.lobby;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.Participant;
import java.util.Objects;
import java.util.Optional;

/**
 * What a monster is reminded of the moment its rite starts at the revival altar (docs/plan/复生补给解锁与商人对话.md 7),
 * once, on the action bar; the rite runs on regardless. At most one line, the first of these that holds: something still
 * owed at a merchant, every time; then, while this life has bought no revival supply yet, money enough for one.
 *
 * @param kind what it is about: whose voice it is, and so where the platform may let the call come from
 * @param text the line, in the platform's notice markup
 */
public record AltarReminder(Kind kind, String text) {
    public enum Kind {
        /** The witch's rebate is still owed. */
        WITCH_OWES,
        /** The wandering trader's emeralds for a death are still owed. */
        TRADER_OWES,
        /** Both are. */
        BOTH_OWE,
        /** The emeralds held buy a revival supply: the wandering trader calls. */
        SUPPLY_AFFORDED,
        /** Only with the coins exchanged at the witch would they. */
        SUPPLY_AFTER_EXCHANGE
    }

    public AltarReminder { Objects.requireNonNull(kind); Objects.requireNonNull(text); }

    /**
     * The reminder for {@code monster} as it stands on the altar, if any. {@code away}: how the player leaves the altar it
     * occupies ("走下祭坛", "下床", "起身"), which the wandering trader's call names. Money enough means a revival supply
     * unlocked by the player's deeds and not sold out costs no more than the emeralds held, or than those and the coins
     * exchanged at {@link Emeralds#COINS_PER_EMERALD} each.
     */
    public static Optional<AltarReminder> of(RulesConfig rules, Participant monster, String away) {
        Objects.requireNonNull(rules); Objects.requireNonNull(monster); Objects.requireNonNull(away);
        var wallet = monster.wallet();
        boolean witch = wallet.dues().rebate() > 0;
        boolean trader = wallet.dues().starterEmeralds() > 0;
        // to ai: 修改这一块需要明确取得用户的同意
        if (witch && trader) return Optional.of(new AltarReminder(Kind.BOTH_OWE, "系统：女巫和流浪商人那里似乎都有东西要给你，去看看？"));
        if (witch) return Optional.of(new AltarReminder(Kind.WITCH_OWES, "系统：女巫那里似乎有东西要给你，去看看？"));
        if (trader) return Optional.of(new AltarReminder(Kind.TRADER_OWES, "系统：流浪商人那里似乎有东西要给你，去看看？"));
        if (wallet.revivalSupplied()) return Optional.empty();
        int cheapest = Integer.MAX_VALUE;
        for (var offer : Emeralds.REVIVAL_SHELF) {
            if (offer.unlocked(monster.deeds()) && !wallet.soldOut(rules, offer)) cheapest = Math.min(cheapest, wallet.nextPrice(rules, offer));
        }
        if (cheapest <= wallet.emeralds()) {
            return Optional.of(new AltarReminder(Kind.SUPPLY_AFFORDED, "流浪商人：剩下的 " + key(wallet.emeralds()) + " 颗" + EMERALDS
                    + "，复生后可就带不走了～ " + away + "来我这买点补给？"));
        }
        if (cheapest <= (long) wallet.emeralds() + wallet.coins() / Emeralds.COINS_PER_EMERALD) {
            return Optional.of(new AltarReminder(Kind.SUPPLY_AFTER_EXCHANGE, "系统：身上的怪物币还能找女巫换成绿宝石买补给，去看看？"));
        }
        return Optional.empty();
    }

    /** The platform's markup for the camp's emeralds ({@code Notices.EMERALDS}), as the trader's call always wore it. */
    private static final String EMERALDS = "<<绿宝石>>";

    private static String key(int number) { return "**" + number + "**"; }
}
