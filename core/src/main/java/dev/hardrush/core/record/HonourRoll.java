package dev.hardrush.core.record;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Everyone with standing in the camp, read from settled records at one moment: each past winner with how often they
 * won, the reigning champion, and the holders of the fastest-clear board's first place (every player tied for it).
 *
 * @param championships winners' championship counts; only players with at least one
 * @param champion      the reigning champion, if any round has an established winner
 * @param recordHolders players sharing first place on the fastest-clear board
 */
public record HonourRoll(Map<UUID, Long> championships, Optional<UUID> champion, Set<UUID> recordHolders) {
    public static final HonourRoll EMPTY = new HonourRoll(Map.of(), Optional.empty(), Set.of());

    public HonourRoll {
        Objects.requireNonNull(champion);
        championships = Map.copyOf(championships); recordHolders = Set.copyOf(recordHolders);
        for (long wins : championships.values()) if (wins < 1) throw new IllegalArgumentException("Championships below one");
    }

    /** This player's standing, or empty when they have none. */
    public Optional<Honour> honour(UUID player) {
        Objects.requireNonNull(player);
        var honour = new Honour(championships.getOrDefault(player, 0L), champion.map(player::equals).orElse(false),
                recordHolders.contains(player));
        return honour.any() ? Optional.of(honour) : Optional.empty();
    }
}
