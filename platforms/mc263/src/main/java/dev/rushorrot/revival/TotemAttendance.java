package dev.rushorrot.revival;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemExpiry;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Which registered loose totems someone is near (issue #110): what the session reports to the engine once a second so
 * an expired totem a player is about to reach does not return to the witch under their nose ({@link TotemExpiry}).
 *
 * <p>A totem counts as attended when a player of the round who could take it, that is an online active human or a
 * monster out hunting, other than the human life that released it ({@code LooseTotem.ownedBy}), stands in the totem's
 * dimension within {@link TotemExpiry#attendRadius} blocks of it horizontally. Height is ignored: someone digging down
 * to it, or flying over it, is near. The totem's place is the one registered in the snapshot, so whether its entity is
 * loaded does not matter. Pure: the platform gathers where players stand ({@code TotemDrops.attended}).
 */
public final class TotemAttendance {
    /** Where a player stands: the level key ({@code TotemPlace.dimension}'s form) and the horizontal coordinates. */
    public record Stand(String dimension, double x, double z) {
        public Stand { Objects.requireNonNull(dimension); }
    }

    private TotemAttendance() {}

    /**
     * Drop tokens of {@code round}'s registered loose totems that someone counted by the rule above stands near, given
     * where the online players stand ({@code stands}, by player id; a player without a stand is not on the server).
     * Every registered totem is judged, not only the expired ones: the engine judges expiry against the clock it
     * projects at the tick, which may already be past the committed snapshot's. Empty where totems never return.
     */
    public static Set<UUID> attended(RoundSnapshot round, Map<UUID, Stand> stands) {
        if (round.looseTotems().isEmpty() || !TotemExpiry.enabled(round.rules())) return Set.of();
        long radius = TotemExpiry.attendRadius(round.rules());
        double reach = (double) radius * radius;
        var near = new HashSet<UUID>();
        for (var entry : round.looseTotems().entrySet()) {
            var totem = entry.getValue();
            var place = totem.place();
            for (var p : round.participants().values()) {
                if (!p.online() || p.role() != ParticipantRole.HUMAN_ACTIVE && p.role() != ParticipantRole.MONSTER_DEPLOYED
                        || totem.ownedBy(p)) continue;
                var stand = stands.get(p.id());
                if (stand == null || !stand.dimension().equals(place.dimension())) continue;
                // The block's centre, as a player standing on it would be.
                double dx = stand.x() - (place.x() + .5), dz = stand.z() - (place.z() + .5);
                if (dx * dx + dz * dz <= reach) { near.add(entry.getKey()); break; }
            }
        }
        return near;
    }
}
