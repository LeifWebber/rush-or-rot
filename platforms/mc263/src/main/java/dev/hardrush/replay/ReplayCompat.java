package dev.hardrush.replay;

import com.mojang.authlib.GameProfile;
import dev.hardrush.HardRushProperties;
import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.replay.mixin.EntityNameDataAccessor;
import dev.hardrush.view.ObserverView;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.utils.entity.EntityUtilsKt;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HardRush's part in ServerReplay's footage. A player recorder films what its player's client is shown, but writes
 * more than that client receives: every new chunk of a Flashback replay opens with a snapshot of the surroundings that
 * the recorder builds itself (the player's rejoin, nearby entities' pairing data), and the replay viewer rebuilds the
 * scene from it whenever the timeline jumps. So every packet a player recorder writes is shown to its player here
 * first, exactly as {@code DisguiseConnectionMixin} shows the live ones (issue #153). The filmed player itself is
 * written as its own client shows it, in the skin of its monster form (issue #154). On top of that, and never shown to a
 * client, a player disguised as a monster carries their name above its head in the footage (issue #155). The round's
 * moments are marked on the recordings' timelines ({@link ReplayTimeline}, issue #156).
 *
 * <p>Loaded only from the replay mixins and from {@link #install}, which HardRush calls only where
 * {@link ReplayMixinPlugin} found a verified Arcade Replay; nothing else in HardRush refers to this class.
 */
public final class ReplayCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("HardRush");

    private ReplayCompat() {}

    /** Hooks the layer into HardRush; called once at start-up, and only while {@link ReplayMixinPlugin#active()}. */
    public static void install() {
        // Footage is never worth a player's game: a recorder that fails here must not break the refresh that called us.
        MonsterDisguise.onSelfSkinRefreshed(player -> {
            try {
                refilmSelf(player);
            } catch (RuntimeException failure) {
                LOGGER.warn("服务端录像未能更新 {} 在自己录像里的皮肤", player.getGameProfile().name(), failure);
            }
        });
        // Issue #156: the round's moments as markers on the recordings' timelines.
        ReplayTimeline.install();
    }

    /**
     * The packet {@code recorder} writes in place of {@code packet}: first what the filmed player's own client is shown
     * of it, then what only the footage shows. A live packet has been rewritten on its way to the client already and is
     * rewritten again here, as is each packet of a bundle after the bundle itself (the recorder records a bundle's
     * packets one by one, each through here): the observer view is idempotent, so the footage keeps what the client got.
     */
    public static Packet<?> recorded(ReplayRecorder recorder, Packet<?> packet) {
        // An area recorder films for no one in particular: nothing to show it.
        if (!(recorder instanceof ReplayPlayerRecorder playerRecorder)) return packet;
        var owner = owner(playerRecorder);
        var observed = owner == null ? packet : ObserverView.rewrite(owner, packet);
        return namedInFootage(playerRecorder.getRecordingPlayerUUID(), observed);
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
        if (!(packet instanceof ClientboundSetEntityDataPacket data) || !HardRushProperties.replayNameTags()) return packet;
        var name = MonsterDisguise.disguisedPlayerName(filmed, data.id());
        if (name == null) return packet;
        var customName = EntityNameDataAccessor.hardrush$customName();
        var nameVisible = EntityNameDataAccessor.hardrush$customNameVisible();
        var values = new ArrayList<SynchedEntityData.DataValue<?>>(data.packedItems().size() + 2);
        for (var value : data.packedItems()) {
            if (value.id() != customName.id() && value.id() != nameVisible.id()) values.add(value);
        }
        values.add(SynchedEntityData.DataValue.create(customName, Optional.of(Component.literal(name))));
        values.add(SynchedEntityData.DataValue.create(nameVisible, true));
        return new ClientboundSetEntityDataPacket(data.id(), values);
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
     * The profile {@code writer}'s recorder writes {@code player} with when it creates the player a Flashback replay is
     * filmed from (its {@code create_local_player} action, which fixes the skin the viewer draws it in until the next
     * one): for that recorder's own player, the profile its client shows itself with; anyone else as they are.
     */
    public static GameProfile localPlayerProfile(ReplayRecorder recorder, ServerPlayer player, GameProfile profile) {
        if (!(recorder instanceof ReplayPlayerRecorder)
                || !player.getUUID().equals(recorder.getRecordingPlayerUUID())
                || !recorder.getServer().isSameThread()) return profile;
        return MonsterDisguise.selfViewProfile(player);
    }

    /**
     * Creates {@code player} anew in each of its Flashback recordings, after HardRush rebuilt it on its own client with
     * another skin. Arcade writes the filmed player only at the start of each chunk and when its tracked entity is
     * created (join, respawn, dimension change); a skin refresh is none of these, so without this the replay would keep
     * the old skin for up to a whole chunk. Removing first and then spawning is the very sequence a vanilla respawn
     * leaves in the recording (the respawned player keeps its entity id).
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
        }
    }
}
