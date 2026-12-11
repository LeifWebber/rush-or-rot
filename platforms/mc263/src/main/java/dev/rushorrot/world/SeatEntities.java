package dev.rushorrot.world;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.Seat;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * The one place that pairs a plan's ride seats ({@link Seat.Ride}) with the camp's seat entities (issue #160). A seat
 * is recorded by its entity's position, and an entity carries only its function's tag, so the pairing is by position:
 * a seat's entity is the nearest tagged one within {@code tolerance} of its anchor, and only if that seat is in turn the
 * nearest of its function's seats to the entity. Each seat so has at most one entity and each entity at most one seat,
 * whatever lies next to it: a row of cushions a block apart, or one whose entity is gone beside one that is not.
 */
public final class SeatEntities {
    /**
     * Installing places a seat entity exactly where the pack recorded it ({@code PlanWorldChecks}); this only absorbs
     * float rounding.
     */
    public static final double PLACED = 0.01;
    /**
     * In the live camp a seat entity never moves (ProtectionBoatMixin, ProtectionMinecartMixin, a cushion cannot), but
     * between the install's check and the camp going live its dimension runs unsealed, entities ticking
     * ({@code ChunkWarmup}'s simulation ticket): a boat may settle on its water or floor meanwhile.
     */
    public static final double LIVE = 1;

    private SeatEntities() {}

    /** The entity standing for {@code seat}, one of {@code function}'s {@code seats}. */
    public static Optional<Entity> entity(ServerLevel level, LobbyFunction function, Seat.Ride seat, List<Seat> seats, double tolerance) {
        return nearestEntity(level, function, seat, tolerance).filter(e -> nearestSeat(e, seats, tolerance).filter(seat::equals).isPresent());
    }

    /** Which of {@code function}'s {@code seats} {@code entity} stands for. */
    public static Optional<Seat.Ride> seat(Entity entity, LobbyFunction function, List<Seat> seats, double tolerance) {
        if (!(entity.level() instanceof ServerLevel level) || !tagged(entity, function)) return Optional.empty();
        return nearestSeat(entity, seats, tolerance).filter(seat -> nearestEntity(level, function, seat, tolerance).orElse(null) == entity);
    }

    /**
     * A seat entity whose tags bind it as one of {@code function}'s seats, read as click triggers and text displays are
     * ({@link MarkerTags#trigger}): exactly one function tag and no other {@code ror.*} tag. False for a function
     * that is never a seat, rather than building a spec it cannot have.
     */
    public static boolean tagged(Entity entity, LobbyFunction function) {
        return dev.rushorrot.protection.LobbyInteractive.seatType(entity)
                && MarkerTags.trigger(entity.entityTags(), true).filter(s -> s.function() == function && s.binding() == Binding.SEAT).isPresent();
    }

    private static Optional<Entity> nearestEntity(ServerLevel level, LobbyFunction function, Seat.Ride seat, double tolerance) {
        var at = seat.anchor();
        var box = new AABB(at.x(), at.y(), at.z(), at.x(), at.y(), at.z()).inflate(tolerance);
        // Ties (two entities exactly as far) go to the older entity, so the answer does not flip between calls.
        return level.getEntities((Entity) null, box, e -> tagged(e, function) && distanceSqr(e, seat) <= tolerance * tolerance).stream()
                .min(Comparator.<Entity>comparingDouble(e -> distanceSqr(e, seat)).thenComparingInt(Entity::getId));
    }

    /** The nearest of {@code seats} within {@code tolerance}, the first in plan order on a tie. */
    private static Optional<Seat.Ride> nearestSeat(Entity entity, List<Seat> seats, double tolerance) {
        Seat.Ride best = null;
        double bestDistance = tolerance * tolerance;
        for (var seat : seats) {
            if (!(seat instanceof Seat.Ride ride)) continue;
            double d = distanceSqr(entity, ride);
            if (d < bestDistance || best == null && d <= bestDistance) { best = ride; bestDistance = d; }
        }
        return Optional.ofNullable(best);
    }

    private static double distanceSqr(Entity entity, Seat.Ride seat) {
        var at = seat.anchor();
        return entity.position().distanceToSqr(at.x(), at.y(), at.z());
    }
}
