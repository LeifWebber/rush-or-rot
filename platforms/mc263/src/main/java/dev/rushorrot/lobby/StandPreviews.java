package dev.rushorrot.lobby;

import com.mojang.datafixers.util.Pair;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.PlayerSkins;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;

/**
 * The statue a person stand's marker will become, shown in a draft to the builders close by (design 自定义假人 6): the
 * same packet-only mannequin the camp shows ({@link CampMannequins}), in the skin ({@link PersonSkins}), pose and gear
 * ({@link PersonBodies}) the camp would give it, looking at each builder as the camp's would ({@link PersonTurns}).
 * Nothing else of the camp's: no plaque, no runes, no hits, no page, no greeting of its person.
 *
 * <p>The workshop says every tick which {@link Spec}s each builder should see ({@link #update}); this keeps each
 * builder's own mannequins, with entity IDs of their own, and rebuilds one only when what it shows changed. A marker
 * the builder's client does not have (vanilla has not paired it with them yet), or that has not ticked yet, is not
 * previewed until it has ({@link #tracked}).
 *
 * <p>The marker's head item, its icon, would poke out of the mannequin's body, so while the preview stands the
 * builder's client is told the marker wears nothing on its head, and given its icon back when the preview goes while the
 * marker stays. The name tag stays: it tells the markers apart. Vanilla sends the marker's real equipment again when it
 * pairs the marker with the client anew, which only comes after the client lost it and so with a new preview, and when
 * the icon changes, broadcast in the level's tick after the change: a changed icon is hidden again then and on the tick
 * after, and every {@link #HIDE_PERIOD} ticks anyway.
 *
 * <p>The mannequins are never in the world, so nothing saves them and no publish scans them. A builder's client
 * targets the mannequin rather than the small marker inside it, so the workshop treats a click on one as on its marker
 * ({@link #marker}). Server thread only.
 */
public final class StandPreviews {
    /** A viewer's mannequins rebuilt per tick at most; the rest follow on the next ticks. */
    static final int BUILDS_PER_TICK = 8;
    /** Ticks between telling a viewer's client again that a previewed marker wears nothing on its head. */
    static final int HIDE_PERIOD = 40;

    /**
     * One preview: {@code marker} will be a statue of {@code function} on {@code point}, of {@code who} styled
     * {@code style}; {@code lobby} names the lobby, which an author's book is titled with. Equal specs show the same
     * statue, so a preview is rebuilt only when its spec (or the skin it wears) changes.
     */
    public record Spec(Entity marker, LobbyFunction function, Point point, Credit who, StandStyle style, String lobby) {
        public Spec {
            Objects.requireNonNull(marker); Objects.requireNonNull(function); Objects.requireNonNull(point);
            Objects.requireNonNull(who); Objects.requireNonNull(style);
            // Only an author's book shows the lobby's name: renaming the draft rebuilds nobody else.
            lobby = function == LobbyFunction.AUTHOR_SLOT && lobby != null ? lobby : "";
        }

        /** A custom figure showing {@code who} styled {@code style}, as its marker says. */
        public static Spec figure(Entity marker, Point point, Credit who, StandStyle style) {
            return new Spec(marker, LobbyFunction.FIGURE_SLOT, point, who, style, "");
        }

        /** An author's or co-author's stand with {@code who} on it by the credits, styled as its marker says. */
        public static Spec credited(Entity marker, LobbyFunction function, Point point, Credit who, StandStyle style, String lobby) {
            if (function != LobbyFunction.AUTHOR_SLOT && function != LobbyFunction.COAUTHOR_SLOT) throw new IllegalArgumentException("Not a credit stand: " + function);
            return new Spec(marker, function, point, who, style, lobby);
        }

        /** The mod's author's stand: always them, styled in code ({@link PersonSource.ModAuthor#STYLE}). */
        public static Spec modAuthor(Entity marker, Point point) {
            return new Spec(marker, LobbyFunction.MOD_AUTHOR_SLOT, point, CreditStands.MOD_AUTHOR, PersonSource.ModAuthor.STYLE, "");
        }
    }

    /** One marker's preview as one viewer sees it. */
    private static final class Shown {
        final Spec spec;
        final PersonSkins.Shown skin;
        final Mannequin model;
        final PersonTurns turns;
        /** The tick the client was last told the marker wears nothing on its head. */
        int hiddenAt;
        /** The marker's head item when last hidden, and how many more ticks to hide it again after it changed. */
        ItemStack head;
        int rehide;

        Shown(Spec spec, PersonSkins.Shown skin, Mannequin model, int now) {
            this.spec = spec; this.skin = skin; this.model = model; hiddenAt = now;
            head = spec.marker() instanceof LivingEntity living ? living.getItemBySlot(EquipmentSlot.HEAD).copy() : ItemStack.EMPTY;
            turns = new PersonTurns(spec.style().effectiveLook(), spec.point());
        }
    }

    /** What one exact connection is shown, while its client level is the one the mannequins were spawned into. */
    private static final class Viewer {
        final ServerPlayer owner;
        final ServerGamePacketListenerImpl connection;
        final ServerLevel level;
        /** See {@link ClientLevelLoad#ror$levelEpoch()}. */
        final int epoch;
        /** By marker, in the order they were first shown. */
        final Map<Entity, Shown> shown = new LinkedHashMap<>();

        Viewer(ServerPlayer owner) {
            this.owner = owner; connection = owner.connection; level = owner.level(); epoch = ClientLevelLoad.epoch(owner);
        }

        /** Whether {@code player}'s client still holds what this viewer spawned. */
        boolean current(ServerPlayer player) {
            return owner == player && connection == player.connection && level == player.level() && epoch == ClientLevelLoad.epoch(player);
        }
    }

    private final Map<UUID, Viewer> viewers = new HashMap<>();

    /**
     * One tick: everyone in {@code wanted} sees exactly its specs, by marker; anyone else shown previews has them taken
     * down. {@code now} is the server tick.
     */
    public void update(Map<ServerPlayer, List<Spec>> wanted, int now) {
        for (var viewer : List.copyOf(viewers.values()))
            if (!wanted.containsKey(viewer.owner) || !viewer.current(viewer.owner)) drop(viewer);
        for (var entry : wanted.entrySet()) {
            var player = entry.getKey();
            var viewer = viewers.get(player.getUUID());
            if (viewer != null && !viewer.current(player)) { drop(viewer); viewer = null; }
            if (viewer == null) {
                if (entry.getValue().isEmpty()) continue;
                viewer = new Viewer(player);
                viewers.put(player.getUUID(), viewer);
            }
            refresh(viewer, entry.getValue(), now);
        }
    }

    /** The marker {@code player}'s client shows a preview of as {@code entityId}; empty for anything else. */
    public Optional<Entity> marker(ServerPlayer player, int entityId) {
        var viewer = viewers.get(player.getUUID());
        if (viewer == null || !viewer.current(player)) return Optional.empty();
        return viewer.shown.values().stream().filter(s -> s.model.getId() == entityId).map(s -> s.spec.marker()).findFirst();
    }

    /** Every preview entity {@code player}'s client shows, in the order the markers were first shown. Tests and status. */
    public List<Integer> view(ServerPlayer player) {
        var viewer = viewers.get(player.getUUID());
        if (viewer == null || !viewer.current(player)) return List.of();
        return viewer.shown.values().stream().map(s -> s.model.getId()).toList();
    }

    /** Takes every preview down, as when the workshop closes. */
    public void close() {
        for (var viewer : List.copyOf(viewers.values())) drop(viewer);
    }

    // ---- One viewer ----------------------------------------------------------------------------------------------

    private void refresh(Viewer viewer, List<Spec> specs, int now) {
        var players = viewer.owner.level().getServer().getPlayerList();
        boolean onlineMode = viewer.owner.level().getServer().usesAuthentication();
        var wanted = new LinkedHashMap<Entity, Spec>();
        for (var spec : specs)
            if (tracked(spec.marker(), viewer.owner)) wanted.putIfAbsent(spec.marker(), spec);
        var removed = new ArrayList<Integer>();
        List<Packet<? super ClientGamePacketListener>> spawned = new ArrayList<>(), after = new ArrayList<>();
        for (var it = viewer.shown.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (wanted.containsKey(entry.getKey())) continue;
            removed.add(entry.getValue().model.getId());
            restoreHead(viewer, entry.getKey(), after::add);
            it.remove();
        }
        int builds = BUILDS_PER_TICK;
        for (var spec : wanted.values()) {
            var skin = skin(spec.who(), players, onlineMode);
            var was = viewer.shown.get(spec.marker());
            if (was != null && was.spec.equals(spec) && was.skin.equals(skin)) continue;
            // Over budget: an outdated preview stays as it is a little longer, a new one waits.
            if (builds-- <= 0) continue;
            if (was != null) removed.add(was.model.getId());
            var shown = build(viewer, spec, skin, now, spawned::add);
            viewer.shown.put(spec.marker(), shown);
            hideHead(spec.marker(), after::add);
        }
        var eye = viewer.owner.getEyePosition();
        for (var shown : viewer.shown.values()) {
            if (shown.spec.marker() instanceof LivingEntity living && !ItemStack.matches(living.getItemBySlot(EquipmentSlot.HEAD), shown.head)) {
                shown.head = living.getItemBySlot(EquipmentSlot.HEAD).copy();
                shown.rehide = 2;
            }
            if (shown.rehide > 0 || now - shown.hiddenAt >= HIDE_PERIOD) {
                if (shown.rehide > 0) shown.rehide--;
                shown.hiddenAt = now;
                hideHead(shown.spec.marker(), after::add);
            }
            var look = shown.spec.style().effectiveLook();
            shown.turns.turn(shown.model, PersonTurns.follow(look, shown.spec.point(), eye, PersonBooths.WATCH_RANGE), false, after::add);
        }
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        if (!removed.isEmpty()) packets.add(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
        packets.addAll(spawned);
        packets.addAll(after);
        if (!packets.isEmpty()) viewer.connection.send(new ClientboundBundlePacket(packets));
        if (viewer.shown.isEmpty()) viewers.remove(viewer.owner.getUUID());
    }

    /** {@code spec}'s statue for {@code viewer} wearing {@code skin}, spawned into {@code spawn}. */
    private static Shown build(Viewer viewer, Spec spec, PersonSkins.Shown skin, int now, java.util.function.Consumer<Packet<? super ClientGamePacketListener>> spawn) {
        var who = spec.who();
        var registries = viewer.level.registryAccess();
        var gear = PersonBodies.gear(spec.style(), PersonSource.book(spec.function(), spec.lobby(), who), spec.point(), registries);
        var profile = PersonSkins.profile(skin, PersonSkins.shownId(who, spec.point()), PersonSkins.profileName(who));
        var model = CampMannequins.statue(viewer.level, spec.point(), 0, profile, gear);
        PersonBodies.pose(model, PersonBodies.pose(spec.style().pose(), false));
        CampMannequins.spawn(model, spawn);
        return new Shown(spec, skin, model, now);
    }

    /**
     * Takes {@code viewer}'s previews down: from a client that still holds them, the mannequins go and the markers
     * still there get their icons back; a client that changed level dropped both already, and is sent nothing.
     */
    private void drop(Viewer viewer) {
        viewers.remove(viewer.owner.getUUID());
        if (viewer.shown.isEmpty() || !viewer.connection.isAcceptingMessages() || !viewer.current(viewer.owner)) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        packets.add(new ClientboundRemoveEntitiesPacket(viewer.shown.values().stream().mapToInt(s -> s.model.getId()).toArray()));
        for (var marker : viewer.shown.keySet()) restoreHead(viewer, marker, packets::add);
        viewer.connection.send(new ClientboundBundlePacket(packets));
    }

    /**
     * Whether vanilla has paired {@code marker} with {@code player}'s client, which then has it to click and to hide the
     * icon of, and has ticked it once: a living entity starts out remembering an empty head
     * ({@code LivingEntity.lastEquipmentItems}), so its first tick sends its head item to everyone tracking it again
     * ({@code detectEquipmentUpdates}), a marker just placed or loaded as much as one paired long ago.
     */
    private static boolean tracked(Entity marker, ServerPlayer player) {
        return !marker.isRemoved() && marker.tickCount > 0 && net.fabricmc.fabric.api.networking.v1.PlayerLookup.tracking(marker).contains(player);
    }

    /** Tells a client {@code marker} wears nothing on its head. */
    private static void hideHead(Entity marker, java.util.function.Consumer<Packet<? super ClientGamePacketListener>> send) {
        send.accept(new ClientboundSetEquipmentPacket(marker.getId(), List.of(Pair.of(EquipmentSlot.HEAD, ItemStack.EMPTY))));
    }

    /** Gives {@code marker} its real head item back on {@code viewer}'s client, while that still has the marker. */
    private static void restoreHead(Viewer viewer, Entity marker, java.util.function.Consumer<Packet<? super ClientGamePacketListener>> send) {
        // A client the marker is gone from, or was never paired with, has no icon to give back.
        if (marker.level() != viewer.level || !tracked(marker, viewer.owner) || !(marker instanceof LivingEntity living)) return;
        send.accept(new ClientboundSetEquipmentPacket(marker.getId(), List.of(Pair.of(EquipmentSlot.HEAD, living.getItemBySlot(EquipmentSlot.HEAD).copy()))));
    }

    /**
     * The skin a preview of {@code who} wears (design 自定义假人 2.1) without asking any server: their login skin while
     * they are online here, else the one their credit records, else their name for the client to resolve, else the
     * default skin.
     */
    private static PersonSkins.Shown skin(Credit who, PlayerList players, boolean onlineMode) {
        var online = online(who, players, onlineMode);
        return skin(who, online == null ? null : PlayerSkins.of(online));
    }

    /** {@link #skin(Credit, PlayerList, boolean)} once {@code login}, the skin {@code who} is online with, is known; null while offline. */
    static PersonSkins.Shown skin(Credit who, dev.rushorrot.core.round.PlayerSkin login) {
        // Nothing is looked up for a preview: it never waits for an answer before handing the client the name.
        return PersonSkins.choose(login == null ? null : new PersonSkins.Dated(login, 0), login != null, null, who.skin(), who.account(), true);
    }

    /** {@code who} online now: by Mojang UUID on an online server once known, else by player name; null otherwise. */
    private static ServerPlayer online(Credit who, PlayerList players, boolean onlineMode) {
        if (onlineMode && ProfileLookup.isMojangId(who.id())) return players.getPlayer(who.id());
        return Credit.isPlayerName(who.account()) ? players.getPlayerByName(who.account()) : null;
    }
}
