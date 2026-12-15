package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The witch's totem trade (docs/plan/复生补给解锁与商人对话.md 6): a camp monster whose {@linkplain MerchantRecord#totemSpend
 * totem spending} reached {@link #spendThreshold} buys one revival totem from her stock ({@link RoundSnapshot#witchTotemStock})
 * for {@link #PRICE} coin, which starts that spending over, and then revives at the altar as any totem holder does. The
 * coin paid is not spending: it counts neither toward the next totem nor toward her rebate. The stock is what loose
 * totems nobody took left behind ({@link TotemExpiry}), so the trade moves a totem without creating one.
 */
public final class TotemTrade {
    /** The rule key of the spending that opens the trade: a positive whole number of monster coins. */
    public static final String SPEND_KEY = "coin.totemSpend";
    /** Coins the totem costs: a token one, since a native trade cannot be free. */
    public static final int PRICE = 1;

    private TotemTrade() {}

    /** Totem spending that opens the trade. */
    public static int spendThreshold(RulesConfig rules) { return rules.intValue(SPEND_KEY); }

    /** Why the trade is not open to a player now. */
    public enum Obstacle {
        /** The round is not live (running, or a rescue still open). */
        CLOSED,
        /** The player is not a monster waiting in this round's camp. */
        NOT_IN_CAMP,
        /** The player already holds a revival totem: the altar comes first. */
        HOLDS_TOTEM,
        /** Totem spending below {@link #spendThreshold}; see {@link Availability#spendShort}. */
        SPEND_SHORT,
        /** The witch has no totem in stock. */
        OUT_OF_STOCK,
        /** Fewer coins than {@link #PRICE}. */
        NOT_ENOUGH_COINS
    }

    /**
     * Whether a player could make the trade now.
     *
     * @param obstacles  everything standing in the way; empty when the trade is open
     * @param spendShort coins still to spend before {@link Obstacle#SPEND_SHORT} lifts; 0 once reached
     */
    public record Availability(Set<Obstacle> obstacles, int spendShort) {
        public Availability {
            obstacles = Collections.unmodifiableSet(obstacles.isEmpty() ? EnumSet.noneOf(Obstacle.class) : EnumSet.copyOf(obstacles));
            if (spendShort < 0 || (spendShort > 0) != obstacles.contains(Obstacle.SPEND_SHORT)) {
                throw new IllegalArgumentException("Spending shortfall and its obstacle disagree");
            }
        }

        public boolean available() { return obstacles.isEmpty(); }
    }

    /**
     * Whether the witch's stock can still put a totem in a monster's hands: something in {@code stock}, and a monster of
     * {@code players}, in camp or out on a sortie it can return from, whose totem spending reached
     * {@link #spendThreshold} and that holds {@link #PRICE} in its wallet. A coin fund still waiting at the witch is not
     * in hand and does not count (docs/plan/复生补给解锁与商人对话.md 6, the requirement owner's decision): a monster that
     * never went to claim it keeps no rescue open. A round whose last human is gone keeps its rescue open on this as on
     * a held totem; the trade itself still asks {@link #availability} when that monster comes to buy.
     */
    public static boolean rescueInStock(RulesConfig rules, int stock, Collection<Participant> players) {
        Objects.requireNonNull(rules); Objects.requireNonNull(players);
        int threshold = spendThreshold(rules);
        return stock > 0 && players.stream().anyMatch(p -> p.role().isMonster()
                && p.merchant().totemSpend() >= threshold
                && p.wallet().coins() >= PRICE);
    }

    /** Whether {@code playerId} could trade for a totem in {@code round} as committed; the engine decides by the same. */
    public static Availability availability(RoundSnapshot round, UUID playerId) {
        Objects.requireNonNull(round); Objects.requireNonNull(playerId);
        var obstacles = EnumSet.noneOf(Obstacle.class);
        boolean live = round.phase() == RoundPhase.RUNNING
                || round.phase() == RoundPhase.RESCUE && round.remainingPhaseNanos() > 0;
        if (!live) obstacles.add(Obstacle.CLOSED);
        Participant player = round.participants().get(playerId);
        int shortfall = 0;
        if (player == null || player.role() != ParticipantRole.MONSTER_LOBBY) {
            obstacles.add(Obstacle.NOT_IN_CAMP);
        } else {
            if (player.revivalEntitled()) obstacles.add(Obstacle.HOLDS_TOTEM);
            shortfall = Math.max(0, spendThreshold(round.rules()) - player.merchant().totemSpend());
            if (shortfall > 0) obstacles.add(Obstacle.SPEND_SHORT);
            if (player.wallet().coins() < PRICE) obstacles.add(Obstacle.NOT_ENOUGH_COINS);
        }
        if (round.witchTotemStock() == 0) obstacles.add(Obstacle.OUT_OF_STOCK);
        return new Availability(obstacles, shortfall);
    }
}
