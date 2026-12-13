package dev.rushorrot.core.round;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The world state a round shares among all its participants rather than any one of them, which the round's settlement
 * empties ({@link RoundEngine} leaves {@link #EMPTY} behind once a round is settled). New round-wide shared state goes
 * here, as another component, rather than onto {@link RoundSnapshot}: the engine carries this record through every
 * transition as one value, so a new component needs no new snapshot constructor and no new engine overload.
 *
 * @param looseTotems     revival totems lying in the world, by token; at most {@link LooseTotem#MAX_REGISTERED}
 * @param traderTotemStock revival totems the wandering trader holds for his totem trade ({@link TotemTrade}): loose
 *                        totems nobody took returned to him ({@link TotemExpiry})
 * @param endPortals      the round's End portals counting down or revealed, and since when its End is occupied
 *                        ({@link EndPortalReveal})
 */
public record RoundCommons(Map<UUID, LooseTotem> looseTotems, int traderTotemStock, EndPortals endPortals) {
    /** Nothing shared: no loose totem, a trader holding none, and no End portal known. */
    public static final RoundCommons EMPTY = new RoundCommons(Map.of(), 0);

    /** Commons that know no End portal. */
    public RoundCommons(Map<UUID, LooseTotem> looseTotems, int traderTotemStock) {
        this(looseTotems, traderTotemStock, EndPortals.EMPTY);
    }

    public RoundCommons {
        Objects.requireNonNull(looseTotems); Objects.requireNonNull(endPortals);
        if (traderTotemStock < 0) throw new IllegalArgumentException("Invalid round counters");
        looseTotems.forEach((token, totem) -> { Objects.requireNonNull(token); Objects.requireNonNull(totem); });
        if (looseTotems.size() > LooseTotem.MAX_REGISTERED) throw new IllegalArgumentException("Too many loose totems");
        looseTotems = Collections.unmodifiableMap(new LinkedHashMap<>(looseTotems));
    }

    public RoundCommons withLooseTotems(Map<UUID, LooseTotem> looseTotems) {
        return new RoundCommons(looseTotems, traderTotemStock, endPortals);
    }

    public RoundCommons withTraderTotemStock(int traderTotemStock) {
        return new RoundCommons(looseTotems, traderTotemStock, endPortals);
    }

    public RoundCommons withEndPortals(EndPortals endPortals) {
        return new RoundCommons(looseTotems, traderTotemStock, endPortals);
    }
}
