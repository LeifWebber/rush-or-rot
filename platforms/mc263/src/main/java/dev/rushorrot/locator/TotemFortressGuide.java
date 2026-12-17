package dev.rushorrot.locator;

import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemFortressText;
import dev.rushorrot.fortress.FortressSearch;
import dev.rushorrot.fortress.FortressSite;
import dev.rushorrot.fortress.FortressSpawners;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.revival.StrongholdCompass;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * 命运图腾's fortress guide (docs/plan/命运图腾与下界要塞.md 3 定位栏与动作栏, 4 物品说明和个人提示): while a human of the
 * round's nether holds a totem in either hand, the deep red bowtie of {@link FortressWaypoints} points at the nearest
 * fortress in range that still has a blaze spawner, and the action bar keeps that fortress's coordinates, distance and
 * height gap; otherwise the bowtie is the public one ({@link FortressWaypoints#REVEALED}). The decisions are
 * {@link TotemFortressCourse}'s; this class feeds it and speaks.
 *
 * <p>The guide is the markers' {@link FortressWaypoints.Aim}, so it is asked exactly for the markers' receivers, each
 * tick; {@link #tick}, right after the markers', speaks for those asked and forgets everyone else at once (out of the
 * nether, the round or the human role, the locator bar off), so the action bar never says more than the bowtie shows.
 * The standing line is a {@link LobbyHints.Priority#BEARING} offer renewed every tick; the one-shot lines are
 * {@link LobbyHints.Priority#NOTICE}s of their own source, waiting while a screen covers the bar like
 * {@code Notices.hint}, and behind {@code Notices}' own lines given the same moment. Whether the receiver stands in a piece of the fortress aimed at is looked up once a second
 * ({@link #STANDING_INTERVAL}, the pace of the fortress discovery check), as it reads the structure references.
 */
public final class TotemFortressGuide {
    /** The standing line's source. */
    static final String LINE = "totem-fortress";
    /** The one-shot lines' source. */
    static final String CUE = "totem-fortress-cue";
    /** The standing line is renewed every tick; this only bounds how long it outlives a guide that stops ticking. */
    static final long LINE_MILLIS = 1_000;
    /** A one-shot line shows as long as {@code Notices.hint}'s. */
    static final long CUE_MILLIS = 3_000;
    /** Ticks between looks at which fortress a receiver stands in. */
    static final int STANDING_INTERVAL = 20;
    /**
     * Ticks an entry line waits after the change of dimension, without ageing: the client shows its level loading screen
     * over the action bar first, and the server is not told when that closes (26.3 {@code ServerGamePacketListenerImpl}
     * restarts its client load timer only on a respawn).
     */
    static final int ENTRY_DELAY_TICKS = 20;

    /** What the guide reads about fortresses: the live search and spawner records, or a test's script. */
    public interface Fortresses {
        /** {@link FortressSpawners#search(ServerPlayer)}. */
        FortressSearch search(ServerPlayer player);

        /** {@link FortressSpawners#caged}. */
        Optional<Boolean> caged(ServerLevel level, NetherFortresses.Start start);

        /** The fortress {@code player} stands in a piece of, if any (reads the structure references: not every tick). */
        Optional<NetherFortresses.Start> standingIn(ServerPlayer player);

        Fortresses LIVE = new Fortresses() {
            @Override public FortressSearch search(ServerPlayer player) { return FortressSpawners.search(player); }
            @Override public Optional<Boolean> caged(ServerLevel level, NetherFortresses.Start start) { return FortressSpawners.caged(level, start); }
            @Override public Optional<NetherFortresses.Start> standingIn(ServerPlayer player) {
                return StrongholdCompass.fortressStartAt(player.level(), player.blockPosition()).map(FortressSite::of).map(FortressSite::start);
            }
        };
    }

    /** One player as the guide knows it. */
    private static final class Seat {
        final TotemFortressCourse course = new TotemFortressCourse();
        /** Whether the markers asked for this player's aim since the guide last spoke. */
        boolean asked;
        /** The outcome of that asking. */
        TotemFortressCourse.Step step;
        /** The fortress last found standing in, when, and for which fortress aimed at it was looked up. */
        Optional<NetherFortresses.Start> standingIn = Optional.empty();
        int standingLooked = Integer.MIN_VALUE;
        NetherFortresses.Start standingFor;
        /** Whether the player stood in the round's nether at the end of the last tick; null before the first. */
        Boolean inNether;
    }

    private static final Map<MinecraftServer, TotemFortressGuide> INSTANCES = new IdentityHashMap<>();
    private final MinecraftServer server;
    private final FortressWaypoints.Access access;
    private final Fortresses fortresses;
    private final Function<ServerPlayer, Optional<LobbyHints>> hints;
    private final Map<UUID, Seat> seats = new HashMap<>();

    private TotemFortressGuide(MinecraftServer server, FortressWaypoints.Access access, Fortresses fortresses,
                               Function<ServerPlayer, Optional<LobbyHints>> hints) {
        this.server = Objects.requireNonNull(server);
        this.access = Objects.requireNonNull(access);
        this.fortresses = Objects.requireNonNull(fortresses);
        this.hints = Objects.requireNonNull(hints);
    }

    /**
     * Sets the guide up on {@code server} over the markers' own {@code access}; returns the aim to hand to
     * {@link FortressWaypoints#aim}. {@code hints} is each player's action bar arbiter, empty where there is none.
     */
    public static FortressWaypoints.Aim configure(MinecraftServer server, FortressWaypoints.Access access, Fortresses fortresses,
                                                  Function<ServerPlayer, Optional<LobbyHints>> hints) {
        var guide = new TotemFortressGuide(server, access, fortresses, hints);
        INSTANCES.put(server, guide);
        return guide::aim;
    }

    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Every tick and phase, right after {@link FortressWaypoints#tick}, before the action bar renders. */
    public static void tick(MinecraftServer server) {
        var guide = INSTANCES.get(server);
        if (guide != null) guide.update();
    }

    /** The markers' aim for one receiver: the course's step, remembered for {@link #tick} to speak. */
    private Optional<FortressSite> aim(ServerPlayer player, RoundSnapshot round, Optional<FortressSite> shown) {
        var seat = seats.computeIfAbsent(player.getUUID(), id -> new Seat());
        var participant = round.participants().get(player.getUUID());
        int charges = participant == null ? 0 : participant.revivalCharges();
        var level = player.level();
        var feet = player.position();
        seat.asked = true;
        seat.step = seat.course.step(holding(player), charges, () -> fortresses.search(player),
                () -> FortressWaypoints.REVEALED.aim(player, round, shown), seat.standingIn,
                new TotemFortressCourse.Fortresses() {
                    @Override public double distance(FortressSite site) { return feet.distanceTo(centre(site)); }
                    @Override public Optional<Boolean> caged(FortressSite site) { return fortresses.caged(level, site.start()); }
                });
        return seat.step.marker();
    }

    /** Whether either hand holds a fate totem. */
    static boolean holding(ServerPlayer player) {
        return RevivalTotems.is(player.getMainHandItem()) || RevivalTotems.is(player.getOffhandItem());
    }

    private void update() {
        int tick = server.getTickCount();
        long now = System.nanoTime() / 1_000_000;
        var players = server.getPlayerList().getPlayers();
        seats.keySet().removeIf(id -> players.stream().noneMatch(player -> player.getUUID().equals(id)));
        for (var player : players) {
            var seat = seats.computeIfAbsent(player.getUUID(), id -> new Seat());
            boolean inNether = access.nether(player.level());
            Boolean was = seat.inNether;
            seat.inNether = inNether;
            var arbiter = hints.apply(player).orElse(null);
            boolean asked = seat.asked;
            seat.asked = false;
            if (!asked) {
                // No receiver this tick: nothing aimed, nothing said, nothing carried into the next time.
                seat.course.leave();
                seat.step = null;
                seat.standingIn = Optional.empty();
                seat.standingLooked = Integer.MIN_VALUE;
                seat.standingFor = null;
                if (arbiter != null) arbiter.clear(LINE);
                continue;
            }
            var step = seat.step;
            var aimed = step.marker().orElse(null);
            // Looked up while a totem in hand aims at a fortress: once a second, and at once for a new one.
            if (aimed != null && holding(player)
                    && (!aimed.start().equals(seat.standingFor) || tick - seat.standingLooked >= STANDING_INTERVAL)) {
                seat.standingIn = fortresses.standingIn(player);
                seat.standingLooked = tick;
                seat.standingFor = aimed.start();
            }
            if (arbiter == null) continue;
            if (step.cue().isPresent()) {
                arbiter.offerWhenUncovered(CUE, LobbyHints.Priority.NOTICE, text(step.cue().get()), CUE_MILLIS,
                        () -> covered(player, arbiter));
            } else if (Boolean.FALSE.equals(was) && inNether) {
                // Coming in from another dimension; a first sight (a login in the nether) is no entry.
                int shown = tick + ENTRY_DELAY_TICKS;
                TotemFortressCourse.entered(holding(player), participantCharges(player)).ifPresent(c -> arbiter.offerWhenUncovered(CUE,
                        LobbyHints.Priority.NOTICE, text(c), CUE_MILLIS,
                        () -> server.getTickCount() < shown || covered(player, arbiter)));
            }
            var line = line(player, step);
            if (line == null) arbiter.clear(LINE);
            else arbiter.offer(LINE, LobbyHints.Priority.BEARING, line, now + LINE_MILLIS);
        }
    }

    /**
     * Whether a one-shot line would go unseen now: a screen over the action bar, or one of {@code Notices}' own lines
     * still showing (the totem's save, a bounty's rise on entering the nether), which sorts before this source and would
     * otherwise spend the same three seconds on top of it.
     */
    private static boolean covered(ServerPlayer player, LobbyHints arbiter) {
        return player.containerMenu != player.inventoryMenu
                || dev.rushorrot.notice.Notices.speaking(arbiter, System.nanoTime() / 1_000_000);
    }

    /** This life's totem balance in the live round. */
    private int participantCharges(ServerPlayer player) {
        return access.view().map(round -> round.participants().get(player.getUUID()))
                .map(participant -> participant.revivalCharges()).orElse(0);
    }

    /** The standing line of {@code step}, or null for none. */
    private static String line(ServerPlayer player, TotemFortressCourse.Step step) {
        return switch (step.line()) {
            case NONE -> null;
            case SEARCHING -> TotemFortressText.SEARCHING;
            case NO_FORTRESS -> TotemFortressText.NONE;
            case BEARING -> {
                var anchor = step.marker().orElseThrow().anchor();
                yield TotemFortressText.bearing(anchor.x(), anchor.y(), anchor.z(),
                        anchor.x() + .5 - player.getX(), anchor.z() + .5 - player.getZ(), anchor.y() - player.getBlockY());
            }
        };
    }

    static String text(TotemFortressCourse.Cue cue) {
        return switch (cue) {
            case CAGES_GONE -> TotemFortressText.CAGES_GONE;
            case SPENT -> TotemFortressText.SPENT;
            case TAKE_UP -> TotemFortressText.TAKE_UP;
            case HELD -> TotemFortressText.HELD;
        };
    }

    private static Vec3 centre(FortressSite site) {
        var anchor = site.anchor();
        return Vec3.atCenterOf(new BlockPos(anchor.x(), anchor.y(), anchor.z()));
    }
}
