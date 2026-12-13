package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The wandering trader's totem trade (docs/plan/流浪商人与绿宝石.md 2.2): a camp monster holding at least
 * {@link Emeralds#totemThreshold} emeralds buys one revival totem from his stock ({@link RoundSnapshot#traderTotemStock})
 * for {@link #PRICE} emerald, and then revives at the altar as any totem holder does. The threshold is a qualification,
 * not a price: the rest of the emeralds stay for revival supplies. The stock is what loose totems nobody took left behind
 * ({@link TotemExpiry}), so the trade moves a totem without creating one.
 */
public final class TotemTrade {
    /** Emeralds the totem costs: a token one, since a native trade cannot be free. */
    public static final int PRICE = 1;

    private TotemTrade() {}

    /** Why the trade is not open to a player now. */
    public enum Obstacle {
        /** The round has no coin economy, or is not live (running, or a rescue still open). */
        CLOSED,
        /** The player is not a monster waiting in this round's camp. */
        NOT_IN_CAMP,
        /** The player already holds a revival totem: the altar comes first. */
        HOLDS_TOTEM,
        /** Fewer emeralds than {@link Emeralds#totemThreshold}; see {@link Availability#emeraldsShort}. */
        EMERALDS_SHORT,
        /** The wandering trader has no totem in stock. */
        OUT_OF_STOCK
    }

    /**
     * Whether a player could make the trade now.
     *
     * @param obstacles     everything standing in the way; empty when the trade is open
     * @param emeraldsShort emeralds still missing before {@link Obstacle#EMERALDS_SHORT} lifts; 0 once reached
     */
    public record Availability(Set<Obstacle> obstacles, int emeraldsShort) {
        public Availability {
            obstacles = Collections.unmodifiableSet(obstacles.isEmpty() ? EnumSet.noneOf(Obstacle.class) : EnumSet.copyOf(obstacles));
            if (emeraldsShort < 0 || (emeraldsShort > 0) != obstacles.contains(Obstacle.EMERALDS_SHORT)) {
                throw new IllegalArgumentException("Emerald shortfall and its obstacle disagree");
            }
        }

        public boolean available() { return obstacles.isEmpty(); }
    }

    /**
     * Whether the trader's stock can still put a totem in a monster's hands: something in {@code stock}, and a monster of
     * {@code players}, in camp or out on a sortie it can return from, holding {@link Emeralds#totemThreshold} emeralds. A
     * round whose last human is gone keeps its rescue open on this as on a held totem; the trade itself still asks
     * {@link #availability} when that monster comes to buy.
     */
    public static boolean rescueInStock(RulesConfig rules, int stock, Collection<Participant> players) {
        Objects.requireNonNull(rules); Objects.requireNonNull(players);
        int threshold = Emeralds.totemThreshold(rules);
        return stock > 0 && players.stream().anyMatch(p -> p.role().isMonster() && p.wallet().emeralds() >= threshold);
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
            shortfall = Math.max(0, Emeralds.totemThreshold(round.rules()) - player.wallet().emeralds());
            if (shortfall > 0) obstacles.add(Obstacle.EMERALDS_SHORT);
        }
        if (round.traderTotemStock() == 0) obstacles.add(Obstacle.OUT_OF_STOCK);
        return new Availability(obstacles, shortfall);
    }
}
