package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.CampErrand;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.locator.ErrandWaypoints;
import dev.rushorrot.locator.MarkerColors;
import dev.rushorrot.notice.ClientEffects;
import dev.rushorrot.observe.Observation;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

/**
 * Points every player in camp the way to its {@link CampErrand} until it gets there (docs/plan/营地去处引导.md): a
 * bowtie on its locator bar ({@link ErrandWaypoints}), a column of particles over the place, a line on its action bar
 * and, on landing in camp, one sound from the place. Everything is sent to that player alone; the tips near each
 * facility take over once it has arrived.
 *
 * <p>Run by {@link PlayerFeedback#tick} for every player, after the round's intents and before the action bar is
 * rendered. Memory only: who has found the assembly and who has just landed are forgotten on a restart.
 */
public final class CampErrands {
    /** Height of the column over the place, in blocks. */
    static final int BEAM_HEIGHT = 14;
    /** Ticks between two columns. */
    static final int BEAM_TICKS = 10;
    /** How long after its loading screen closes a landed player hears the place: after the arrival's own title and sound. */
    static final int ARRIVAL_SOUND_DELAY_TICKS = 20;
    /** A body swapped again soon after a landing is the same landing: the place is not heard twice within this. */
    static final int ARRIVAL_SOUND_QUIET_TICKS = 200;
    /** The action bar line holds this long, renewed every tick. */
    private static final long LINE_MILLIS = 300;
    private static final String HINT = "errand";

    /** What the way to each place looks and sounds like (docs/plan/营地去处引导.md 4). */
    private record Look(int color, ParticleOptions particle, SoundEvent sound) {}
    private static final Map<CampErrand, Look> LOOKS = Map.of(
            CampErrand.ASSEMBLY, new Look(0x80FF20, ParticleTypes.HAPPY_VILLAGER, SoundEvents.BELL_BLOCK),
            CampErrand.HUNT, new Look(0x40D8FF, ParticleTypes.SOUL_FIRE_FLAME, SoundEvents.SCULK_SHRIEKER_SHRIEK),
            // From the totem to the altar: the floor totems' gold, which the camp has no other use for.
            CampErrand.ALTAR, new Look(MarkerColors.GOLD, ParticleTypes.END_ROD, SoundEvents.BEACON_ACTIVATE));

    /** A landing not heard yet: the connection and loading screen it came with, and ticks since that screen closed. */
    private static final class Landing {
        final ServerGamePacketListenerImpl connection;
        final int epoch;
        int loadedTicks;
        boolean heard;
        Landing(ServerPlayer player) { connection = player.connection; epoch = ClientLevelLoad.epoch(player); }
        boolean same(ServerPlayer player) { return connection == player.connection && epoch == ClientLevelLoad.epoch(player); }
    }

    private static final Map<MinecraftServer, CampErrands> INSTANCES = new IdentityHashMap<>();
    /** Who has come near the assembly, by the camp plan generation it was then. */
    private final Map<UUID, Integer> found = new HashMap<>();
    /** Each player's last landing in camp. */
    private final Map<UUID, Landing> landings = new HashMap<>();
    /** When each player last heard its place, in server ticks. */
    private final Map<UUID, Integer> heard = new HashMap<>();
    /** The errand each player was being pointed to on the last tick: none once it is there. */
    private final Map<UUID, CampErrand> current = new HashMap<>();

    private CampErrands() {}

    private static CampErrands of(MinecraftServer server) { return INSTANCES.computeIfAbsent(server, ignored -> new CampErrands()); }

    static void close(MinecraftServer server) {
        INSTANCES.remove(server);
        ErrandWaypoints.close(server);
    }

    /** Forgets whoever left the server. */
    static void retain(MinecraftServer server, Collection<UUID> online) {
        var errands = INSTANCES.get(server);
        if (errands != null) {
            errands.landings.keySet().retainAll(online);
            errands.heard.keySet().retainAll(online);
            errands.current.keySet().retainAll(online);
        }
        ErrandWaypoints.retain(server, online);
    }

    /** The errand {@code player} was being pointed to on the last tick, none once it is there; a test seam. */
    public static Optional<CampErrand> errand(ServerPlayer player) {
        var errands = INSTANCES.get(player.level().getServer());
        return errands == null ? Optional.empty() : Optional.ofNullable(errands.current.get(player.getUUID()));
    }

    /** Forgets who has found the assembly, as a restart would; a test seam. */
    public static void forgetFound(MinecraftServer server) { var errands = INSTANCES.get(server); if (errands != null) errands.found.clear(); }

    /**
     * One tick of {@code player}'s way. {@code p}: its participant in {@code round}, or null; {@code suspended}: the match
     * is paused or awaits recovery, when nobody is pointed anywhere.
     */
    static void update(ServerPlayer player, Participant p, RoundSnapshot round, boolean suspended, LobbyHints hints, long now) {
        var server = player.level().getServer();
        var errands = of(server);
        var lobby = LobbyWorld.open(server);
        boolean inCamp = lobby.ready() && player.level() instanceof ServerLevel level && LobbyWorld.isLobby(level)
                && PlayerProfiles.verifiedLobbyBody(player);
        var id = player.getUUID();
        if (!inCamp) { errands.landings.remove(id); errands.leave(player, hints); return; }
        var landing = errands.landings.get(id);
        if (landing == null || !landing.same(player)) errands.landings.put(id, landing = new Landing(player));

        var circle = HumanEntry.circle(lobby, player.position());
        boolean atAssembly = lobby.presence(player, LobbyFunction.ASSEMBLY, true).isPresent();
        if (atAssembly || circle.filter(at -> at.distanceToSqr(player.position()) <= HumanEntry.GUIDE_RANGE_SQR).isPresent())
            errands.found.put(id, lobby.planGeneration());

        var assembly = HumanEntry.offer(player);
        var errand = suspended || Observation.observing(player) ? Optional.<CampErrand>empty() : errands.decide(player, p, round, assembly, lobby);
        // Where the way leads, unless the player is there already.
        Optional<Vec3> target = errand.flatMap(e -> switch (e) {
            case ASSEMBLY -> atAssembly ? Optional.empty() : circle;
            case HUNT -> inCourtyard(lobby.plan(), player) ? Optional.empty() : wall(player, lobby.plan());
            case ALTAR -> lobby.presence(player, LobbyFunction.ALTAR_PAD, true).isPresent() || RevivalAltar.channeling(player)
                    ? Optional.empty() : altarBase(lobby.plan(), player.position()).map(LobbyWorld::position);
        });
        if (target.isEmpty()) { errands.leave(player, hints); heardOnLanding(player, landing, null, null, errands); return; }

        var place = errand.orElseThrow();
        var look = LOOKS.get(place);
        errands.current.put(id, place);
        boolean locator = ErrandWaypoints.show(player, target.get(), look.color);
        if (server.getTickCount() % BEAM_TICKS == 0) beam(player, target.get(), look.particle);
        hints.offer(HINT, LobbyHints.Priority.GUIDANCE, place.line(assembly, locator), now + LINE_MILLIS);
        heardOnLanding(player, landing, target.get(), look, errands);
    }

    private Optional<CampErrand> decide(ServerPlayer player, Participant p, RoundSnapshot round, CampErrand.Assembly assembly, LobbyWorld lobby) {
        boolean departing = LobbyRuntime.huntTarget(player).isPresent() || LobbyRuntime.submitting(player);
        boolean found = Integer.valueOf(lobby.planGeneration()).equals(this.found.get(player.getUUID()));
        return CampErrand.of(new CampErrand.Situation(p == null ? null : p.role(), p != null && p.revivalEntitled(),
                MonsterCoins.enabled(round.rules()), departing, assembly, round.phase() == RoundPhase.COUNTDOWN, found));
    }

    /** Nowhere to go: the marker comes off the bar and the line off the action bar. */
    private void leave(ServerPlayer player, LobbyHints hints) {
        current.remove(player.getUUID());
        ErrandWaypoints.hide(player);
        hints.clear(HINT);
    }

    /**
     * Once a landing's loading screen has closed and the arrival's own title had its moment, the place it should head
     * for is heard from where it is, once; a landing where the player has nowhere to go stays silent.
     */
    private static void heardOnLanding(ServerPlayer player, Landing landing, Vec3 at, Look look, CampErrands errands) {
        if (landing.heard || !ClientLevelLoad.loaded(player)) return;
        if (landing.loadedTicks++ < ARRIVAL_SOUND_DELAY_TICKS) return;
        landing.heard = true;
        int tick = player.level().getServer().getTickCount();
        var last = errands.heard.get(player.getUUID());
        if (at == null || last != null && tick - last < ARRIVAL_SOUND_QUIET_TICKS) return;
        errands.heard.put(player.getUUID(), tick);
        ClientEffects.soundAt(player, look.sound, SoundSource.BLOCKS, at, audible(player.position().distanceTo(at)), 1f);
    }

    /**
     * A volume heard at half strength {@code distance} blocks away: a vanilla client hears a sound out to its attenuation
     * distance (16 blocks for these) times the volume when that exceeds 1, fading linearly, and plays it no louder than 1.
     */
    static float audible(double distance) { return (float) Math.max(1, distance * 2 / 16); }

    /** The wall of quarries: the nearest model showing somebody on the player's page, else the nearest slot. */
    private static Optional<Vec3> wall(ServerPlayer player, LobbyPlan plan) {
        var from = player.position();
        var byDistance = Comparator.<Vec3>comparingDouble(from::distanceToSqr);
        var figures = LobbyInteractions.get(player.level().getServer()).map(router -> router.projections().occupied(player)).orElse(java.util.List.of());
        return figures.stream().min(byDistance).or(() -> plan.points(LobbyFunction.DISPLAY_SLOT).stream().map(LobbyWorld::position).min(byDistance));
    }

    private static boolean inCourtyard(LobbyPlan plan, ServerPlayer player) {
        return plan.inZone(LobbyFunction.COURTYARD, player.getX(), player.getY(), player.getZ(), false);
    }

    /**
     * Where the way to the altar leads for someone at {@code from}: the nearest pad or seat of the altar, by its anchor. A
     * pad's anchor stands on the pad itself, even when its centre is over a gap; a seat's is its entity's feet or above
     * its bed's head half (issue #161). Public as a test seam.
     */
    public static Optional<Point> altarBase(LobbyPlan plan, Vec3 from) {
        return plan.anchors(LobbyFunction.ALTAR_PAD).stream().min(Comparator.comparingDouble(p -> from.distanceToSqr(LobbyWorld.position(p))));
    }

    /** A beacon-like column over {@code at}; {@code overrideLimiter} lifts vanilla's 32-block particle range to 512 (ServerLevel.sendParticles). */
    private static void beam(ServerPlayer player, Vec3 at, ParticleOptions particle) {
        var level = (ServerLevel) player.level();
        for (int y = 0; y < BEAM_HEIGHT; y++) level.sendParticles(player, particle, true, true, at.x, at.y + y, at.z, 1, .06, .4, .06, 0);
    }
}
