package dev.rushorrot.round;

import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.monster.MonsterForm;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The moments of a round worth finding again on a timeline (issue #156): who turned monster, went out, changed form or
 * came back to life, who killed whom, the dragon, and the round's start and end. Only facts, never wording: whoever
 * listens decides how to tell them. Nothing in the round waits for or depends on a listener.
 *
 * <p>Each kind has one source, so it is told once. What the round's state says (start, end, the dragon, a human turned
 * monster, a revival) is read off each durable commit by comparing it with the one before ({@link #committed}); a commit
 * is told once, and a restored or recovered round is installed without one. What only the bodies know comes from their
 * single entry points: a sortie's body binding in {@code MonsterRoles.deploy}, a form change in
 * {@code MonsterRoles.convert}, and a monster's kill in the death hook of {@link RoundRuntime}, once the round took the
 * death. A reconnect or a rebind of the same body passes none of them.</p>
 *
 * <p>Server thread only. A listener that throws, or fails to link (a listener may sit at an optional dependency's
 * boundary), is logged and skipped; nothing it does reaches the round.</p>
 */
public final class RoundMoments {
    private static final Logger LOGGER = LoggerFactory.getLogger("ror-round");
    private static final List<Consumer<Moment>> LISTENERS = new CopyOnWriteArrayList<>();

    private RoundMoments() {}

    /** Where something happened. */
    public record Spot(ResourceKey<Level> dimension, Vec3 position) {
        public Spot { Objects.requireNonNull(dimension); Objects.requireNonNull(position); }
        public static Spot of(ServerPlayer player) { return new Spot(player.level().dimension(), player.position()); }
    }

    /** A player as the round names them. */
    public record Actor(UUID id, String name) {
        public Actor { Objects.requireNonNull(id); Objects.requireNonNull(name); }
    }

    public sealed interface Moment {
        /** Where it happened, when it happened somewhere in particular. */
        Optional<Spot> spot();
        /** The player whose own side or form this moment changes, if any. */
        default Optional<Actor> transformed() { return Optional.empty(); }
    }

    /** The challenge opened: the round went from the camp's wait or countdown to running. */
    public record RoundStarted(UUID roundId) implements Moment {
        public Optional<Spot> spot() { return Optional.empty(); }
    }

    /** The round was settled: completed, failed or aborted. */
    public record RoundEnded(UUID roundId, RoundResult result) implements Moment {
        public Optional<Spot> spot() { return Optional.empty(); }
    }

    /** The first dragon fell and completed the round; {@code slayer} is the credited winner, if the arbiter named one. */
    public record DragonSlain(UUID roundId, Optional<Actor> slayer, Optional<Spot> spot) implements Moment {}

    /** A human of the round died and is a monster now, still without a form: it picks one in the camp. */
    public record HumanFell(Actor player, Optional<Spot> spot) implements Moment {
        public Optional<Actor> transformed() { return Optional.of(player); }
    }

    /** A monster's sortie put its body down in the world, as {@code form}. */
    public record MonsterDeployed(Actor player, MonsterForm form, Optional<Spot> spot) implements Moment {
        public Optional<Actor> transformed() { return Optional.of(player); }
    }

    /** A monster's body turned from one form into another during its sortie. */
    public record MonsterTransformed(Actor player, MonsterForm from, MonsterForm to, Optional<Spot> spot) implements Moment {
        public Optional<Actor> transformed() { return Optional.of(player); }
    }

    /** A monster was revived as a human at the altar. */
    public record Revived(Actor player, Optional<Spot> spot) implements Moment {
        public Optional<Actor> transformed() { return Optional.of(player); }
    }

    /**
     * A monster player killed a human of the round, as the round took the death. {@code deathMessage} is the death
     * message everybody was told; {@code killerForm} the form the killer had at that moment, if its body still had one.
     */
    public record MonsterKill(Actor victim, Actor killer, Optional<MonsterForm> killerForm, Component deathMessage,
            Optional<Spot> spot) implements Moment {}

    /**
     * Calls {@code listener} with every moment published from now on, on the server thread. The returned action stops
     * it; a listener meant for the life of the process may ignore it.
     */
    public static Runnable listen(Consumer<Moment> listener) {
        Objects.requireNonNull(listener);
        LISTENERS.add(listener);
        return () -> LISTENERS.remove(listener);
    }

    /** Tells every listener of {@code moment}. Never throws: a listener's failure is logged and the rest still hear it. */
    public static void publish(MinecraftServer server, Moment moment) {
        if (LISTENERS.isEmpty()) return;
        if (!server.isSameThread()) {
            LOGGER.error("Round moment published off the server thread, dropped: {}", moment, new IllegalStateException());
            return;
        }
        tell(moment);
    }

    /** Tells every listener of {@code moment}, the publishing thread already checked. Never throws for a listener. */
    static void tell(Moment moment) {
        for (var listener : LISTENERS) {
            try { listener.accept(moment); }
            catch (RuntimeException | LinkageError failure) { LOGGER.warn("Round moment listener failed on {}", moment, failure); }
        }
    }

    /** Whether anybody listens; a source may skip gathering the facts of a moment nobody hears. */
    public static boolean heard() { return !LISTENERS.isEmpty(); }

    /**
     * The moments one durable commit of the same round makes, told from {@code before} and {@code after}. Called once
     * for each commit by {@link RoundRuntime}'s commit listener; a commit into the next round tells nothing.
     */
    static void committed(MinecraftServer server, RoundSnapshot before, RoundSnapshot after) {
        if (!heard() || !before.roundId().equals(after.roundId())) return;
        List<Moment> moments;
        // Gathering the facts must not fail the commit listener either.
        try { moments = fromCommit(server, before, after); }
        catch (RuntimeException | LinkageError failure) { LOGGER.warn("Round moments of a commit could not be told", failure); return; }
        for (var moment : moments) publish(server, moment);
    }

    private static List<Moment> fromCommit(MinecraftServer server, RoundSnapshot before, RoundSnapshot after) {
        var moments = new ArrayList<Moment>();
        if ((before.phase() == RoundPhase.WAITING || before.phase() == RoundPhase.COUNTDOWN) && after.phase() == RoundPhase.RUNNING)
            moments.add(new RoundStarted(after.roundId()));
        for (var participant : after.participants().values()) {
            var previous = before.participants().get(participant.id());
            if (previous == null) continue;
            var player = server.getPlayerList().getPlayer(participant.id());
            // The only way a human turns monster is its death (RoundEngine.proposeDeathBatch).
            if (previous.role() == ParticipantRole.HUMAN_ACTIVE && participant.role().isMonster())
                moments.add(new HumanFell(actor(participant), player == null ? Optional.empty() : deathSpot(player)));
            else if (previous.role().isMonster() && participant.role() == ParticipantRole.HUMAN_ACTIVE)
                moments.add(new Revived(actor(participant), spot(player)));
        }
        if (before.result() == null && after.result() != null) {
            // A round completes only by the dragon arbiter's verdict (DragonDeathArbiter).
            if (after.result().kind() == RoundResult.Kind.COMPLETED) {
                var winner = after.result().winner() == null ? null : after.participants().get(after.result().winner());
                moments.add(new DragonSlain(after.roundId(), Optional.ofNullable(winner).map(RoundMoments::actor),
                        winner == null ? Optional.empty() : spot(server.getPlayerList().getPlayer(winner.id()))));
            }
            moments.add(new RoundEnded(after.roundId(), after.result()));
        }
        return moments;
    }

    /**
     * A monster player's kill of {@code victim}, a human of {@code round}, which the round has just taken: told only
     * when {@code credit} names a monster out on a sortie.
     */
    static void monsterKill(ServerPlayer victim, RoundSnapshot round, Optional<CombatOrigin> credit, Component deathMessage) {
        if (!heard() || credit.isEmpty()) return;
        var actor = credit.get().actor();
        var killer = round.participants().get(actor.playerId());
        var fallen = round.participants().get(victim.getUUID());
        if (actor.identity() != ParticipantRole.MONSTER_DEPLOYED || killer == null || fallen == null) return;
        publish(victim.level().getServer(), new MonsterKill(actor(fallen), actor(killer),
                Optional.ofNullable(dev.rushorrot.monster.MonsterRoles.form(killer.id())), deathMessage, spot(victim)));
    }

    private static Actor actor(Participant participant) { return new Actor(participant.id(), participant.name()); }

    private static Optional<Spot> spot(ServerPlayer player) { return player == null ? Optional.empty() : Optional.of(Spot.of(player)); }

    /**
     * Where {@code player} last died, which vanilla keeps on the body (and carries over a respawn) for the recovery
     * compass; by the time a death batch commits, the body may already wait in the camp.
     */
    private static Optional<Spot> deathSpot(ServerPlayer player) {
        return player.getLastDeathLocation().map(at -> new Spot(at.dimension(), Vec3.atBottomCenterOf(at.pos())))
                .or(() -> Optional.of(Spot.of(player)));
    }
}
