package dev.hardrush.lobby;

import dev.hardrush.core.lobby.ArchiveLineup;
import dev.hardrush.core.lobby.ArchivePacing;
import dev.hardrush.core.lobby.ArchivePages;
import dev.hardrush.core.lobby.LobbyContext;
import dev.hardrush.core.lobby.LobbyHints;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.record.ArchiveRound;
import dev.hardrush.core.record.LeaderboardEntry;
import net.minecraft.server.dialog.MultiActionDialog;
import dev.hardrush.core.record.RoundListing;
import dev.hardrush.core.record.Season;
import dev.hardrush.dialog.DialogClicks;
import dev.hardrush.notice.Notices;
import dev.hardrush.player.ClientLevelLoad;
import dev.hardrush.record.ArchiveIndexPages;
import dev.hardrush.record.ItemLooks;
import dev.hardrush.record.PlayerSkins;
import dev.hardrush.record.RecordDesk;
import dev.hardrush.world.LobbyWorld;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.IntStream;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The camp's archive (档案区, issue #131): a statue on every {@link LobbyFunction#ARCHIVE_SLOT} stand, all showing one
 * page for the whole camp. The default page is the head of the fastest-clear board; {@code archive_prev} and
 * {@code archive_next} turn it round by round ({@link ArchivePages}), {@code archive_index} opens the list of rounds,
 * and the {@code archive_title} slots say what is on show. Thirty seconds without use bring the board back.
 * Who stands where, and what the title says, is {@link ArchiveLineup}'s.
 *
 * <p>The page is kept once for the server, never per connection: a turn by anyone changes every viewer's statues. They
 * are packets only, never in the world, sent to every verified camp body (the same availability as the podium) and
 * rebuilt a few stands per viewer each tick, so a page of sixty stands does not land on a client at once. A pack
 * without any stand never reads the records.
 *
 * <p>Right-clicking a statue opens that player's career at the record desk; a left click is swallowed.
 *
 * <p>Round list click paths under {@code hardrush:archive/}: {@code index/<page>}, {@code show/<sequence>},
 * {@code board}, {@code roster/<round>}, {@code seasons}, {@code season/<number>/<page>} and {@code close}. Every click
 * is checked again.
 */
public final class LobbyArchive {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-lobby");
    static final String ACTIONS = ArchiveIndexPages.ACTIONS;
    /** A refused or failed read of the page on show is tried again after this long. */
    private static final int RETRY_TICKS = 100;
    /** Stands rebuilt for one viewer per tick: a page of sixty reaches a client in eight ticks. */
    static final int REBUILDS_PER_TICK = 8;
    /** A native client rejects a bundle above 4096 packets. */
    private static final int BUNDLE_LIMIT = 4000;
    private static final int MAX_PAGE = 10_000;
    /** A statue's plaque keeps room for its one line of record under the name. */
    private static final int DETAIL_LINES = 1;

    static { DialogClicks.register(ACTIONS, LobbyArchive::clicked); }

    /** Where the archive reads the records from; every read may fail while the records cannot be read. */
    public interface Source {
        /** The head of the fastest-clear board, at most {@code limit} places. */
        CompletionStage<List<LeaderboardEntry>> fastest(int limit);
        /** The settled round {@code seek} finds, with all its participants; empty when none does. */
        CompletionStage<Optional<ArchiveRound>> round(ArchivePages.Seek seek);
        /** A page of settled rounds, the latest first. */
        CompletionStage<List<RoundListing>> rounds(int limit, int offset);
        /** The seasons before the one in play, latest first. */
        CompletionStage<List<Season>> pastSeasons();
        /** The head of {@code season}'s fastest-clear board, at most {@code limit} places. */
        CompletionStage<List<LeaderboardEntry>> fastest(int season, int limit);
        /** A page of {@code season}'s settled rounds, the latest first. */
        CompletionStage<List<RoundListing>> rounds(int season, int limit, int offset);
    }

    /** One figure, decoded once per page and copied for every viewer. */
    private record Statue(ArchiveLineup.Figure figure, ResolvableProfile profile, BoothPlaque.Text plaque, List<ItemStack> gear) {}
    /** The page on show: what the records said, decoded; {@code round} is the round's ID on a round's page. */
    private record Shown(ArchiveLineup.Lineup lineup, Optional<UUID> round, List<Statue> statues) {}
    /** A page as read, before decoding: the lineup, and the round's ID on a round's page. */
    private record Loaded(ArchiveLineup.Lineup lineup, Optional<UUID> round) {}
    /** Why a page is being read: what to do when it arrives. */
    private enum Cause { REREAD, TURN, JUMP, IDLE }

    private static final class Stand {
        final Point point;
        /** The line width of this stand's plaque: the room beside it. */
        final int lineWidth;
        Mannequin model;
        BoothPlaque plaque;
        Statue statue;
        /** The page version this stand shows; -1 before its first build. */
        long version = -1;
        /** A turn is on its way to this stand: its rebuild carries a puff of smoke. */
        boolean smoke;
        Stand(Point point, int lineWidth) { this.point = point; this.lineWidth = lineWidth; }
        IntStream ids() { return model == null ? IntStream.empty() : IntStream.of(model.getId(), plaque.id()); }
    }
    private static final class Viewer {
        final ServerPlayer owner;
        final ServerGamePacketListenerImpl connection;
        /** The client level the statues were spawned into; see {@link ClientLevelLoad#hardrush$levelEpoch()}. */
        final int epoch;
        final UUID round;
        final List<Stand> stands = new ArrayList<>();
        Viewer(ServerPlayer owner, UUID round, List<Point> points) {
            this.owner = owner; connection = owner.connection; epoch = ClientLevelLoad.epoch(owner); this.round = round;
            var widths = BoothPlaque.lineWidths(points);
            for (int i = 0; i < points.size(); i++) stands.add(new Stand(points.get(i), widths[i]));
        }
    }

    private final LobbyInteractions router;
    private final Source production;
    private Source source;
    private final Map<UUID, Viewer> viewers = new HashMap<>();
    /** The plan's stands in fill order, and the lobby generation they were read from. */
    private List<Point> stands = List.of();
    private int generation = -1;
    private ArchivePages.Page page = ArchivePages.FASTEST;
    private Shown shown;
    /** Bumped whenever {@link #shown} changes, so each stand of each viewer is rebuilt once. */
    private long version;
    private final ArchivePacing pacing = new ArchivePacing();
    /** Bumped by every {@link #reload}; {@link #fetched} is the request the page on show answers. */
    private long wanted = 1, fetched;
    private boolean reading;
    private int retryAt;
    /** Round list requests in flight, one per connection. */
    private final Map<UUID, Object> listing = new HashMap<>();
    private boolean closed;

    LobbyArchive(LobbyInteractions router, Source source) {
        this.router = router; production = Objects.requireNonNull(source); this.source = production;
    }

    /** The records changed: read the page on show again, and show any change to every viewer. */
    public void reload() { router.requireThread(); wanted++; retryAt = 0; }

    /** Test seam: where the archive reads from; {@code null} restores the round session. Shows the board again. */
    public void useSource(Source replacement) {
        router.requireThread();
        source = replacement == null ? production : replacement;
        page = ArchivePages.FASTEST;
        reload();
    }

    /** The page the stands show now; the board until the first read. */
    public ArchivePages.Page page() { router.requireThread(); return shown == null ? ArchivePages.FASTEST : shown.lineup.page(); }

    /** The stands in fill order; empty without an installed archive. */
    public List<Point> stands() { router.requireThread(); return stands; }

    /** Whether this lobby has an archive at all: at least one stand. */
    public boolean active() { router.requireThread(); return !stands.isEmpty(); }

    /** What the title slots read now; empty before the first page. */
    public Optional<ArchiveLineup.Title> title() { router.requireThread(); return Optional.ofNullable(shown).map(s -> s.lineup.title()); }

    /**
     * Who this exact connection sees on each stand, in fill order (an empty stand is empty), once its statues have all
     * caught up with the page on show; empty while they are still being sent.
     */
    public Optional<List<Optional<UUID>>> standing(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        if (viewer == null || shown == null || viewer.stands.stream().anyMatch(stand -> stand.version != version)) return Optional.empty();
        return Optional.of(viewer.stands.stream().map(stand -> Optional.ofNullable(stand.statue).map(s -> s.figure.playerId())).toList());
    }

    /** Every statue entity this exact connection currently shows, in fill order. */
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

    // ---- The shared page -----------------------------------------------------------------------------------------

    void tick(MinecraftServer server) {
        router.requireThread();
        var lobby = LobbyWorld.open(server);
        var points = lobby.ready() ? lobby.plan().points(LobbyFunction.ARCHIVE_SLOT) : List.<Point>of();
        if (points.isEmpty()) {
            // A pack without stands has no archive: nothing is read and nothing shown.
            if (!viewers.isEmpty()) clear();
            stands = List.of();
            return;
        }
        if (generation != lobby.planGeneration() || stands.isEmpty()) {
            clear();
            generation = lobby.planGeneration();
            stands = lobby.plan().archiveStands();
            wanted++; retryAt = 0;
        }
        int tick = server.getTickCount();
        // Idle stays true until the board is on show, so a failed return is tried again once retryAt has passed.
        if (!reading && tick >= retryAt && pacing.idle(tick, page() instanceof ArchivePages.Fastest))
            read(server, board(), Cause.IDLE, null, null);
        if (!reading && fetched != wanted && tick >= retryAt) {
            var seek = ArchivePages.reread(page);
            read(server, seek.isPresent() ? round(seek.get()) : board(), Cause.REREAD, null, null);
        }
        if (shown == null) return;
        // The title is set every tick: a newly installed lobby forgets its texts, and an unchanged one costs nothing.
        lobby.archiveTitle(shown.lineup.title().sign(), shown.lineup.title().display());
        for (var viewer : List.copyOf(viewers.values()))
            if (!available(viewer.owner, viewer.round) || current(viewer.owner) != viewer) remove(viewer.owner);
        var round = router.round();
        for (var observer : server.getPlayerList().getPlayers()) {
            if (viewers.containsKey(observer.getUUID()) || !available(observer, round)) continue;
            viewers.put(observer.getUUID(), new Viewer(observer, round, stands));
        }
        boolean hint = tick % 5 == 0;
        for (var viewer : viewers.values()) {
            rebuild(viewer);
            var eye = viewer.owner.getEyePosition();
            for (var stand : viewer.stands) if (stand.plaque != null) stand.plaque.approach(eye, viewer.connection::send);
            if (hint) aimed(viewer).ifPresent(statue -> router.hints(viewer.owner).offer("archive", LobbyHints.Priority.TARGET,
                    Notices.key(statue.figure.name()) + " · 右键查看生涯", System.nanoTime() / 1_000_000 + 300));
        }
    }

    /** The board's head, as many places as there are stands. */
    private CompletionStage<Optional<Loaded>> board() {
        int count = stands.size();
        return attempt(() -> source.fastest(count)).thenApply(rows -> Optional.of(new Loaded(ArchiveLineup.board(rows, count), Optional.empty())));
    }

    /** The round {@code seek} finds on the stands; empty when there is none. */
    private CompletionStage<Optional<Loaded>> round(ArchivePages.Seek seek) {
        int count = stands.size();
        return attempt(() -> source.round(seek)).thenApply(found -> found.map(data ->
                new Loaded(ArchiveLineup.round(data, count), Optional.of(data.round().roundId()))));
    }

    /** A read that never started counts as a failed one. */
    private static <T> CompletionStage<T> attempt(java.util.function.Supplier<CompletionStage<T>> read) {
        try { return read.get(); }
        catch (RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }

    /**
     * Reads a page and, when it arrives, shows it to everyone. An empty answer is the end of the line for a turn, a
     * missing round for a jump, and a vanished round (the board instead) for a reread.
     */
    private void read(MinecraftServer server, CompletionStage<Optional<Loaded>> pending, Cause cause, ServerPlayer clicker, Vec3 at) {
        reading = true;
        long asked = wanted;
        pending.whenComplete((value, error) -> {
            Runnable answer = () -> {
                if (closed) return;
                reading = false;
                if (error != null) {
                    LOGGER.debug("The archive could not read its page yet", error);
                    if (cause == Cause.REREAD || cause == Cause.IDLE) retryAt = server.getTickCount() + RETRY_TICKS;
                    else if (clicker != null) Notices.refuse(clicker, "档案暂时查不到记录，稍后再试");
                    return;
                }
                if (value.isEmpty()) {
                    switch (cause) {
                        case TURN -> end(clicker);
                        case JUMP -> { if (clicker != null) Notices.refuse(clicker, "这一轮没有记录"); }
                        // The round on show is gone from the records: the board takes its place.
                        case REREAD, IDLE -> { page = ArchivePages.FASTEST; wanted++; }
                    }
                    return;
                }
                // Any fresh page answers the records as they were asked; a reload or a new lobby since asks again.
                if (asked == wanted) fetched = asked;
                keep(server, value.get(), cause != Cause.REREAD);
                if (cause == Cause.TURN || cause == Cause.JUMP) turned(clicker, at);
            };
            if (server.isSameThread()) answer.run(); else server.execute(answer);
        });
    }

    /** Decodes and keeps a page; a turn shows even an identical page anew, with its puffs of smoke. */
    private void keep(MinecraftServer server, Loaded loaded, boolean turned) {
        var lineup = loaded.lineup();
        page = lineup.page();
        if (!turned && shown != null && shown.lineup.equals(lineup)) return;
        var registries = server.registryAccess();
        var statues = lineup.figures().stream().map(figure -> new Statue(figure,
                PlayerSkins.profile(figure.playerId(), figure.name(), figure.skin()),
                new BoothPlaque.Text(List.of(BoothPlaque.Line.of(Component.literal(figure.name()).withStyle(ChatFormatting.GOLD))),
                        List.of(BoothPlaque.Line.dotted(figure.subtitle().stream().map(phrase -> (Component) Component.literal(phrase)).toList()))),
                figure.wear().stream().map(text -> ItemLooks.decode(text, registries)).toList())).toList();
        shown = new Shown(lineup, loaded.round(), statues);
        version++;
        if (turned) for (var viewer : viewers.values()) for (var stand : viewer.stands) stand.smoke = true;
    }

    // ---- Turning -------------------------------------------------------------------------------------------------

    /** A paging button: one round further back or forward for everyone, unless a turn just happened. */
    void turn(ServerPlayer player, ArchivePages.Direction direction, Vec3 at) {
        router.requireThread();
        var server = player.level().getServer();
        if (stands.isEmpty() || shown == null || reading || !pacing.turn(server.getTickCount())) return;
        var from = page;
        var seek = ArchivePages.seek(from, direction);
        if (seek.isEmpty()) { end(player); return; }
        CompletionStage<Optional<Loaded>> pending = round(seek.get()).thenCompose(found -> found.isPresent()
                || ArchivePages.withoutRound(from, direction).isEmpty() ? CompletableFuture.completedFuture(found) : board());
        read(server, pending, Cause.TURN, player, at);
    }

    /** The round list's pick: that round on every stand. */
    private void jump(ServerPlayer player, long sequence) {
        var server = player.level().getServer();
        if (reading || !pacing.turn(server.getTickCount())) { Notices.refuse(player, "档案正在翻页，稍后再试"); return; }
        read(server, round(ArchivePages.Seek.at(sequence)), Cause.JUMP, player, null);
    }

    private void jumpToBoard(ServerPlayer player) {
        var server = player.level().getServer();
        if (reading || !pacing.turn(server.getTickCount())) { Notices.refuse(player, "档案正在翻页，稍后再试"); return; }
        read(server, board(), Cause.JUMP, player, null);
    }

    /** The page turned: the sound of a page where the click was, for everyone near it. */
    private static void turned(ServerPlayer clicker, Vec3 at) {
        if (clicker == null || !clicker.connection.isAcceptingMessages()) return;
        var where = at != null ? at : clicker.position();
        clicker.level().playSound(null, where.x, where.y, where.z, SoundEvents.BOOK_PAGE_TURN, SoundSource.BLOCKS, 1f, 1f);
    }

    /** No page further this way: a dull note for the one who clicked. */
    private static void end(ServerPlayer clicker) {
        if (clicker == null || !clicker.connection.isAcceptingMessages()) return;
        clicker.connection.send(new ClientboundSoundPacket(SoundEvents.NOTE_BLOCK_BASS, SoundSource.BLOCKS,
                clicker.getX(), clicker.getY(), clicker.getZ(), .6f, .5f, 0));
    }

    private static ClientboundLevelParticlesPacket smoke(Point point) {
        return new ClientboundLevelParticlesPacket(ParticleTypes.POOF, false, false, point.x(), point.y() + 1, point.z(),
                .25f, .5f, .25f, .02f, 6);
    }

    // ---- The statues for each viewer -----------------------------------------------------------------------------

    /** Brings a few of the viewer's stands to the page on show, in one bundle with the smoke of a turn over them. */
    private void rebuild(Viewer viewer) {
        var level = viewer.owner.level();
        var removed = new ArrayList<Integer>();
        List<Packet<? super ClientGamePacketListener>> added = new ArrayList<>(), puffs = new ArrayList<>();
        int budget = REBUILDS_PER_TICK;
        for (int i = 0; i < viewer.stands.size() && budget > 0; i++) {
            var stand = viewer.stands.get(i);
            if (stand.version == version) continue;
            budget--;
            stand.ids().forEach(removed::add);
            stand.model = null; stand.plaque = null; stand.statue = null;
            if (i < shown.statues.size()) {
                var statue = shown.statues.get(i);
                stand.model = CampMannequins.statue(level, stand.point, 0, statue.profile, statue.gear);
                stand.plaque = BoothPlaque.over(level, stand.point, stand.lineWidth, statue.plaque, DETAIL_LINES, viewer.owner.getEyePosition());
                stand.statue = statue;
                CampMannequins.spawn(stand.model, added::add);
                stand.plaque.spawn(added::add);
            }
            if (stand.smoke) { puffs.add(smoke(stand.point)); stand.smoke = false; }
            stand.version = version;
        }
        if (removed.isEmpty() && added.isEmpty() && puffs.isEmpty()) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        if (!removed.isEmpty()) packets.add(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
        packets.addAll(added);
        packets.addAll(puffs);
        for (int from = 0; from < packets.size(); from += BUNDLE_LIMIT)
            viewer.connection.send(new ClientboundBundlePacket(packets.subList(from, Math.min(packets.size(), from + BUNDLE_LIMIT))));
    }

    /**
     * The packets that bring a client that has only the server's own state to what {@code observer}'s client is shown
     * of the archive right now, none of which the world holds: each statue this exact connection shows, as it was built
     * ({@link CampMannequins#pairing}, as {@link #rebuild} sends it), and its plaque as the viewer reads it now. A stand still waiting for its rebuild shows the
     * statue it was last sent, so that one. Empty while this connection shows none. Server thread; it only reads, and
     * sends nothing.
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

    /** The statue the viewer's crosshair is on, within reach. */
    private static Optional<Statue> aimed(Viewer viewer) {
        var eye = viewer.owner.getEyePosition();
        var end = eye.add(viewer.owner.getViewVector(1).scale(5));
        return viewer.stands.stream().filter(stand -> stand.model != null && stand.model.getBoundingBox().inflate(.15).clip(eye, end).isPresent())
                .findFirst().map(stand -> stand.statue);
    }

    /** Right-clicking a statue opens that player's career. */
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
        if (result == LobbyInteractions.Result.ACCEPTED) RecordDesk.openCareer(observer, stand.statue.figure.playerId());
        return result;
    }

    /** A left click on a statue does nothing, and nothing else sees it. */
    LobbyInteractions.Result attack(ServerPlayer observer, int entityId) {
        var viewer = current(observer);
        if (viewer == null || viewer.stands.stream().noneMatch(s -> s.model != null && s.model.getId() == entityId))
            return LobbyInteractions.Result.UNREGISTERED;
        return LobbyInteractions.Result.ACCEPTED;
    }

    /** Any verified camp body sees the archive, like the podium; an administrator spectating does not. */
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
        listing.remove(observer.getUUID());
        var viewer = viewers.get(observer.getUUID());
        if (viewer == null || viewer.owner != observer) return;
        viewers.remove(observer.getUUID());
        if (viewer.connection == observer.connection && viewer.connection.isAcceptingMessages() && LobbyWorld.isLobby(observer.level())) {
            var ids = viewer.stands.stream().flatMapToInt(Stand::ids).toArray();
            if (ids.length > 0) viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    /** Takes every statue down; the page stays, so they come back next tick for whoever may see them. */
    void clear() { router.requireThread(); for (var viewer : List.copyOf(viewers.values())) remove(viewer.owner); }

    /** The interaction service is closing: statues go, and a read still running is ignored when it answers. */
    void close() { clear(); closed = true; }

    // ---- The round list ------------------------------------------------------------------------------------------

    /** The archive's round list ({@code archive_index}): its first page. */
    void openIndex(ServerPlayer player) {
        router.requireThread();
        if (stands.isEmpty()) { Notices.refuse(player, "这里还没有档案展位"); return; }
        index(player, 1);
    }

    private void index(ServerPlayer player, int number) {
        if (listing.get(player.getUUID()) == player.connection) return;
        listing.put(player.getUUID(), player.connection);
        pacing.use(player.level().getServer().getTickCount());
        var onShow = shown;
        Optional<ArchiveIndexPages.Current> current = onShow != null && onShow.lineup.page() instanceof ArchivePages.Round r && onShow.round.isPresent()
                ? Optional.of(new ArchiveIndexPages.Current(r.sequence(), onShow.round.get())) : Optional.empty();
        answer(player, attempt(() -> source.rounds(ArchiveIndexPages.PAGE + 1, (number - 1) * ArchiveIndexPages.PAGE)
                .thenCombine(source.pastSeasons(), (rows, past) -> ArchiveIndexPages.index(rows, number, current, !past.isEmpty()))));
    }

    /** The seasons before the one in play. */
    private void seasons(ServerPlayer player) {
        if (listing.get(player.getUUID()) == player.connection) return;
        listing.put(player.getUUID(), player.connection);
        pacing.use(player.level().getServer().getTickCount());
        answer(player, attempt(() -> source.pastSeasons().thenApply(ArchiveIndexPages::seasons)));
    }

    /** One past season's final board and a page of its rounds; a season that has not ended answers as unreadable. */
    private void season(ServerPlayer player, int number, int page) {
        if (listing.get(player.getUUID()) == player.connection) return;
        listing.put(player.getUUID(), player.connection);
        pacing.use(player.level().getServer().getTickCount());
        answer(player, attempt(() -> source.pastSeasons().thenCompose(past -> {
            var season = past.stream().filter(s -> s.number() == number).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Not a past season: " + number));
            return source.fastest(number, ArchiveIndexPages.SEASON_BOARD)
                    .thenCombine(source.rounds(number, ArchiveIndexPages.PAGE + 1, (page - 1) * ArchiveIndexPages.PAGE),
                            (board, rows) -> ArchiveIndexPages.season(season, board, rows, page));
        })));
    }

    /** Shows {@code read}'s dialog to {@code player} when it arrives, or that the records cannot be read now. */
    private void answer(ServerPlayer player, CompletionStage<MultiActionDialog> read) {
        read.whenComplete((ready, error) -> {
            var server = player.level().getServer();
            Runnable answer = () -> {
                if (closed) return;
                if (listing.get(player.getUUID()) == player.connection) listing.remove(player.getUUID());
                if (!player.connection.isAcceptingMessages() || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
                if (!usable(player)) { clearDialog(player); return; }
                var dialog = error != null ? ArchiveIndexPages.unavailable() : ready;
                if (error != null) LOGGER.debug("The archive's round list could not be read", error);
                player.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
            };
            if (server.isSameThread()) answer.run(); else server.execute(answer);
        });
    }

    /** Whether {@code player} may use the archive now: a camp body that may read the records, in a lobby with stands. */
    private boolean usable(ServerPlayer player) {
        return !closed && !stands.isEmpty() && LobbyRuntime.recordDesk(player).isPresent();
    }

    private static void clicked(ServerPlayer player, String action) {
        var archive = LobbyInteractions.get(player.level().getServer()).map(LobbyInteractions::archive).orElse(null);
        if (archive == null || action.equals("close") || !archive.usable(player)) { clearDialog(player); return; }
        var part = action.split("/", -1);
        try {
            switch (part[0]) {
                case "index" -> { expect(part, 2); archive.index(player, page(part[1])); }
                case "show" -> {
                    expect(part, 2);
                    long sequence = Long.parseLong(part[1]);
                    if (sequence < 1) throw new IllegalArgumentException("Sequence out of range");
                    clearDialog(player);
                    archive.jump(player, sequence);
                }
                case "board" -> { expect(part, 1); clearDialog(player); archive.jumpToBoard(player); }
                case "seasons" -> { expect(part, 1); archive.seasons(player); }
                case "season" -> {
                    expect(part, 3);
                    int number = Integer.parseInt(part[1]);
                    if (number < 1) throw new IllegalArgumentException("Season out of range");
                    archive.season(player, number, page(part[2]));
                }
                case "roster" -> {
                    expect(part, 2);
                    var round = UUID.fromString(part[1]);
                    archive.pacing.use(player.level().getServer().getTickCount());
                    if (!RecordDesk.openRoster(player, round)) clearDialog(player);
                }
                default -> throw new IllegalArgumentException("Unknown archive action");
            }
        } catch (IllegalArgumentException forged) {
            // Only a forged or stale path gets here; the client still waits for an answer.
            clearDialog(player);
        }
    }

    private static void expect(String[] part, int length) {
        if (part.length != length) throw new IllegalArgumentException("Malformed archive action");
    }

    private static int page(String text) {
        int page = Integer.parseInt(text);
        if (page < 1 || page > MAX_PAGE) throw new IllegalArgumentException("Page out of range");
        return page;
    }

    private static void clearDialog(ServerPlayer player) { player.connection.send(ClientboundClearDialogPacket.INSTANCE); }
}
