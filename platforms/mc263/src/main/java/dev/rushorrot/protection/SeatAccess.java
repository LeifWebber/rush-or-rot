package dev.rushorrot.protection;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Who may sit down or lie down in the camp. The protection guards ask {@link #refusal} once for every plain right click
 * on a seat ({@link LobbyInteractive#seat}) or a bed ({@link LobbyInteractive#bed}) in a protected level, before vanilla
 * sees the click; a refusal leaves the player standing and tells them why on the action bar. Workshop drafts and
 * round worlds are not protected, so nothing here applies there.
 * <p>Gameplay that reserves seats registers a {@link Rule} when it starts on a server (for example the assembly seats of
 * issue #160 or the altar beds of #161) and closes the returned {@link Registration} when it stops; everything still
 * registered is dropped when the server's protection is unbound. With no rule registered everybody may sit and lie down.
 * Server thread only.
 */
public final class SeatAccess {
    /** What the player is about to take. */
    public sealed interface Seat permits Ride, Bed {}
    /** Sitting on {@code vehicle}: a cushion, boat, raft or minecart. */
    public record Ride(Entity vehicle) implements Seat {}
    /** Lying in the bed whose head half is at {@code head}, whichever half was clicked. */
    public record Bed(BlockPos head) implements Seat {
        public Bed { head = head.immutable(); }
    }

    /** One gameplay's say on seats. */
    @FunctionalInterface
    public interface Rule {
        /** Why {@code player} may not take {@code seat}, as shown on the action bar; empty when this rule has no objection. */
        Optional<String> refusal(ServerPlayer player, Seat seat);
    }

    /** Takes its rule back. Closing twice does nothing. */
    @FunctionalInterface
    public interface Registration extends AutoCloseable {
        @Override void close();
    }

    private static final Map<MinecraftServer, List<Rule>> RULES = new IdentityHashMap<>();

    private SeatAccess() {}

    public static Registration register(MinecraftServer server, Rule rule) {
        requireThread(server);
        Objects.requireNonNull(rule);
        RULES.computeIfAbsent(server, ignored -> new ArrayList<>()).add(rule);
        return () -> {
            var rules = RULES.get(server);
            if (rules != null && rules.remove(rule) && rules.isEmpty()) RULES.remove(server);
        };
    }

    /** The first objection of the registered rules, in registration order; empty when the player may take the seat. */
    public static Optional<String> refusal(ServerPlayer player, Seat seat) {
        var rules = RULES.get(player.level().getServer());
        if (rules == null) return Optional.empty();
        for (var rule : List.copyOf(rules)) {
            var refusal = rule.refusal(player, seat);
            if (refusal.isPresent()) return refusal;
        }
        return Optional.empty();
    }

    /** Drops every rule of {@code server}: its protection is unbound ({@link ProtectionRuntime#unconfigure}). */
    static void close(MinecraftServer server) { RULES.remove(server); }

    private static void requireThread(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("SeatAccess must be used on the server thread");
    }
}
