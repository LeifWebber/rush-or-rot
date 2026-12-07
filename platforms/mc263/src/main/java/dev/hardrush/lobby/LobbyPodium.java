package dev.hardrush.lobby;

import com.mojang.datafixers.util.Pair;
import com.mojang.math.Transformation;
import dev.hardrush.core.lobby.LobbyHints;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.record.ChampionStand;
import dev.hardrush.notice.Notices;
import dev.hardrush.record.ItemLooks;
import dev.hardrush.record.PlayerSkins;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.world.mixin.BlockDisplayAccessor;
import dev.hardrush.world.mixin.DisplayAccessor;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.TeamColor;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The camp's podiums (颁奖台): the reigning champion's model on every {@link LobbyFunction#PODIUM} point, sent to each
 * camp viewer as packets and never added to the lobby world, in every phase of the round, under a {@link BoothPlaque}
 * with the champion's name and, close by, their record. Before anyone has won, a dragon egg waits there under
 * "虚位以待".
 *
 * <p>The model stands still, chin up, facing the point's way, and wears the reigning champion's gold outline like the
 * champion in person does ({@link CampHonourDisplay}): the glow bit on the model and a packet-only gold team holding
 * only this viewer's models, taken back with them. {@link CampCrowning} strikes the podiums when the champion first
 * comes back to camp.
 *
 * <p>The champion is read once for the whole server and kept: when the session opens, after a round's result is
 * committed and after the records are corrected ({@link LobbyInteractions#recordsChanged}). A read the session refuses (busy, or
 * not open) is tried again a few seconds later. A new champion, name or skin rebuilds every viewer's models; a new
 * plaque or outfit for the same body is sent in place.
 */
public final class LobbyPodium extends PacketBooth<LobbyPodium.PodiumStand, LobbyPodium.PodiumViewer> {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-lobby");
    /** A refused or failed read of the champion is tried again after this long. */
    private static final int RETRY_TICKS = 100;
    /** The champion's head is raised this far above level (a player's pitch: negative looks up). */
    public static final float CHIN_UP = -10;
    /** Packet-only teams colouring each viewer's champion models gold; kept apart from the camp's other teams. */
    public static final String TEAM_PREFIX = "hardrush_podium_";
    /** The "虚位以待" plaque floats just over the egg. */
    private static final double LABEL_HEIGHT = 1.35;
    /** A podium's plaque keeps room for one line under the name: the champion's record, or who will stand there. */
    private static final int DETAIL_LINES = 1;
    private static final BoothPlaque.Text WAITING = new BoothPlaque.Text(
            List.of(BoothPlaque.Line.of(Component.literal("虚位以待").withStyle(ChatFormatting.GOLD))),
            List.of(new BoothPlaque.Line(List.of(Component.literal("第一个屠龙通关的人").withStyle(ChatFormatting.GRAY),
                    Component.literal("将站上颁奖台").withStyle(ChatFormatting.GRAY)), "")));
    private static final List<EquipmentSlot> SLOTS = CampMannequins.SLOTS;

    /** The champion as the models show it, decoded once per change and copied for each viewer. */
    private record Crowned(ChampionStand stand, ResolvableProfile profile, BoothPlaque.Text plaque, List<ItemStack> gear) {
        /** Same player, name and skin: the model can stay and only change what it says and wears. */
        boolean sameBody(Crowned other) {
            var a = stand.champion(); var b = other.stand.champion();
            return a.playerId().equals(b.playerId()) && a.playerName().equals(b.playerName()) && Objects.equals(a.skin(), b.skin());
        }
    }
    /** What one podium point shows one viewer: the champion's model, or the egg; either under its plaque. */
    static final class PodiumStand extends PacketBooth.Stand {
        Display.BlockDisplay egg;
        PodiumStand(Point point, int lineWidth) { super(point, lineWidth); }
        @Override Stream<Entity> entities() {
            return Stream.of(model, egg, plaque == null ? null : plaque.entity()).filter(Objects::nonNull);
        }
        /** Any entity of the podium: the champion, the egg or the plaque. */
        @Override boolean struck(int entityId) { return ids().anyMatch(id -> id == entityId); }
        @Override void forget() { super.forget(); egg = null; }
    }
    /**
     * One viewer's podiums, all brought to the kept champion at once ({@link #refresh}): a podium has few points, and the
     * same champion in a new outfit is restyled in place rather than rebuilt.
     */
    static final class PodiumViewer extends PacketBooth.Viewer<PodiumStand> {
        /** The team colouring this viewer's champion models gold, while there are any. */
        PlayerTeam goldTeam;
        Crowned shown;
        long version;
        PodiumViewer(ServerPlayer owner, UUID round, List<PodiumStand> stands) { super(owner, round, stands); }
        /** Entities disappear on dimension changes; teams live on the connection's scoreboard until taken back. */
        @Override void departing() { ungild(this, connection::send); }
    }

    private final Supplier<CompletionStage<Optional<ChampionStand>>> production;
    private Supplier<CompletionStage<Optional<ChampionStand>>> source;
    /** Whether the champion has been read at least once; nothing is shown before. */
    private boolean known;
    private Crowned crowned;
    /** Bumped whenever {@link #crowned} changes, so each viewer catches up once. */
    private long version;
    /** Bumped by every {@link #reload}; {@link #fetched} is the request the kept champion answers. */
    private long wanted = 1, fetched;
    private boolean reading;
    private int retryAt;

    LobbyPodium(LobbyInteractions router, Supplier<CompletionStage<Optional<ChampionStand>>> source) {
        super(router);
        production = Objects.requireNonNull(source); this.source = production;
    }

    /** The champion may have changed: read again on the next tick, and show any change to every viewer. */
    public void reload() { router.requireThread(); wanted++; retryAt = 0; }

    /** Test seam: where the champion is read from; {@code null} restores the round session. Reads it again. */
    public void useSource(Supplier<CompletionStage<Optional<ChampionStand>>> replacement) {
        router.requireThread();
        source = replacement == null ? production : replacement;
        reload();
    }

    /** Every podium entity this exact connection currently shows, in no particular order; empty when it shows none. */
    public List<Integer> view(ServerPlayer observer) { return entities(observer); }

    /** After the models, as live ({@link #dress}): a client finds an entity's team by its UUID when it draws it. */
    @Override
    void restateAfter(PodiumViewer viewer, Consumer<Packet<?>> out) {
        if (viewer.goldTeam != null) out.accept(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(viewer.goldTeam, true));
    }

    @Override
    void tick(MinecraftServer server) {
        router.requireThread();
        var lobby = LobbyWorld.open(server);
        var points = lobby.ready() ? lobby.plan().points(LobbyFunction.PODIUM) : List.<Point>of();
        // A pack without a podium never reads the champion; installing one that has reads it then.
        if (!points.isEmpty()) read(server);
        // A display the client may have dropped is rebuilt below with fresh IDs, in this same tick.
        if (points.isEmpty()) clear(); else prune();
        if (points.isEmpty() || !known) return;
        boolean hint = server.getTickCount() % 5 == 0;
        for (var viewer : viewers()) {
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            if (viewer.version != version) refresh(viewer, packets::add);
            var eye = viewer.owner.getEyePosition();
            for (var stand : viewer.stands) if (stand.plaque != null) stand.plaque.approach(eye, packets::add);
            packets.forEach(viewer.connection::send);
            if (hint) aimedChampion(viewer).ifPresent(stand -> router.hints(viewer.owner).offer("podium", LobbyHints.Priority.TARGET,
                    Notices.key(stand.champion().playerName()) + " · " + stand.cardHint(), System.nanoTime() / 1_000_000 + 300));
        }
        admit(server, (observer, round) -> {
            var widths = BoothPlaque.lineWidths(points);
            return new PodiumViewer(observer, round, IntStream.range(0, points.size()).mapToObj(i -> new PodiumStand(points.get(i), widths[i])).toList());
        }, viewer -> dress(viewer, viewer.connection::send));
    }

    /** Starts a read of the champion when one is due and none is running. */
    private void read(MinecraftServer server) {
        if (reading || fetched == wanted || server.getTickCount() < retryAt) return;
        reading = true;
        long asked = wanted;
        CompletionStage<Optional<ChampionStand>> pending;
        try { pending = source.get(); }
        catch (RuntimeException error) { pending = java.util.concurrent.CompletableFuture.failedFuture(error); }
        pending.whenComplete((value, error) -> {
            Runnable answer = () -> {
                if (closed) return;
                reading = false;
                if (error != null) {
                    LOGGER.debug("The podium could not read the champion yet", error);
                    retryAt = server.getTickCount() + RETRY_TICKS;
                    return;
                }
                if (asked == wanted) fetched = asked;
                keep(server, value);
            };
            if (server.isSameThread()) answer.run(); else server.execute(answer);
        });
    }

    private void keep(MinecraftServer server, Optional<ChampionStand> value) {
        var stand = value.orElse(null);
        if (known && (crowned == null ? stand == null : crowned.stand.equals(stand))) return;
        known = true;
        crowned = stand == null ? null : crown(server, stand);
        version++;
    }

    private static Crowned crown(MinecraftServer server, ChampionStand stand) {
        var champion = stand.champion();
        var gear = stand.wear().stream().map(text -> ItemLooks.decode(text, server.registryAccess())).toList();
        return new Crowned(stand, PlayerSkins.profile(champion.playerId(), champion.playerName(), champion.skin()),
                plaque(champion.playerName(), stand), gear);
    }

    /**
     * The champion's plaque: from afar the name and, once they have held the title, the defences under it; close by the
     * round and the time.
     */
    private static BoothPlaque.Text plaque(String name, ChampionStand stand) {
        var headline = new ArrayList<>(List.of(BoothPlaque.Line.of(Component.literal(name).withStyle(ChatFormatting.GOLD))));
        stand.defended().ifPresent(held -> headline.add(BoothPlaque.Line.of(Component.literal(held).withStyle(ChatFormatting.GOLD))));
        return new BoothPlaque.Text(headline,
                List.of(BoothPlaque.Line.dotted(stand.record().stream().map(phrase -> (Component) Component.literal(phrase)).toList())));
    }

    /** Brings a viewer to the kept champion: what changed in place for the same body, everything anew otherwise. */
    private void refresh(PodiumViewer viewer, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var before = viewer.shown;
        if (before != null && crowned != null && before.sameBody(crowned)) {
            for (var stand : viewer.stands) {
                restyle(stand.model, before, crowned, send);
                stand.plaque.say(crowned.plaque, DETAIL_LINES, send);
            }
            viewer.shown = crowned;
            viewer.version = version;
            return;
        }
        var ids = viewer.ids().toArray();
        if (ids.length > 0) send.accept(new ClientboundRemoveEntitiesPacket(ids));
        ungild(viewer, send);
        for (var stand : viewer.stands) stand.forget();
        dress(viewer, send);
    }

    /** Spawns every stand of a viewer as the kept champion, or the egg when there is none. */
    private void dress(PodiumViewer viewer, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var level = viewer.owner.level();
        var eye = viewer.owner.getEyePosition();
        for (var stand : viewer.stands) {
            var at = LobbyWorld.position(stand.point);
            if (crowned != null) {
                stand.model = CampMannequins.statue(level, stand.point, CHIN_UP, crowned.profile, crowned.gear);
                stand.model.setGlowingTag(true);
                stand.plaque = BoothPlaque.over(level, stand.point, stand.lineWidth, crowned.plaque, DETAIL_LINES, eye);
            } else {
                var egg = new Display.BlockDisplay(EntityTypes.BLOCK_DISPLAY, level);
                CampMannequins.claim(egg);
                egg.setPos(at);
                ((BlockDisplayAccessor) egg).hardrush$setBlockState(Blocks.DRAGON_EGG.defaultBlockState());
                // A block display draws its block from the entity's position as corner; this centres the egg on the point.
                ((DisplayAccessor) egg).hardrush$setTransformation(new Transformation(new Vector3f(-.5f, 0, -.5f),
                        new Quaternionf(), new Vector3f(1, 1, 1), new Quaternionf()));
                stand.egg = egg;
                stand.plaque = new BoothPlaque(level, at.add(0, LABEL_HEIGHT, 0), stand.lineWidth, WAITING, DETAIL_LINES, eye);
            }
            stand.entities().forEach(entity -> CampMannequins.spawn(entity, send));
        }
        gild(viewer, send);
        viewer.shown = crowned;
        viewer.version = version;
    }

    /** The same champion in a new outfit: sends only the slots that changed. Their plaque is said anew by the caller. */
    private static void restyle(Mannequin model, Crowned before, Crowned after, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var changed = new ArrayList<Pair<EquipmentSlot, ItemStack>>();
        for (int i = 0; i < SLOTS.size(); i++) {
            if (ItemStack.matches(before.gear.get(i), after.gear.get(i))) continue;
            model.setItemSlot(SLOTS.get(i), after.gear.get(i).copy());
            changed.add(Pair.of(SLOTS.get(i), after.gear.get(i).copy()));
        }
        if (!changed.isEmpty()) send.accept(new ClientboundSetEquipmentPacket(model.getId(), changed));
    }

    /**
     * Colours the viewer's champion models gold: the glow bit is already on them, and a native client draws an outline
     * in the colour of the team the entity's UUID is in. One team per viewer, named after one of its own fresh IDs.
     */
    private static void gild(PodiumViewer viewer, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var models = viewer.stands.stream().map(stand -> stand.model).filter(Objects::nonNull).toList();
        if (models.isEmpty()) return;
        var scoreboard = new Scoreboard();
        var team = scoreboard.addPlayerTeam(TEAM_PREFIX + models.getFirst().getId());
        team.setColor(Optional.of(TeamColor.GOLD));
        for (var model : models) scoreboard.addPlayerToTeam(model.getStringUUID(), team);
        send.accept(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
        viewer.goldTeam = team;
    }

    private static void ungild(PodiumViewer viewer, Consumer<Packet<? super ClientGamePacketListener>> send) {
        if (viewer.goldTeam == null) return;
        send.accept(ClientboundSetPlayerTeamPacket.createRemovePacket(viewer.goldTeam));
        viewer.goldTeam = null;
    }

    /** The champion whose model the viewer's crosshair is on, within reach. */
    private Optional<ChampionStand> aimedChampion(PodiumViewer viewer) {
        if (crowned == null) return Optional.empty();
        return aimed(viewer).isPresent() ? Optional.of(crowned.stand) : Optional.empty();
    }

    /** Right-clicking the champion opens the card of the round they won; the egg and its label take no clicks. */
    @Override
    void open(ServerPlayer observer, PodiumViewer viewer, PodiumStand stand) {
        if (viewer.shown != null) dev.hardrush.record.RecordDesk.openCard(observer, viewer.shown.stand.champion().round().roundId());
    }
}
