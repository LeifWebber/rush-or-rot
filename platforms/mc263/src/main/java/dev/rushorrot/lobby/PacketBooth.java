package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.LobbyContext;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;

/**
 * What every packet-only booth of the camp shares ({@link Kind}): each camp body that may see the booths is shown its
 * own statues and plaques, with entity IDs of their own, as packets only and never in the world.
 *
 * <p>Kept here for every kind: who is shown what, one {@link Viewer} per exact connection and client level, dropped as
 * soon as the player may no longer see the booths or a respawn may have taken the entities from their client
 * ({@link #prune}); taking them down for one player or everyone ({@link #remove}, {@link #clear}, {@link #close});
 * bringing a few stale stands a tick up to date in one bundle ({@link #rebuild}); the right click, checked like any use
 * of the records, and the left click, swallowed and handed to the kind ({@link #strike}); the crosshair on a statue; and the replay's restatement. Each kind
 * keeps what its stands show, when they go stale, what a click opens and what else it sends every tick.
 *
 * <p>Server thread only, like {@link LobbyInteractions}, which ticks the kinds and routes clicks, departures and
 * restatements to every one of them.
 */
public abstract class PacketBooth<S extends PacketBooth.Stand, V extends PacketBooth.Viewer<S>> {
    /** Stands rebuilt for one viewer per tick: a page of sixty statues reaches a client in eight ticks. */
    static final int REBUILDS_PER_TICK = 8;
    /** A native client rejects a bundle above 4096 packets. */
    private static final int BUNDLE_LIMIT = 4000;

    /**
     * The camp's booth kinds, in the order they tick, take clicks and are restated; {@link LobbyInteractions#booth} has
     * one of each. {@code subject} names a kind's part of a replay snapshot for a log line.
     */
    public enum Kind {
        PODIUM("营地颁奖台"), ARCHIVE("营地档案馆雕像"), CREDITS("营地人物展位"), STAND_INS("营地替身");

        private final String subject;
        Kind(String subject) { this.subject = subject; }
        public String subject() { return subject; }
    }

    /** One booth point as one viewer sees it: a statue under its plaque once built, and whatever else a kind adds. */
    public static class Stand {
        final Point point;
        /** The line width of this stand's plaque: the room beside it. */
        final int lineWidth;
        Mannequin model;
        BoothPlaque plaque;
        /** The version of its kind's content this stand shows, for {@link #rebuild}; -1 before its first build. */
        long version = -1;

        Stand(Point point, int lineWidth) { this.point = point; this.lineWidth = lineWidth; }

        /** Every entity this stand shows, in the order it was spawned: the statue first, the plaque last. */
        Stream<Entity> entities() { return Stream.of(model, plaque == null ? null : plaque.entity()).filter(Objects::nonNull); }

        final IntStream ids() { return entities().mapToInt(Entity::getId); }

        /** Whether a left click on {@code entityId} is this stand's to swallow: its statue. */
        boolean struck(int entityId) { return model != null && model.getId() == entityId; }

        /** Forgets every entity, once the client has been told to remove them. */
        void forget() { model = null; plaque = null; }

        /** Shows {@code model} under {@code plaque} (null for none), spawning both. */
        final void show(Mannequin model, BoothPlaque plaque, Consumer<Packet<? super ClientGamePacketListener>> spawn) {
            this.model = model; this.plaque = plaque;
            CampMannequins.spawn(model, spawn);
            if (plaque != null) plaque.spawn(spawn);
        }
    }

    /** What one exact connection is shown, while its client level is the one the entities were spawned into. */
    public static class Viewer<S extends Stand> {
        final ServerPlayer owner;
        final ServerGamePacketListenerImpl connection;
        /** The client level the entities were spawned into; see {@link ClientLevelLoad#ror$levelEpoch()}. */
        final int epoch;
        final UUID round;
        /** One per booth point, in the kind's order; a kind whose points come and go replaces them ({@link #restand}). */
        List<S> stands;

        Viewer(ServerPlayer owner, UUID round, List<S> stands) {
            this.owner = owner; connection = owner.connection; epoch = ClientLevelLoad.epoch(owner); this.round = round;
            this.stands = List.copyOf(stands);
        }

        final IntStream ids() { return stands.stream().flatMapToInt(Stand::ids); }

        /**
         * The stands from now on, for a kind whose points come and go: the caller has already told the client to remove
         * the entities of every stand it leaves out, and a stand it adds is built by the next {@link #rebuild}.
         */
        final void restand(List<S> next) { stands = List.copyOf(next); }

        /**
         * Taken down while the connection still takes packets, before its entities are removed: whatever it shows
         * beyond them, which a dimension change would not take away, goes now.
         */
        void departing() {}

        /** Sends {@code packets} in as few bundles as a native client takes, in order. */
        final void bundle(List<Packet<? super ClientGamePacketListener>> packets) {
            for (int from = 0; from < packets.size(); from += BUNDLE_LIMIT)
                connection.send(new ClientboundBundlePacket(packets.subList(from, Math.min(packets.size(), from + BUNDLE_LIMIT))));
        }
    }

    /** How a stale stand is built again: spawns go into {@code spawn}, anything sent after every spawn into {@code after}. */
    @FunctionalInterface
    interface Rebuild<S> {
        void build(int index, S stand, Consumer<Packet<? super ClientGamePacketListener>> spawn,
                Consumer<Packet<? super ClientGamePacketListener>> after);
    }

    final LobbyInteractions router;
    private final Map<UUID, V> viewers = new HashMap<>();
    /**
     * Set once the interaction service has closed: a read or lookup still running is ignored when it answers. Volatile:
     * the person stands' lookups read it on their own thread before asking the next question.
     */
    volatile boolean closed;

    PacketBooth(LobbyInteractions router) { this.router = router; }

    /** One tick: the kind's content, then each viewer's stands. */
    abstract void tick(MinecraftServer server);

    /** A right click on {@code stand}'s statue that passed every check. */
    abstract void open(ServerPlayer observer, V viewer, S stand);

    /**
     * A left click on {@code stand}'s statue, which is swallowed either way and not yet checked: a kind that answers it
     * checks it first. Most kinds do nothing more.
     */
    void strike(ServerPlayer observer, V viewer, S stand) {}

    /** What a client must be told after every stand's entities to show what {@code viewer} is shown beyond them. */
    void restateAfter(V viewer, Consumer<Packet<?>> out) {}

    // ---- Who is shown what ---------------------------------------------------------------------------------------

    /** Every viewer, to bring up to date; not to remove from. */
    final Collection<V> viewers() { return Collections.unmodifiableCollection(viewers.values()); }

    final boolean hasViewers() { return !viewers.isEmpty(); }

    /** This exact connection's viewer, as long as no respawn packet since its entities spawned may have dropped them. */
    final V current(ServerPlayer observer) {
        var viewer = viewers.get(observer.getUUID());
        return viewer != null && viewer.owner == observer && viewer.connection == observer.connection
                && viewer.epoch == ClientLevelLoad.epoch(observer) ? viewer : null;
    }

    /**
     * Any verified camp body: a waiting player, a monster in the courtyard, someone who withdrew and stayed. An
     * administrator spectating is not a camp body and sees no booth, like the courtyard's models.
     */
    final boolean available(ServerPlayer observer, UUID round) {
        return router.validate(observer, round, LobbyContext.HISTORY, observer.getEyePosition()) == LobbyInteractions.Result.ACCEPTED;
    }

    /** Takes down every viewer that may no longer see the booths, or whose client may have dropped their entities. */
    final void prune() {
        for (var viewer : List.copyOf(viewers.values()))
            if (!available(viewer.owner, viewer.round) || current(viewer.owner) != viewer) remove(viewer.owner);
    }

    /** A viewer from {@code create} for every player who may see the booths and has none yet, in the player list's order. */
    final void admit(MinecraftServer server, BiFunction<ServerPlayer, UUID, V> create) { admit(server, create, viewer -> {}); }

    /** As {@link #admit(MinecraftServer, BiFunction)}, handing each new viewer to {@code admitted} before the next player is looked at. */
    final void admit(MinecraftServer server, BiFunction<ServerPlayer, UUID, V> create, Consumer<V> admitted) {
        var round = router.round();
        for (var observer : server.getPlayerList().getPlayers()) {
            if (viewers.containsKey(observer.getUUID()) || !available(observer, round)) continue;
            var viewer = create.apply(observer, round);
            viewers.put(observer.getUUID(), viewer);
            admitted.accept(viewer);
        }
    }

    /** {@code observer} is being taken down, whether or not they have a viewer: anything else a kind keeps for them goes. */
    void departed(ServerPlayer observer) {}

    /**
     * Takes {@code observer}'s viewer down: its entities are removed from a client still in the lobby on that same
     * connection, and {@link Viewer#departing} takes back the rest from any connection still open.
     */
    final void remove(ServerPlayer observer) {
        router.requireThread();
        departed(observer);
        var viewer = viewers.get(observer.getUUID());
        if (viewer == null || viewer.owner != observer) return;
        viewers.remove(observer.getUUID());
        if (!viewer.connection.isAcceptingMessages()) return;
        viewer.departing();
        if (viewer.connection == observer.connection && LobbyWorld.isLobby(observer.level())) {
            var ids = viewer.ids().toArray();
            if (ids.length > 0) viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    /** Takes every viewer down; the content stays, so the booths come back next tick for whoever may see them. */
    final void clear() { router.requireThread(); for (var viewer : List.copyOf(viewers.values())) remove(viewer.owner); }

    /** The interaction service is closing: viewers go, and anything still being read is ignored when it answers. */
    final void close() { clear(); closed = true; }

    // ---- Building ------------------------------------------------------------------------------------------------

    /**
     * Brings up to {@link #REBUILDS_PER_TICK} of {@code viewer}'s stands that show an older version than {@code latest}
     * to it, in one bundle: the removal of what they showed, every spawn, then whatever goes after.
     */
    final void rebuild(V viewer, ToLongFunction<? super S> latest, Rebuild<S> build) {
        var removed = new ArrayList<Integer>();
        List<Packet<? super ClientGamePacketListener>> spawned = new ArrayList<>(), after = new ArrayList<>();
        int budget = REBUILDS_PER_TICK;
        for (int i = 0; i < viewer.stands.size() && budget > 0; i++) {
            var stand = viewer.stands.get(i);
            long version = latest.applyAsLong(stand);
            if (stand.version == version) continue;
            budget--;
            stand.ids().forEach(removed::add);
            stand.forget();
            build.build(i, stand, spawned::add, after::add);
            stand.version = version;
        }
        if (removed.isEmpty() && spawned.isEmpty() && after.isEmpty()) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        if (!removed.isEmpty()) packets.add(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
        packets.addAll(spawned);
        packets.addAll(after);
        viewer.bundle(packets);
    }

    // ---- What a viewer is shown ----------------------------------------------------------------------------------

    /** Every statue this exact connection currently shows, in the stands' order. */
    final List<Integer> statues(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        return viewer == null ? List.of() : viewer.stands.stream().filter(s -> s.model != null).map(s -> s.model.getId()).toList();
    }

    /** Every entity this exact connection currently shows, plaques included. */
    final List<Integer> entities(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        return viewer == null ? List.of() : viewer.ids().boxed().toList();
    }

    /** The plaque over booth entity {@code under} (a statue, or what a kind shows instead) on this exact connection. */
    public final OptionalInt plaque(ServerPlayer observer, int under) {
        router.requireThread();
        var viewer = current(observer);
        return viewer == null ? OptionalInt.empty() : viewer.stands.stream()
                .filter(s -> s.plaque != null && s.entities().anyMatch(entity -> entity != s.plaque.entity() && entity.getId() == under))
                .mapToInt(s -> s.plaque.id()).findFirst();
    }

    /**
     * The packets that bring a client that has only the server's own state to what {@code observer}'s client is shown
     * of this booth right now, none of which the world holds: every entity of every stand this exact connection shows,
     * as it is now ({@link CampMannequins#pairing}: as built, turned and restyled since, a plaque as the viewer reads
     * it), then what the kind adds ({@link #restateAfter}). A stand still waiting for its rebuild shows what it was last
     * sent, so that. Particles are left out: each lasts a second or two. Empty while this connection shows none. Server
     * thread; it only reads, and sends nothing.
     */
    public final List<Packet<?>> restatement(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        if (viewer == null) return List.of();
        var packets = new ArrayList<Packet<?>>();
        for (var stand : viewer.stands) stand.entities().forEach(entity -> CampMannequins.pairing(entity, packets::add));
        restateAfter(viewer, packets::add);
        return packets;
    }

    /** The stand whose statue the viewer's crosshair is on, within reach. */
    final Optional<S> aimed(V viewer) {
        var eye = viewer.owner.getEyePosition();
        var end = eye.add(viewer.owner.getViewVector(1).scale(5));
        return viewer.stands.stream().filter(stand -> stand.model != null && stand.model.getBoundingBox().inflate(.15).clip(eye, end).isPresent())
                .findFirst();
    }

    // ---- Clicks --------------------------------------------------------------------------------------------------

    /** A right click on a statue this connection shows: checked like any use of the records, then {@link #open}. */
    final LobbyInteractions.Result click(ServerPlayer observer, ServerboundInteractPacket packet) {
        var viewer = current(observer);
        if (viewer == null) return LobbyInteractions.Result.UNREGISTERED;
        var stand = viewer.stands.stream().filter(s -> s.model != null && s.model.getId() == packet.entityId()).findFirst().orElse(null);
        if (stand == null) return LobbyInteractions.Result.UNREGISTERED;
        var result = router.validate(observer, viewer.round, LobbyContext.HISTORY, stand.model.position().add(0, 1, 0));
        var hit = packet.location();
        if (result == LobbyInteractions.Result.ACCEPTED && (packet.hand() != InteractionHand.MAIN_HAND
                || hit != null && (!Double.isFinite(hit.lengthSqr()) || hit.lengthSqr() > 9)))
            result = LobbyInteractions.Result.INPUT;
        if (result == LobbyInteractions.Result.ACCEPTED) open(observer, viewer, stand);
        return result;
    }

    /**
     * A left click a stand of this connection's swallows ({@link Stand#struck}): nothing else sees it, and the kind
     * may answer it ({@link #strike}).
     */
    final LobbyInteractions.Result attack(ServerPlayer observer, int entityId) {
        var viewer = current(observer);
        var stand = viewer == null ? null : viewer.stands.stream().filter(s -> s.struck(entityId)).findFirst().orElse(null);
        if (stand == null) return LobbyInteractions.Result.UNREGISTERED;
        strike(observer, viewer, stand);
        return LobbyInteractions.Result.ACCEPTED;
    }
}
