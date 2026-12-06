package dev.hardrush.lobby;

import dev.hardrush.core.lobby.LobbyContext;
import dev.hardrush.core.lobby.plan.Credit;
import dev.hardrush.core.lobby.plan.CreditStands;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.lobby.pack.LobbyInstallation;
import dev.hardrush.lobby.workshop.CreditLookup;
import dev.hardrush.player.ClientLevelLoad;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.record.PlayerSkins;
import dev.hardrush.world.LobbyWorld;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.IntStream;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.phys.Vec3;

/**
 * The camp's credit stands (design 作者展位 3): the pack's authors on its {@link LobbyFunction#AUTHOR_SLOT} stands and
 * its co-authors on its {@link LobbyFunction#COAUTHOR_SLOT} stands, in {@link CreditStands}' order; an empty stand
 * shows nothing. Each is a packet-only statue ({@link CampMannequins}) with a {@link BoothPlaque}, sent to every
 * verified camp body, like the archive: an author holds a written book titled with the lobby's name, a co-author a book
 * and quill. The head follows the viewer, or the credited player when they are in camp close by; enchanting runes fly
 * into the book, or to the credited player.
 *
 * <p>Skins: the one the credited player was last seen with online, else the latest looked up by UUID when the server
 * started or the lobby was installed ({@link CreditSkinLookup}), else the one the pack recorded at publish, else the
 * default; any of them only when a client can be sent it ({@link PlayerSkins#sendable}).
 *
 * <p>Right-clicking a statue opens the lobby's introduction; a left click is swallowed.
 */
public final class CreditBooths {
    /** Stands rebuilt for one viewer per tick. */
    static final int REBUILDS_PER_TICK = 8;
    /** A native client rejects a bundle above 4096 packets. */
    private static final int BUNDLE_LIMIT = 4000;
    /** Every credit plaque keeps room for its role and the 本人在营地 line, so the name never moves. */
    static final int DETAIL_LINES = 2;
    /** A mannequin's eyes are a player's. */
    static final double EYE = 1.62;
    static final double WATCH_RANGE = 8;
    static final float WATCH_YAW = 60, WATCH_PITCH = 40;
    /** The credited player this close to their own statue is looked at and sent the runes, by everyone's statue. */
    static final double SELF_RANGE = 6;
    /** Runes go to viewers whose eyes are this close to the statue. */
    static final double RUNE_RANGE = 24;
    /** Ticks between two runes of an author's statue, and of a co-author's. */
    static final int AUTHOR_RUNES = 4, COAUTHOR_RUNES = 16;
    /**
     * An enchanting rune ({@code FlyTowardsPositionParticle}) dips this far below the point it is aimed at by the end
     * of its flight, so it is aimed this far above where it should end.
     */
    private static final double RUNE_DIP = 1.2;
    /** Where a statue's main hand holds its book, from its feet: to its right, forward and up. */
    private static final double HAND_RIGHT = .35, HAND_FORWARD = .2, HAND_UP = .65;
    /** A written book's author line: vanilla has no hard cap, a player name's length reads well. */
    static final int BOOK_AUTHOR = 16;

    /** Who stands where, for tests and status: whether the credited player is in camp now. */
    public record Occupant(LobbyFunction function, Point point, Credit credit, boolean present) {}

    /** One filled stand, shared by every viewer. */
    private static final class Booth {
        final LobbyFunction function;
        final Point point;
        final int lineWidth;
        final Credit credit;
        /** The profile's UUID: the credited player's, else one derived from the name so the default skin is stable. */
        final UUID shown;
        final List<ItemStack> gear;
        PlayerSkin skin;
        ResolvableProfile profile;
        /** Bumped whenever the profile changes, so each viewer's statue is rebuilt once. */
        long version;
        /** The credited player while they are in camp; null otherwise. */
        ServerPlayer self;
        /** Whether {@link #self}'s eyes are within {@link #SELF_RANGE} of the statue's: the runes fly to them. */
        boolean selfNear;
        /** Where this statue looks for everyone this tick: at {@link #self} close by; null to look at each viewer. */
        HeadTurns.Gaze selfGaze;
        BoothPlaque.Text plaque;

        Booth(LobbyFunction function, Point point, int lineWidth, Credit credit, String lobby) {
            this.function = function; this.point = point; this.lineWidth = lineWidth; this.credit = credit;
            shown = credit.id() != null ? credit.id() : UUID.nameUUIDFromBytes(("hardrush-credit:" + credit.name()).getBytes(StandardCharsets.UTF_8));
            var held = function == LobbyFunction.AUTHOR_SLOT ? book(lobby, credit.name()) : new ItemStack(Items.WRITABLE_BOOK);
            var slots = new ArrayList<ItemStack>(Collections.nCopies(CampMannequins.SLOTS.size(), ItemStack.EMPTY));
            slots.set(CampMannequins.SLOTS.indexOf(net.minecraft.world.entity.EquipmentSlot.MAINHAND), held);
            gear = List.copyOf(slots);
        }
    }

    private static final class Stand {
        final Booth booth;
        Mannequin model;
        BoothPlaque plaque;
        /** The booth version this stand shows; -1 before its first build. */
        long version = -1;
        Stand(Booth booth) { this.booth = booth; }
        IntStream ids() { return model == null ? IntStream.empty() : IntStream.of(model.getId(), plaque.id()); }
    }

    private static final class Viewer {
        final ServerPlayer owner;
        final ServerGamePacketListenerImpl connection;
        /** The client level the statues were spawned into; see {@link ClientLevelLoad#hardrush$levelEpoch()}. */
        final int epoch;
        final UUID round;
        /** One per booth, in the booths' order. */
        final List<Stand> stands = new ArrayList<>();
        Viewer(ServerPlayer owner, UUID round, List<Booth> booths) {
            this.owner = owner; connection = owner.connection; epoch = ClientLevelLoad.epoch(owner); this.round = round;
            for (var booth : booths) stands.add(new Stand(booth));
        }
    }

    private final LobbyInteractions router;
    private final Map<UUID, Viewer> viewers = new HashMap<>();
    private final RandomSource random = RandomSource.create();
    /** The lobby generation the booths were made for; -1 before the first. */
    private int generation = -1;
    private LobbyInstallation.Pack pack;
    private List<Booth> booths = List.of();
    /**
     * The skin each credited player was last seen with while online, and the player body it was read from: read again
     * only for a new body (a login), never every tick. Always worn before a looked-up one.
     */
    private final Map<UUID, PlayerSkin> seen = new HashMap<>();
    private final Map<UUID, ServerPlayer> seenOn = new HashMap<>();
    /** The latest skin looked up for each credited player since the lobby was installed. */
    private final Map<UUID, PlayerSkin> fetched = new HashMap<>();
    /** Bumped by every refresh, so a lookup answering for an older lobby is ignored. */
    private long lookups;
    private boolean closed;

    CreditBooths(LobbyInteractions router) { this.router = router; }

    /** Who stands on each filled stand, authors first; empty without any. */
    public List<Occupant> occupants() {
        router.requireThread();
        return booths.stream().map(b -> new Occupant(b.function, b.point, b.credit, b.self != null)).toList();
    }

    /** Every statue entity this exact connection currently shows, in {@link #occupants}' order. */
    public List<Integer> view(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        return viewer == null ? List.of() : viewer.stands.stream().filter(s -> s.model != null).map(s -> s.model.getId()).toList();
    }

    /** The plaque over statue {@code model} on this exact connection, if it shows that statue. */
    public OptionalInt plaque(ServerPlayer observer, int model) {
        router.requireThread();
        var viewer = current(observer);
        return viewer == null ? OptionalInt.empty() : viewer.stands.stream().filter(s -> s.model != null && s.model.getId() == model)
                .mapToInt(s -> s.plaque.id()).findFirst();
    }

    /** Whether this exact connection shows every filled stand as it is now: built with the latest skin. */
    public boolean caughtUp(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        return viewer != null && viewer.stands.stream().allMatch(s -> s.model != null && s.version == s.booth.version);
    }

    // ---- The shared booths ---------------------------------------------------------------------------------------

    void tick(MinecraftServer server) {
        router.requireThread();
        var lobby = LobbyWorld.open(server);
        if (!lobby.ready()) {
            if (!viewers.isEmpty()) clear();
            return;
        }
        if (generation != lobby.planGeneration()) install(server, lobby);
        if (booths.isEmpty()) return;
        refresh(server);
        for (var viewer : List.copyOf(viewers.values()))
            if (!available(viewer.owner, viewer.round) || current(viewer.owner) != viewer) remove(viewer.owner);
        var round = router.round();
        for (var observer : server.getPlayerList().getPlayers()) {
            if (viewers.containsKey(observer.getUUID()) || !available(observer, round)) continue;
            viewers.put(observer.getUUID(), new Viewer(observer, round, booths));
        }
        var runes = runes(server.getTickCount());
        for (var viewer : viewers.values()) {
            rebuild(viewer);
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            var eye = viewer.owner.getEyePosition();
            for (int i = 0; i < viewer.stands.size(); i++) {
                var stand = viewer.stands.get(i);
                if (stand.model == null) continue;
                var booth = stand.booth;
                // A new plaque text is only ever a new object: only a change of presence is said again.
                if (stand.plaque.text() != booth.plaque) stand.plaque.say(booth.plaque, DETAIL_LINES, packets::add);
                stand.plaque.approach(eye, packets::add);
                var gaze = booth.selfGaze != null ? booth.selfGaze : HeadTurns.toward(booth.point, EYE, eye, WATCH_RANGE, WATCH_YAW, WATCH_PITCH);
                HeadTurns.turn(stand.model, gaze.yaw(), gaze.pitch(), packets::add);
                var rune = runes.get(i);
                if (rune != null && eye.distanceToSqr(LobbyWorld.position(booth.point).add(0, 1, 0)) <= RUNE_RANGE * RUNE_RANGE) packets.add(rune);
            }
            send(viewer, packets);
        }
    }

    /** A new lobby, or the server's first: who stands where, and a fresh lookup of everybody's latest skin. */
    private void install(MinecraftServer server, LobbyWorld lobby) {
        clear();
        generation = lobby.planGeneration();
        pack = lobby.installation().map(LobbyInstallation::pack).orElse(null);
        seen.clear(); seenOn.clear(); fetched.clear();
        lookups++;
        var next = new ArrayList<Booth>();
        if (pack != null) {
            var plan = lobby.plan();
            for (var function : CreditStands.FUNCTIONS) {
                var points = plan.points(function);
                if (points.isEmpty()) continue;
                // Every stand of a function keeps the room beside it, filled or not.
                var widths = BoothPlaque.lineWidths(points);
                var group = CreditStands.group(function, pack.credits());
                var filled = CreditStands.filled(function, points, pack.credits());
                for (int i = 0; i < filled.size(); i++) {
                    var point = filled.get(i);
                    next.add(new Booth(function, point, widths[points.indexOf(point)], group.get(i), pack.name()));
                }
            }
        }
        booths = List.copyOf(next);
        lookUp(server);
    }

    /**
     * Asks for the latest skin of everyone on a stand who has a UUID, one after another on the credit lookups' own
     * thread ({@link CreditLookup#ask}), each given {@link CreditLookup#EACH_SECONDS}; a skin found is put on at the
     * next tick unless the player has been seen online since. A failure keeps the one the pack recorded.
     */
    private void lookUp(MinecraftServer server) {
        var ids = booths.stream().map(b -> b.credit.id()).filter(Objects::nonNull).distinct().toList();
        var lookup = CreditSkinLookup.of(server);
        if (ids.isEmpty() || lookup == CreditSkinLookup.NONE) return;
        long asked = lookups;
        for (var id : ids) {
            CreditLookup.ask(() -> lookup.find(id), id).thenAccept(found -> found.ifPresent(skin ->
                    server.execute(() -> { if (!closed && asked == lookups) fetched.put(id, skin); })));
        }
    }

    /** Each booth's skin and presence as they are now; a changed skin rebuilds the statue, a changed presence its plaque. */
    private void refresh(MinecraftServer server) {
        for (var booth : booths) {
            var id = booth.credit.id();
            var online = id == null ? null : server.getPlayerList().getPlayer(id);
            if (online != null && seenOn.get(id) != online) {
                seenOn.put(id, online);
                var own = PlayerSkins.sendable(PlayerSkins.of(online));
                if (own != null) seen.put(id, own);
            }
            var skin = PlayerSkins.sendable(id == null ? booth.credit.skin()
                    : seen.getOrDefault(id, fetched.getOrDefault(id, booth.credit.skin())));
            if (booth.profile == null || !Objects.equals(skin, booth.skin)) {
                booth.skin = skin;
                booth.profile = PlayerSkins.profile(booth.shown, booth.credit.account() != null ? booth.credit.account() : booth.credit.name(), skin);
                booth.version++;
            }
            var self = online != null && present(online) ? online : null;
            if (booth.plaque == null || (self != null) != (booth.self != null)) booth.plaque = plaque(booth.function, booth.credit, self != null);
            booth.self = self;
            // The runes go by the distance alone; the head's dead zone right over the statue only keeps the head still.
            booth.selfNear = self != null && self.getEyePosition().distanceToSqr(LobbyWorld.position(booth.point).add(0, EYE, 0)) <= SELF_RANGE * SELF_RANGE;
            HeadTurns.Gaze gaze = null;
            if (booth.selfNear) {
                var toward = HeadTurns.toward(booth.point, EYE, self.getEyePosition(), SELF_RANGE, WATCH_YAW, WATCH_PITCH);
                if (toward.watching()) gaze = toward;
            }
            booth.selfGaze = gaze;
        }
    }

    /**
     * The credited player counts as in camp (design 3.5) while a verified camp body, not observing a round and not an
     * administrator spectating: never while in the round or in the workshop, so a round never gives away where they are.
     */
    private static boolean present(ServerPlayer player) {
        return PlayerProfiles.verifiedLobbyBody(player) && !PlayerProfiles.observing(player) && !PlayerProfiles.isAdministrativeSpectator(player);
    }

    /** The plaque over a credited statue: the name in its role's colour, the role under it, and whether they are in camp. */
    static BoothPlaque.Text plaque(LobbyFunction function, Credit credit, boolean present) {
        var name = Component.literal(credit.name()).withStyle(function == LobbyFunction.AUTHOR_SLOT ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.AQUA);
        var role = Component.literal("本地图" + CreditStands.role(function));
        return present ? BoothPlaque.Text.of(name, role, Component.literal("本人在营地").withStyle(ChatFormatting.GREEN))
                : BoothPlaque.Text.of(name, role);
    }

    /** A written book titled with the lobby's name and signed with the author's, cut to what vanilla holds; no pages. */
    static ItemStack book(String lobby, String author) {
        var stack = new ItemStack(Items.WRITTEN_BOOK);
        stack.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(cut(lobby, WrittenBookContent.TITLE_MAX_LENGTH)),
                firstCodePoints(author, BOOK_AUTHOR), 0, List.of(), true));
        return stack;
    }

    /** At most {@code max} UTF-16 units of {@code text}, never splitting a code point. */
    static String cut(String text, int max) {
        if (text.length() <= max) return text;
        int end = max;
        if (Character.isLowSurrogate(text.charAt(end)) && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    /** At most {@code max} code points of {@code text}. */
    static String firstCodePoints(String text, int max) {
        int count = text.codePointCount(0, text.length());
        return count <= max ? text : text.substring(0, text.offsetByCodePoints(0, max));
    }

    // ---- Runes ---------------------------------------------------------------------------------------------------

    /**
     * This tick's rune of each booth, in the booths' order (null for none): one every {@link #AUTHOR_RUNES} ticks for an
     * author and every {@link #COAUTHOR_RUNES} for a co-author, from a random spot one to two blocks round the statue
     * into the book in its hand, or to the chest of the credited player close by. Every viewer near enough sees the
     * same rune.
     *
     * <p>{@code ParticleTypes.ENCHANT} is vanilla's {@code FlyTowardsPositionParticle}: sent with a count of 0, the
     * client multiplies the offsets by the speed (here 1) into the particle's motion {@code d}
     * ({@code ClientPacketListener.handleParticleEvent}); the particle starts at {@code pos + d} and moves in a straight
     * line to {@code pos} over its life, dipping {@link #RUNE_DIP} blocks lower towards the end (its {@code tick}), as
     * the enchanting table's runes, aimed two blocks over the table, settle on its book. So {@code pos} is
     * {@link #RUNE_DIP} over the end and the offsets are the start less {@code pos}.
     */
    private List<ClientboundLevelParticlesPacket> runes(int tick) {
        var out = new ArrayList<ClientboundLevelParticlesPacket>(booths.size());
        for (var booth : booths) {
            int every = booth.function == LobbyFunction.AUTHOR_SLOT ? AUTHOR_RUNES : COAUTHOR_RUNES;
            out.add(tick % every == 0 ? rune(booth) : null);
        }
        return out;
    }

    private ClientboundLevelParticlesPacket rune(Booth booth) {
        var feet = LobbyWorld.position(booth.point);
        Vec3 end;
        if (booth.selfNear) end = booth.self.position().add(0, booth.self.getBbHeight() * .7, 0);
        else {
            double yaw = Math.toRadians(booth.point.yaw());
            // Facing yaw, forward is (-sin, cos) and the right hand is (-cos, -sin).
            end = feet.add(-Math.cos(yaw) * HAND_RIGHT - Math.sin(yaw) * HAND_FORWARD, HAND_UP, -Math.sin(yaw) * HAND_RIGHT + Math.cos(yaw) * HAND_FORWARD);
        }
        double angle = random.nextDouble() * Math.PI * 2, reach = 1 + random.nextDouble();
        var start = feet.add(Math.cos(angle) * reach, .4 + random.nextDouble() * 1.6, Math.sin(angle) * reach);
        var aim = end.add(0, RUNE_DIP, 0);
        return new ClientboundLevelParticlesPacket(ParticleTypes.ENCHANT, false, false, aim.x, aim.y, aim.z,
                (float) (start.x - aim.x), (float) (start.y - aim.y), (float) (start.z - aim.z), 1, 0);
    }

    // ---- The statues for each viewer -----------------------------------------------------------------------------

    /** Brings a few of the viewer's stands to their booth's latest look, in one bundle. */
    private void rebuild(Viewer viewer) {
        var level = viewer.owner.level();
        var removed = new ArrayList<Integer>();
        List<Packet<? super ClientGamePacketListener>> added = new ArrayList<>();
        int budget = REBUILDS_PER_TICK;
        for (int i = 0; i < viewer.stands.size() && budget > 0; i++) {
            var stand = viewer.stands.get(i);
            var booth = stand.booth;
            if (stand.version == booth.version) continue;
            budget--;
            stand.ids().forEach(removed::add);
            stand.model = CampMannequins.statue(level, booth.point, 0, booth.profile, booth.gear);
            stand.plaque = BoothPlaque.over(level, booth.point, booth.lineWidth, booth.plaque, DETAIL_LINES, viewer.owner.getEyePosition());
            CampMannequins.spawn(stand.model, added::add);
            stand.plaque.spawn(added::add);
            stand.version = booth.version;
        }
        if (removed.isEmpty() && added.isEmpty()) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        if (!removed.isEmpty()) packets.add(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
        packets.addAll(added);
        send(viewer, packets);
    }

    private static void send(Viewer viewer, List<Packet<? super ClientGamePacketListener>> packets) {
        for (int from = 0; from < packets.size(); from += BUNDLE_LIMIT)
            viewer.connection.send(new ClientboundBundlePacket(packets.subList(from, Math.min(packets.size(), from + BUNDLE_LIMIT))));
    }

    /**
     * The packets that bring a client that has only the server's own state to what {@code observer}'s client is shown
     * of the credit stands right now, none of which the world holds: each statue this exact connection shows, as it
     * was built and turned ({@link CampMannequins#pairing}), and its plaque as the viewer reads it now. The runes are
     * left out: each lasts under two seconds. Empty while this connection shows none. Server thread; it only reads,
     * and sends nothing.
     */
    public List<Packet<?>> restatement(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        if (viewer == null) return List.of();
        var packets = new ArrayList<Packet<?>>();
        for (var stand : viewer.stands) if (stand.model != null) {
            CampMannequins.pairing(stand.model, packets::add);
            stand.plaque.pairing(packets::add);
        }
        return packets;
    }

    /** Right-clicking a statue opens the lobby's introduction. */
    LobbyInteractions.Result click(ServerPlayer observer, ServerboundInteractPacket packet) {
        var viewer = current(observer);
        if (viewer == null) return LobbyInteractions.Result.UNREGISTERED;
        var stand = viewer.stands.stream().filter(s -> s.model != null && s.model.getId() == packet.entityId()).findFirst().orElse(null);
        if (stand == null) return LobbyInteractions.Result.UNREGISTERED;
        var result = router.validate(observer, viewer.round, LobbyContext.HISTORY, stand.model.position().add(0, 1, 0));
        var hit = packet.location();
        if (result == LobbyInteractions.Result.ACCEPTED && (packet.hand() != InteractionHand.MAIN_HAND
                || hit != null && (!Double.isFinite(hit.lengthSqr()) || hit.lengthSqr() > 9)))
            result = LobbyInteractions.Result.INPUT;
        if (result == LobbyInteractions.Result.ACCEPTED && pack != null)
            observer.connection.send(new ClientboundShowDialogPacket(Holder.direct(introduction(pack))));
        return result;
    }

    /** A left click on a statue does nothing, and nothing else sees it. */
    LobbyInteractions.Result attack(ServerPlayer observer, int entityId) {
        var viewer = current(observer);
        if (viewer == null || viewer.stands.stream().noneMatch(s -> s.model != null && s.model.getId() == entityId))
            return LobbyInteractions.Result.UNREGISTERED;
        return LobbyInteractions.Result.ACCEPTED;
    }

    /**
     * The lobby's introduction (design 3.6), a notice closed by its button or Esc: the name as its title, then the
     * version, the authors, the co-authors when there are any and the description when there is one.
     */
    static NoticeDialog introduction(LobbyInstallation.Pack pack) {
        var title = Component.literal(pack.name());
        var body = Component.empty().append(Component.literal("版本 v" + pack.version()).withStyle(ChatFormatting.GRAY));
        var credits = pack.credits();
        if (!credits.authors().isEmpty()) body.append("\n").append(Component.literal("作者：" + names(credits.authors())));
        if (!credits.coauthors().isEmpty()) body.append("\n").append(Component.literal("共同作者：" + names(credits.coauthors())));
        var description = pack.look().description();
        if (description != null) body.append("\n\n").append(Component.literal(description));
        var common = new CommonDialogData(title, Optional.of(title), true, false, DialogAction.CLOSE,
                List.of(new PlainMessage(body, 250)), List.of());
        return new NoticeDialog(common, new ActionButton(new CommonButtonData(Component.literal("关闭"), 150), Optional.empty()));
    }

    private static String names(List<Credit> credits) { return String.join("、", credits.stream().map(Credit::name).toList()); }

    /** Any verified camp body sees the stands, like the archive; an administrator spectating does not. */
    private boolean available(ServerPlayer observer, UUID round) {
        return router.validate(observer, round, LobbyContext.HISTORY, observer.getEyePosition()) == LobbyInteractions.Result.ACCEPTED;
    }

    /** This exact connection's statues, as long as no respawn packet since they spawned may have dropped them. */
    private Viewer current(ServerPlayer observer) {
        var viewer = viewers.get(observer.getUUID());
        return viewer != null && viewer.owner == observer && viewer.connection == observer.connection
                && viewer.epoch == ClientLevelLoad.epoch(observer) ? viewer : null;
    }

    void remove(ServerPlayer observer) {
        router.requireThread();
        var viewer = viewers.get(observer.getUUID());
        if (viewer == null || viewer.owner != observer) return;
        viewers.remove(observer.getUUID());
        if (viewer.connection == observer.connection && viewer.connection.isAcceptingMessages() && LobbyWorld.isLobby(observer.level())) {
            var ids = viewer.stands.stream().flatMapToInt(Stand::ids).toArray();
            if (ids.length > 0) viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    /** Takes every statue down; the booths stay, so they come back next tick for whoever may see them. */
    void clear() { router.requireThread(); for (var viewer : List.copyOf(viewers.values())) remove(viewer.owner); }

    /** The interaction service is closing: statues go, and a lookup still running is ignored when it answers. */
    void close() { clear(); closed = true; }
}
