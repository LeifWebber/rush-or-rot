package dev.rushorrot.replay;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.replay.mixin.EntityNameDataAccessor;
import dev.rushorrot.view.ObserverView;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.casual.arcade.events.GlobalEventHandler;
import net.casual.arcade.events.phase.BuiltInEventPhases;
import net.casual.arcade.events.threading.ThreadingTarget;
import net.casual.arcade.replay.events.player.ReplayPlayerRecorderSnapshotEvent;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.util.flashback.FlashbackMeta;
import net.casual.arcade.utils.entity.EntityUtilsKt;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rush or Rot's part in ServerReplay's footage. A player recorder films what its player's client is shown, but writes
 * more than that client receives: every new chunk of a Flashback replay opens with a snapshot of the surroundings that
 * the recorder builds itself (the player's rejoin, nearby entities' pairing data), and the replay viewer rebuilds the
 * scene from it whenever the timeline jumps. So every packet a player recorder writes is shown to its player here
 * first, exactly as {@code DisguiseConnectionMixin} shows the live ones (issue #153), and every snapshot ends with what
 * its player's client is shown that no packet of the server's own state carries (packet-only entities, teams and
 * player-list text: {@link ObserverView#restatements}). The filmed player itself is written as its own client shows
 * it, in the skin of its monster form (issue #154). On top of that, and never shown to a client, a player disguised as
 * a monster carries their name above its head in the footage (issue #155), and a peaceful dimension is written as easy,
 * or Flashback would create none of its monsters when it plays the replay ({@link #monstersPlayBack}). The round's
 * moments are marked on the recordings' timelines ({@link ReplayTimeline}, issue #156), and each Flashback replay is
 * titled with the name of the player it films ({@link #titled}).
 *
 * <p>Loaded only from the replay mixins and from {@link #install}, which Rush or Rot calls only where
 * {@link ReplayMixinPlugin} found a verified Arcade Replay; nothing else in Rush or Rot refers to this class.
 */
public final class ReplayCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("Rush or Rot");
    /** At most one failure of the recording hooks is logged per this interval: a recorder writes thousands of packets a second. */
    private static final long FAILURE_LOG_INTERVAL = TimeUnit.MINUTES.toNanos(1);
    private static final AtomicLong NEXT_FAILURE_LOG = new AtomicLong(System.nanoTime());
    private static final AtomicLong UNLOGGED_FAILURES = new AtomicLong();

    private ReplayCompat() {}

    /** Hooks the layer into Rush or Rot; called once at start-up, and only while {@link ReplayMixinPlugin#active()}. */
    public static void install() {
        // MonsterDisguise isolates its listeners: a recorder that fails here never breaks the refresh that called us.
        MonsterDisguise.onSelfSkinRefreshed(ReplayCompat::refilmSelf);
        // Arcade's own event, at the end of every snapshot a player recorder takes: its first, when started on a player
        // already in game, and the one opening each later chunk. Run where the snapshot is taken, so what is recorded
        // here lands inside it.
        GlobalEventHandler.Server.register(ReplayPlayerRecorderSnapshotEvent.class, 1000, BuiltInEventPhases.DEFAULT,
                ThreadingTarget.UseCurrentThread, ReplayCompat::completeSnapshot);
        // Issue #156: the round's moments as markers on the recordings' timelines.
        ReplayTimeline.install();
    }

    /**
     * The packet {@code recorder} writes in place of {@code packet}: first what the filmed player's own client is shown
     * of it, then what only the footage shows. A live packet has been rewritten on its way to the client already and is
     * rewritten again here, as is each packet of a bundle after the bundle itself (the recorder records a bundle's
     * packets one by one, each through here): the observer view is idempotent, so the footage keeps what the client got.
     *
     * <p>Never throws: Arcade records a live packet right before the connection sends it, so a failure here would keep
     * the packet from the player's client. The footage then gets the packet as it came, and the failure is logged.
     */
    public static Packet<?> recorded(ReplayRecorder recorder, Packet<?> packet) {
        try {
            // An area recorder films for no one in particular: nothing to show it, only what any footage needs.
            if (!(recorder instanceof ReplayPlayerRecorder playerRecorder)) return monstersPlayBack(packet);
            var owner = owner(playerRecorder);
            var observed = owner == null ? packet : ObserverView.rewrite(owner, packet);
            return monstersPlayBack(namedInFootage(playerRecorder.getRecordingPlayerUUID(), observed));
        } catch (RuntimeException | LinkageError failure) {
            failed("录像写入的数据包", failure);
            return packet;
        }
    }

    /**
     * The chunks a player recorder's snapshot is written from: only those loaded right now. Arcade walks the server's
     * whole view distance around the filmed player (some 400 chunks at 10) and asks the chunk source for each, on the
     * server thread: one that is not loaded it has loaded, and one a ticket already reaches it waits for, until it has
     * been generated. A snapshot opens every chunk of a Flashback replay: every five minutes, and on the tick after each
     * dimension change, when the player's own tickets have just asked for everything around it and none of it is there
     * yet. Entering a round world (the opening, a late join, an altar revival, which lands in terrain nobody has seen)
     * so froze the server until the whole view distance had been generated: 7 to 9 seconds on the daily test server,
     * with every client held on its loading screen and whatever the arrival shows (titles, the totem) held back with it.
     *
     * <p>Nothing the filmed player's client sees is lost: a chunk that is not loaded has not been sent to it either,
     * and reaches the footage through the connection once it is, like every other live packet. Farther out than the
     * client's own render distance the server loads chunks all the same, and a snapshot still carries those; one still
     * being generated when a snapshot is taken is only in the next.
     *
     * <p>A chunk that is not loaded is left out altogether. Arcade would first look for it in its writer's cache of
     * chunks the footage has seen, but it reads that cache here, on the server thread, while the writer's own thread
     * adds every chunk it writes to it: the map is not made for that and at times fails with an
     * {@link ArrayIndexOutOfBoundsException}, in the middle of the server's tick. Leaving the chunk out never reads it.
     *
     * <p>Off the server thread {@code send} is returned as it is: the chunk source answers only there. Never throws.
     */
    public static Consumer<ChunkPos> loadedChunksOnly(ReplayPlayerRecorder recorder, Consumer<ChunkPos> send) {
        try {
            if (!recorder.getServer().isSameThread()) return send;
            var chunks = recorder.getLevel().getChunkSource();
            return pos -> {
                if (chunks.getChunkNow(pos.x(), pos.z()) != null) send.accept(pos);
            };
        } catch (RuntimeException | LinkageError failure) {
            failed("录像快照的区块范围", failure);
            return send;
        }
    }

    /**
     * Ends a player recorder's snapshot with what its player's client is shown beyond the server's state
     * ({@link ObserverView#restatements}), which the snapshot's rejoin and entity pairing cannot send, as they list only
     * the server's own teams, objectives and tracked entities: the floor totems' glow team; the camp's courtyard models,
     * podium, archive statues and hunt display, with their gold teams; the revival charges in the player list and the
     * list's header and footer; and the camp's honour teams, whose names the rejoin's team packets lose for this player
     * ({@link #recorded}). Without this, a viewer jumping into a chunk would see none of those models, no gold outline on
     * floor totems, no charges or round text in the player list, and the honoured names in no team at all. Coming last,
     * the honour teams also win over any team the snapshot put the same name in, as a client moves a name to the team it
     * is added to last. Off the server thread nothing is added: there the owners' bookkeeping is not safe to read.
     *
     * <p>Never throws, and each part stands alone: a part that fails is left out of this snapshot, and logged, while
     * every other part is still recorded.
     */
    private static void completeSnapshot(ReplayPlayerRecorderSnapshotEvent event) {
        try {
            var recorder = event.getRecorder();
            var owner = owner(recorder);
            if (owner == null) return;
            for (var part : ObserverView.restatements()) {
                try {
                    for (var packet : part.packets().apply(owner)) recorder.record(packet);
                } catch (RuntimeException | LinkageError failure) {
                    failed("录像快照中的" + part.subject(), failure);
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            failed("录像快照中仅存在于数据包的内容", failure);
        }
    }

    /**
     * Logs a failure of a recording hook, which then falls back to what Arcade would have written itself; any thread.
     * Throttled to one entry per {@link #FAILURE_LOG_INTERVAL}, which counts the failures it left out.
     */
    private static void failed(String what, Throwable failure) {
        long now = System.nanoTime();
        long next = NEXT_FAILURE_LOG.get();
        if (now - next < 0 || !NEXT_FAILURE_LOG.compareAndSet(next, now + FAILURE_LOG_INTERVAL)) {
            UNLOGGED_FAILURES.incrementAndGet();
            return;
        }
        LOGGER.error("服务端录像兼容层处理{}失败，已改用 Arcade 原本要写入的内容（上次记录后另有 {} 次失败未记录，此后一分钟内不再记录）",
                what, UNLOGGED_FAILURES.getAndSet(0), failure);
    }

    /**
     * Footage only, never a client (issue #155): a player the filmed player is shown as a monster wears their name above
     * its head, so a viewer can tell which monster is whom. Every entity-data packet of such a monster gets the name, not
     * just its first: Flashback rebuilds the scene from a snapshot whenever the timeline jumps, and each one must name
     * the monster again; later packets carry only what changed, so the name, once given, is never taken away by them.
     * A bundle passes unchanged, as the recorder hands each of its packets here on its own. Any thread, as packets
     * are recorded from any thread: it reads only the recorder's player id and what {@link MonsterDisguise} publishes.
     * Idempotent: a name already given is replaced, never added twice.
     */
    private static Packet<?> namedInFootage(UUID filmed, Packet<?> packet) {
        if (!(packet instanceof ClientboundSetEntityDataPacket data) || !RushOrRotProperties.replayNameTags()) return packet;
        var name = MonsterDisguise.disguisedPlayerName(filmed, data.id());
        if (name == null) return packet;
        var customName = EntityNameDataAccessor.ror$customName();
        var nameVisible = EntityNameDataAccessor.ror$customNameVisible();
        var values = new ArrayList<SynchedEntityData.DataValue<?>>(data.packedItems().size() + 2);
        for (var value : data.packedItems()) {
            if (value.id() != customName.id() && value.id() != nameVisible.id()) values.add(value);
        }
        values.add(SynchedEntityData.DataValue.create(customName, Optional.of(Component.literal(name))));
        values.add(SynchedEntityData.DataValue.create(nameVisible, true));
        return new ClientboundSetEntityDataPacket(data.id(), values);
    }

    /**
     * Footage only, never a client: the difficulty a replay is told is never peaceful, so the hostile mobs of a peaceful
     * dimension play back. Flashback plays a replay on a server of its own and creates every entity of the footage there
     * ({@code EntityType.create(level, LOAD)}), at the difficulty the footage last gave; vanilla creates no hostile
     * mob at peaceful, so the camp's own monsters and the courtyard's zombie, skeleton and creeper models went missing
     * from every replay, while the players' clients showed them all along. Easy is the nearest difficulty that has
     * them; the replay server ticks no mob, so the footage plays the same otherwise. The lock is kept. Any thread.
     */
    // TODO: [Refactor] A workaround for Flashback, which should create the footage's entities ignoring the spawn checks
    // (EntitySpawnRequest with ignoreChecks) as the client itself does; once it does, the footage can keep the peaceful.
    private static Packet<?> monstersPlayBack(Packet<?> packet) {
        if (!(packet instanceof ClientboundChangeDifficultyPacket change) || change.difficulty() != Difficulty.PEACEFUL) return packet;
        return new ClientboundChangeDifficultyPacket(Difficulty.EASY, change.locked());
    }

    /**
     * The online player {@code recorder} films, looked up in the player list rather than through the recorder, which
     * throws while the player is still logging in; never the recorder's rejoin stand-in, which shares its profile.
     * Null off the server thread: a recorder is handed packets there only from a connection sending them to this very
     * player (Arcade's hook in {@code ServerCommonPacketListenerImpl.send}), which has rewritten them already, and the
     * player list is not safe to read there.
     */
    private static ServerPlayer owner(ReplayPlayerRecorder recorder) {
        var server = recorder.getServer();
        if (!server.isSameThread()) return null;
        return server.getPlayerList().getPlayer(recorder.getRecordingPlayerUUID());
    }

    /**
     * The metadata a new Flashback replay starts with, named after the player {@code recorder} films: Flashback lists a
     * replay under its metadata's name, which Arcade leaves at "Unnamed" for every one, so a folder of everybody's
     * recordings could not be told apart. The writer is created inside the recorder's constructor, where only the
     * fields of {@link ReplayRecorder} itself are set; the profile is one of them. Anything but a player recorder keeps
     * its metadata. Never throws: a replay that cannot be named is still recorded, as Arcade would.
     */
    public static FlashbackMeta titled(ReplayRecorder recorder, FlashbackMeta meta) {
        try {
            if (!(recorder instanceof ReplayPlayerRecorder)) return meta;
            return meta.copy(meta.getUuid(), recorder.getProfile().name(), meta.getVersion(), meta.getWorldName(),
                    meta.getDataVersion(), meta.getProtocolVersion(), meta.getTotalTicks(), meta.getMarkers(), meta.getChunks());
        } catch (RuntimeException | LinkageError failure) {
            failed("录像的名字", failure);
            return meta;
        }
    }

    /**
     * The profile {@code writer}'s recorder writes {@code player} with when it creates the player a Flashback replay is
     * filmed from (its {@code create_local_player} action, which fixes the skin the viewer draws it in until the next
     * one): for that recorder's own player, the profile its client shows itself with; anyone else as they are.
     */
    public static GameProfile localPlayerProfile(ReplayRecorder recorder, ServerPlayer player, GameProfile profile) {
        try {
            if (!(recorder instanceof ReplayPlayerRecorder)
                    || !player.getUUID().equals(recorder.getRecordingPlayerUUID())
                    || !recorder.getServer().isSameThread()) return profile;
            return MonsterDisguise.selfViewProfile(player);
        } catch (RuntimeException | LinkageError failure) {
            failed("录像主人的皮肤", failure);
            return profile;
        }
    }

    /**
     * Creates {@code player} anew in each of its Flashback recordings, after Rush or Rot rebuilt it on its own client with
     * another skin. Arcade writes the filmed player only at the start of each chunk and when its tracked entity is
     * created (join, respawn, dimension change); a skin refresh is none of these, so without this the replay would keep
     * the old skin for up to a whole chunk. Removing first and then spawning is the very sequence a vanilla respawn
     * leaves in the recording (the respawned player keeps its entity id).
     *
     * <p>The player created anew gets only its pairing data (entity data, attributes, equipment, passengers), but the
     * refresh gave the old one more: its active effects, which a vanilla respawn sends again too. They are recorded once
     * more for the new one. Everything else the refresh sends the client (health, experience, abilities, inventory) is
     * either in the pairing data or not about the player entity.
     */
    private static void refilmSelf(ServerPlayer player) {
        var entity = EntityUtilsKt.getServerEntity(player);
        if (entity == null) return;
        for (ReplayPlayerRecorder recorder : ReplayPlayerRecorders.get(player)) {
            // Only Flashback creates its filmed player from a profile. A paused recording begins a new chunk, with a
            // snapshot creating the player afresh, when it resumes.
            if (recorder.getFormat() != ReplayFormat.Flashback || !recorder.isInitialized()
                    || recorder.getPaused() || recorder.getStopped()) continue;
            // TODO: [Refactor] removePlayer and spawnPlayer are public but marked @Internal in Arcade Replay: Arcade's
            // own TrackedEntityMixin calls them on respawn. Pinned to ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY like the
            // mixins; once upstream offers a supported way to re-create the filmed player (GitHub issue #157), use it.
            recorder.removePlayer(player);
            recorder.spawnPlayer(entity);
            for (var effect : player.getActiveEffects()) {
                recorder.record(new ClientboundUpdateMobEffectPacket(player.getId(), effect, false));
            }
        }
    }
}
