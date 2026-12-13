package dev.rushorrot.monster;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/** Formal body admission and the sortie's durable skill state. All callbacks run on the server thread. */
public final class MonsterRoundRuntime {
    /**
     * Reserve arrows a sortie loosed whose spend is queued but not yet committed, in the order they were loosed, each
     * at its epoch millisecond; {@code sortie} is the sortie's {@link #identity}, so a later sortie never counts them.
     */
    private record ArrowsInFlight(String sortie, ArrayDeque<Long> spentAt) {}
    private record Binding(RoundSession session, PlayerProfiles profiles,
                           Supplier<RoundWorldBundle> worlds, Map<UUID, ArrowsInFlight> arrows) {}
    private static final Map<MinecraftServer, Binding> BINDINGS = new IdentityHashMap<>();
    private MonsterRoundRuntime() {}

    public static void configure(MinecraftServer server, RoundSession session, PlayerProfiles profiles,
                                 Supplier<RoundWorldBundle> worlds) {
        BINDINGS.put(server, new Binding(session, profiles, worlds, new HashMap<>()));
    }
    public static void unconfigure(MinecraftServer server) { BINDINGS.remove(server); }
    public static Optional<RulesConfig> rules(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        return b == null ? Optional.empty() : b.session.snapshot()
                .filter(r -> r.participants().containsKey(player.getUUID())).map(RoundSnapshot::rules);
    }
    /** The committed kit of this deployment; empty outside a formal sortie. */
    public static dev.rushorrot.core.round.MonsterWallet sortieKit(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED
                ? dev.rushorrot.core.round.MonsterWallet.EMPTY : p.wallet();
    }
    /**
     * The current stars of the human this deployment hunts ({@link HuntPressure#quarryStars}), or the ones it had when
     * it stopped being an active human, which the kit issued at the landing and the bow and skills ever after read
     * (docs/plan/悬赏分档与追猎强度.md §5.1, docs/plan/骷髅专武.md §7); the same reading as the engine's reserve arrows.
     * One star outside a formal sortie. A sortie gathered into the winner's celebration reads the settled round, so its
     * quarry's stars at the settlement, or at its fall before that.
     */
    public static int quarryStars(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        return r == null ? 1 : HuntPressure.quarryStars(r, player.getUUID());
    }
    /** The parked body this deployment resumes, or empty when the sortie starts afresh. */
    public static String parkedBody(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED ? "" : p.wallet().parked();
    }
    /** Milli-levels this deployed body is worth now; empty outside a formal sortie or a worth round. */
    public static OptionalInt worth(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        return b == null ? OptionalInt.empty() : b.session.monsterWorth(player.getUUID());
    }
    public static String identity(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null ? "prototype:" + player.getUUID() : r.roundId() + ":" + p.lifeSequence() + ":" + p.monsterDeploymentSequence();
    }
    /**
     * Whether this monster's body may act in the world now: skills, attacks, mining, pickups, its inventory. A formal
     * sortie acts while the race is live, in the rescue as much as in the challenge (the engine accepts every monster
     * action in both); an expired rescue locks the competition, and so does anything else that freezes it.
     */
    public static boolean canAct(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        if (r == null || !r.participants().containsKey(player.getUUID())) return true;
        var p = r.participants().get(player.getUUID());
        var worlds = b.worlds.get();
        // The winner's celebration keeps a gathered monster's form and skills; nothing it does is recorded.
        if (dev.rushorrot.celebration.CelebrationRuntime.arena(player)) {
            return p.role() == ParticipantRole.MONSTER_DEPLOYED && player.isAlive() && !player.isSpectator()
                    && !PlayerProfiles.isLocked(player) && b.profiles.isReady(p.id(), r)
                    && player.level().getServer().getPlayerList().getPlayer(p.id()) == player;
        }
        return b.session.state() == RoundSession.State.OPEN && !b.session.competitionLocked()
                && (r.phase() == RoundPhase.RUNNING || r.phase() == RoundPhase.RESCUE)
                && p.role() == ParticipantRole.MONSTER_DEPLOYED && p.online()
                && player.isAlive() && !player.isSpectator() && !PlayerProfiles.isLocked(player) && b.profiles.isReady(p.id(), r)
                && player.level().getServer().getPlayerList().getPlayer(p.id()) == player
                && worlds != null && worlds.ready()
                && (player.level() == worlds.level(Level.OVERWORLD) || player.level() == worlds.level(Level.NETHER)
                    || player.level() == worlds.level(Level.END));
    }
    public static boolean canSelect(ServerPlayer player, String kind) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || canAct(player) && p.monsterRole().name().equalsIgnoreCase(kind);
    }
    /**
     * This sortie's reserve arrows (备箭, docs/plan/骷髅专武.md §5.1) as they stand now: the committed stock, on its
     * quarry's current stars, less the arrows loosed whose spend has not been committed yet. A gathered skeleton's come
     * from the celebration's memory. Empty for a body that stocks none, and outside a formal sortie.
     */
    public static Optional<Sortie.Reserve> arrowReserve(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED) return Optional.empty();
        if (dev.rushorrot.celebration.CelebrationRuntime.arena(player)) return dev.rushorrot.celebration.CelebrationRuntime.arrowReserve(player);
        var committed = p.arrowReserve().orElse(null);
        if (committed == null) return Optional.empty();
        long now = System.currentTimeMillis();
        var view = committed.restar(HuntPressure.quarryStars(r, p.id()), now);
        var flight = b.arrows.get(p.id());
        // Spent in the order and at the times the engine will apply them, so the committed stock lands where this was.
        if (flight != null && flight.sortie().equals(identity(player)))
            for (long spentAt : flight.spentAt()) { if (view.at(spentAt).arrows() == 0) break; view = view.spend(spentAt); }
        return Optional.of(view);
    }

    /**
     * Spends one reserve arrow now, if the body may act and has one to hand ({@link #arrowReserve}); the caller looses
     * it. Formally the spend is queued for the engine, which checks it against the stock again
     * ({@link RoundSession#arrowSpent}); in the winner's celebration it stays in memory. Outside a formal sortie (a
     * development body) there is no stock, so nothing is spent.
     */
    public static boolean spendArrow(ServerPlayer player) {
        if (!canAct(player)) return false;
        long now = System.currentTimeMillis();
        if (dev.rushorrot.celebration.CelebrationRuntime.arena(player)) return dev.rushorrot.celebration.CelebrationRuntime.spendArrow(player, now);
        var reserve = arrowReserve(player).orElse(null);
        if (reserve == null || reserve.at(now).arrows() == 0) return false;
        var b = BINDINGS.get(player.level().getServer());
        var r = b.session.snapshot().orElseThrow();
        var p = r.participants().get(player.getUUID());
        String sortie = identity(player);
        var flight = b.arrows.get(p.id());
        if (flight == null || !flight.sortie().equals(sortie)) b.arrows.put(p.id(), flight = new ArrowsInFlight(sortie, new ArrayDeque<>()));
        var queued = flight;
        queued.spentAt().addLast(now);
        boolean taken = b.session.arrowSpent(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), now, () -> {
            // Applied in order: the oldest one in flight is the one just committed (or refused).
            queued.spentAt().pollFirst();
            if (queued.spentAt().isEmpty() && b.arrows.get(p.id()) == queued) b.arrows.remove(p.id());
        });
        if (!taken) { queued.spentAt().pollLast(); return false; }
        return true;
    }

    /**
     * Records the move of this sortie's reserve arrows onto its quarry's new stars once the committed stock is still on
     * the old ones ({@link RoundSession#arrowRestar}); until then {@link #arrowReserve} already reads it moved. Nothing
     * in the celebration, whose stars are frozen.
     */
    public static void restarArrows(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED || p.arrowReserve().isEmpty()
                || dev.rushorrot.celebration.CelebrationRuntime.arena(player)) return;
        if (p.arrowReserve().get().stars() == HuntPressure.tier(HuntPressure.quarryStars(r, p.id()))) return;
        b.session.arrowRestar(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence());
    }
}
