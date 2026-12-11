package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The witch's totem trade (issue #110): a camp monster that has spent enough at her ({@link Participant#totemSpending}:
 * this round, across its monster lives, since it last bought one) buys one revival totem from her stock
 * ({@link RoundSnapshot#witchTotemStock}) for {@link #PRICE} coin, which starts that spending over, and then revives at
 * the altar as any totem holder does. The stock is what loose totems nobody took left behind
 * ({@link TotemExpiry}), so the trade moves a totem without creating one.
 */
public final class TotemTrade {
    /**
     * Net spending that opens the trade. A constant on purpose: the vanilla client draws the witch's trade window
     * experience bar against the villager thresholds 10/70/150/250 ({@link #villagerLevel}), so this must be the last of
     * them; a configurable value would let the bar and the rule disagree.
     */
    public static final int SPENT_THRESHOLD = 250;
    /** Coins the totem costs. */
    public static final int PRICE = 1;
    /** Net spending at which each vanilla villager level (1 to 5) begins. */
    private static final int[] LEVEL_SPENT = {0, 10, 70, 150, SPENT_THRESHOLD};

    private TotemTrade() {}

    /** The vanilla villager level (1 to 5) whose experience range holds {@code spent}, a {@link Participant#totemSpending}. */
    public static int villagerLevel(int spent) {
        if (spent < 0) throw new IllegalArgumentException("Net spending is never negative");
        int level = 1;
        while (level < LEVEL_SPENT.length && spent >= LEVEL_SPENT[level]) level++;
        return level;
    }

    /** Why the trade is not open to a player now. */
    public enum Obstacle {
        /** The round has no coin economy, or is not live (running, or a rescue still open). */
        CLOSED,
        /** The player is not a monster waiting in this round's camp. */
        NOT_IN_CAMP,
        /** The player already holds a revival totem: the altar comes first. */
        HOLDS_TOTEM,
        /** Not yet {@link #SPENT_THRESHOLD} net spent; see {@link Availability#spentShort}. */
        SPENT_SHORT,
        /** The witch has no totem in stock. */
        OUT_OF_STOCK,
        /** Fewer coins than {@link #PRICE}. */
        NOT_ENOUGH_COINS
    }

    /**
     * Whether a player could make the trade now.
     *
     * @param obstacles  everything standing in the way; empty when the trade is open
     * @param spentShort coins still to spend before {@link Obstacle#SPENT_SHORT} lifts; 0 once reached
     */
    public record Availability(Set<Obstacle> obstacles, int spentShort) {
        public Availability {
            obstacles = Collections.unmodifiableSet(obstacles.isEmpty() ? EnumSet.noneOf(Obstacle.class) : EnumSet.copyOf(obstacles));
            if (spentShort < 0 || (spentShort > 0) != obstacles.contains(Obstacle.SPENT_SHORT)) {
                throw new IllegalArgumentException("Spending shortfall and its obstacle disagree");
            }
        }

        public boolean available() { return obstacles.isEmpty(); }
    }

    /**
     * Whether the witch's stock can still put a totem in a monster's hands: something in {@code stock}, and a monster of
     * {@code players}, in camp or out on a sortie it can return from, that has spent {@link #SPENT_THRESHOLD} and holds
     * {@link #PRICE}. A round whose last human is gone keeps its rescue open on this as on a held totem; the trade itself
     * still asks {@link #availability} when that monster comes to buy.
     */
    public static boolean rescueInStock(RulesConfig rules, int stock, Collection<Participant> players) {
        Objects.requireNonNull(rules); Objects.requireNonNull(players);
        return MonsterCoins.enabled(rules) && stock > 0 && players.stream().anyMatch(p -> p.role().isMonster()
                && p.totemSpending() >= SPENT_THRESHOLD && p.wallet().coins() >= PRICE);
    }

    /** Whether {@code playerId} could trade for a totem in {@code round} as committed; the engine decides by the same. */
    public static Availability availability(RoundSnapshot round, UUID playerId) {
        Objects.requireNonNull(round); Objects.requireNonNull(playerId);
        var obstacles = EnumSet.noneOf(Obstacle.class);
        boolean live = round.phase() == RoundPhase.RUNNING
                || round.phase() == RoundPhase.RESCUE && round.remainingPhaseNanos() > 0;
        if (!MonsterCoins.enabled(round.rules()) || !live) obstacles.add(Obstacle.CLOSED);
        Participant player = round.participants().get(playerId);
        int shortfall = 0;
        if (player == null || player.role() != ParticipantRole.MONSTER_LOBBY) {
            obstacles.add(Obstacle.NOT_IN_CAMP);
        } else {
            if (player.revivalEntitled()) obstacles.add(Obstacle.HOLDS_TOTEM);
            shortfall = Math.max(0, SPENT_THRESHOLD - player.totemSpending());
            if (shortfall > 0) obstacles.add(Obstacle.SPENT_SHORT);
            if (player.wallet().coins() < PRICE) obstacles.add(Obstacle.NOT_ENOUGH_COINS);
        }
        if (round.witchTotemStock() == 0) obstacles.add(Obstacle.OUT_OF_STOCK);
        return new Availability(obstacles, shortfall);
    }
}
