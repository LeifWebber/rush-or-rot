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
 * @param witchTotemStock revival totems the witch holds for her totem trade ({@link TotemTrade}): loose
 *                        totems nobody took returned to her ({@link TotemExpiry})
 * @param endPortals      the round's End portals counting down or revealed, and since when its End is occupied
 *                        ({@link EndPortalReveal})
 * @param netherFortresses the round's nether fortresses discovered, counting down or revealed, and the spawners
 *                        removed from its nether ({@link FortressReveal})
 */
public record RoundCommons(Map<UUID, LooseTotem> looseTotems, int witchTotemStock, EndPortals endPortals,
        NetherFortresses netherFortresses) {
    /** Nothing shared: no loose totem, a witch holding none, no End portal and no nether fortress known. */
    public static final RoundCommons EMPTY = new RoundCommons(Map.of(), 0);

    /** Commons that know no End portal. */
    public RoundCommons(Map<UUID, LooseTotem> looseTotems, int witchTotemStock) {
        this(looseTotems, witchTotemStock, EndPortals.EMPTY);
    }

    /** Commons that know no nether fortress. */
    public RoundCommons(Map<UUID, LooseTotem> looseTotems, int witchTotemStock, EndPortals endPortals) {
        this(looseTotems, witchTotemStock, endPortals, NetherFortresses.EMPTY);
    }

    public RoundCommons {
        Objects.requireNonNull(looseTotems); Objects.requireNonNull(endPortals); Objects.requireNonNull(netherFortresses);
        if (witchTotemStock < 0) throw new IllegalArgumentException("Invalid round counters");
        looseTotems.forEach((token, totem) -> { Objects.requireNonNull(token); Objects.requireNonNull(totem); });
        if (looseTotems.size() > LooseTotem.MAX_REGISTERED) throw new IllegalArgumentException("Too many loose totems");
        looseTotems = Collections.unmodifiableMap(new LinkedHashMap<>(looseTotems));
    }

    public RoundCommons withLooseTotems(Map<UUID, LooseTotem> looseTotems) {
        return new RoundCommons(looseTotems, witchTotemStock, endPortals, netherFortresses);
    }

    public RoundCommons withWitchTotemStock(int witchTotemStock) {
        return new RoundCommons(looseTotems, witchTotemStock, endPortals, netherFortresses);
    }

    public RoundCommons withEndPortals(EndPortals endPortals) {
        return new RoundCommons(looseTotems, witchTotemStock, endPortals, netherFortresses);
    }

    public RoundCommons withNetherFortresses(NetherFortresses netherFortresses) {
        return new RoundCommons(looseTotems, witchTotemStock, endPortals, netherFortresses);
    }
}
