package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.CampStandIn;
import dev.rushorrot.core.lobby.LobbyContext;
import dev.rushorrot.core.lobby.PlaqueLayout;
import dev.rushorrot.core.lobby.StandInSpacing;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LandingRules;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.MonsterWorth;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.monster.MonsterCreeper;
import dev.rushorrot.monster.MonsterForm;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.monster.MonsterRoundRuntime;
import dev.rushorrot.monster.mixin.MonsterLivingAccessor;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.observe.Observation;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.TrailParticleOption;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;

/**
 * What a camp monster leaves in the courtyard while its body is away (docs/plan/营地替身.md 2-9): a packet-only statue
 * in its skin and gear, wearing its role's head, where it stood when it left to watch or hunt; a {@link BoothPlaque}
 * saying what it does; trail particles tying it (or a body still waiting in camp) to the hunt booth figure of its
 * target. The body's wounds flash on it, a fall shatters it, any other end puffs it away; a deliberate return lands on
 * it ({@link #returnSpot}). Every rule of what shows is {@link CampStandIn}'s; this class keeps the departures and
 * draws.
 *
 * <p>A departure is remembered in memory only, by the monster's UUID, from the moment it starts watching
 * ({@link #left}) or lands on a sortie ({@link #sortie}) until its stand-in goes: nothing survives a restart, and a
 * restart ends every sortie anyway.
 *
 * <p>Server thread only, like every {@link PacketBooth}.
 */
public final class CampStandIns extends PacketBooth<CampStandIns.StandInStand, CampStandIns.StandInViewer> {
    /** Packet-only teams switching each viewer's stand-ins' push off; kept apart from the camp's other teams. */
    public static final String TEAM_PREFIX = "ror_standin_";
    /**
     * A stand-in's plaque keeps two detail lines, so its name stays put between a sortie and a watch even when a long
     * name breaks the sortie's details in two.
     */
    static final int DETAIL_LINES = 2;
    /** Tethers start and end at chest height. */
    static final double CHEST = 1.2;
    /** A mannequin's eyes are a player's. */
    static final double EYE = 1.62;
    /** How far below where it left a stand-in may come down to the ground. */
    static final double GROUND_DEPTH = 8;
    /** The steps the ground is felt for in. */
    private static final double GROUND_STEP = 1 / 16.0;
    /** A booth figure or another stand-in this far above or below does not crowd a stand-in. */
    private static final double SAME_FLOOR = 3;
    /** The client's use of an item runs out after 1200 ticks; the spyglass is raised again before. */
    static final int SPYGLASS_RENEW = 50 * 20;
    /** How often the stand-in looks for its target's figure again. */
    static final int GAZE_PERIOD = 20;
    /** How often a sortie's health, form and worth are each read again; the health also at once after a wound. */
    static final int SORTIE_PERIOD = 20;
    /** A stand-in nods at most this far up or down. */
    static final float MAX_PITCH = 40;
    /** The worn slots, in {@link CampMannequins#SLOTS}' order. */
    private static final int MAIN_HAND = CampMannequins.SLOTS.indexOf(EquipmentSlot.MAINHAND);
    private static final int HEAD = CampMannequins.SLOTS.indexOf(EquipmentSlot.HEAD);
    /** A tick long enough ago that anything last read then is read again. */
    private static final int NEVER = Integer.MIN_VALUE / 2;
    /** Living-entity flag: using an item (bit 0), with the main hand (bit 1 clear). */
    private static final byte USING_MAIN_HAND = 1;
    /** Every booth whose figure stays clickable: a stand-in keeps clear of these. */
    private static final List<LobbyFunction> BOOTH_POINTS = List.of(LobbyFunction.DISPLAY_SLOT, LobbyFunction.PODIUM,
            LobbyFunction.ARCHIVE_SLOT, LobbyFunction.AUTHOR_SLOT, LobbyFunction.COAUTHOR_SLOT, LobbyFunction.MOD_AUTHOR_SLOT,
            LobbyFunction.FIGURE_SLOT);
    private static final List<LobbyFunction> BOOTH_MODELS = List.of(LobbyFunction.ROLE_ZOMBIE, LobbyFunction.ROLE_SKELETON,
            LobbyFunction.ROLE_CREEPER);

    /**
     * How a camp monster looked and where it stood the moment it left the camp, read before anything about the body
     * changes: its feet, facing, whether it stood on the ground, the six worn slots as everyone saw them, its skin and
     * name.
     */
    public record Departure(ServerLevel level, Vec3 position, float yaw, List<ItemStack> worn,
                            ResolvableProfile profile, String name) {
        /** {@code player} as it stands in the live camp now; null when it is not there (it watches from a camera). */
        public static Departure of(ServerPlayer player) {
            if (!(player.level() instanceof ServerLevel level) || !LobbyWorld.isLobby(level) || player.isSpectator()) return null;
            var worn = CampMannequins.SLOTS.stream().map(slot -> player.getItemBySlot(slot).copy()).toList();
            return new Departure(level, player.position(), player.getYRot(), worn,
                    ResolvableProfile.createResolved(player.getGameProfile()), player.getGameProfile().name());
        }
    }

    /** How a stand-in goes. */
    private enum Exit { SHATTER, POOF, QUIET }

    /** One camp monster away from the courtyard, shared by every viewer. */
    private static final class Record {
        final UUID owner;
        final UUID round;
        final String name;
        final ResolvableProfile profile;
        final MonsterRole role;
        /** The six worn slots, the head already the role's. */
        final List<ItemStack> worn;
        /** The lobby generation it left; a deliberate return lands on the stand-in only in the same lobby. */
        final int departed;
        Point point;
        /** The lobby generation {@link #point} stands in. */
        int generation;
        /** The tick its sortie landed; -1 while it only watches. */
        int sortieTick = -1;
        /** The sortie ended in a fall. */
        boolean fell;
        /**
         * Its body has taken its place: a deliberate return landed on it, or a watch ended normally. Only these go
         * without smoke.
         */
        boolean quiet;
        /** Hurt since the last tick. */
        boolean hurt;
        /** The sortie's form, worth and health as last read, each with when it was read. */
        String form;
        OptionalInt worth = OptionalInt.empty();
        float health, maxHealth;
        int formRead = NEVER, worthRead = NEVER, healthRead = NEVER;
        CampStandIn.Status status;
        List<CampStandIn.Link> links = List.of();
        CampStandIn.Pose pose;
        CampStandIn.Plaque said;
        BoothPlaque.Text plaque;
        /** Bumped whenever the statue must be built again: a new pose. */
        long version;
        /** The tick the tethers are emitted from, so neighbouring stand-ins do not pulse in step. */
        final int phase;

        Record(UUID owner, UUID round, String name, ResolvableProfile profile, MonsterRole role, List<ItemStack> worn,
               int departed, Point point, int phase) {
            this.owner = owner; this.round = round; this.name = name; this.profile = profile; this.role = role;
            this.worn = worn; this.departed = departed; this.point = point; generation = departed; this.phase = phase;
        }

        /** What the statue wears in {@code pose}: a spyglass in its main hand while watching. */
        List<ItemStack> gear(CampStandIn.Pose pose) {
            var gear = new ArrayList<>(worn);
            if (pose == CampStandIn.Pose.WATCH) gear.set(MAIN_HAND, new ItemStack(Items.SPYGLASS));
            return gear;
        }
    }

    /** One stand-in as one viewer sees it. */
    static final class StandInStand extends PacketBooth.Stand {
        final Record record;
        /** The pose this viewer's statue was built in. */
        CampStandIn.Pose built;
        StatueTurn turn;
        float gazeYaw, gazePitch;
        /** The tick the spyglass was last raised; -1 while it is not. */
        int raisedAt = -1;
        /** The UUID this stand put in its viewer's team; null for none. */
        String member;
        StandInStand(Record record) {
            super(record.point, PlaqueLayout.WIDEST);
            this.record = record; gazeYaw = record.point.yaw();
        }
    }

    /** One viewer's stand-ins, and the team that stops them pushing its body. */
    static final class StandInViewer extends PacketBooth.Viewer<StandInStand> {
        final Scoreboard scoreboard = new Scoreboard();
        final PlayerTeam team;
        boolean teamSent;
        StandInViewer(ServerPlayer owner, UUID round, List<StandInStand> stands, String teamName) {
            super(owner, round, stands);
            team = scoreboard.addPlayerTeam(teamName);
            team.setCollisionRule(Team.CollisionRule.NEVER);
        }
        /** Entities disappear on dimension changes; teams live on the connection's scoreboard until taken back. */
        @Override void departing() {
            if (teamSent) connection.send(ClientboundSetPlayerTeamPacket.createRemovePacket(team));
            teamSent = false;
        }
    }

    /** One tether this tick: whose and from where. */
    private record Tether(ServerPlayer owner, Record record, CampStandIn.Link link, int phase) {}

    /** A tether whose period comes round this tick: where it starts and whether it flows fast, the same for every viewer. */
    private record Emission(Tether tether, Vec3 start, boolean fast) {}

    private final RandomSource random = RandomSource.create();
    private final Map<UUID, Record> records = new LinkedHashMap<>();
    /** The tethers of this tick, from {@link #refresh}. */
    private List<Tether> tethers = List.of();
    /** Stand-ins that went this tick, and how; shown to every viewer that had them. */
    private final Map<Record, Exit> gone = new HashMap<>();
    private int teams;

    CampStandIns(LobbyInteractions router) { super(router); }

    private static Optional<CampStandIns> of(MinecraftServer server) {
        return LobbyInteractions.get(server).map(LobbyInteractions::standIns);
    }

    // ---- What the rest of the camp tells it ----------------------------------------------------------------------

    /** {@code player} started watching from the camp, as it stood a moment before ({@code departure}). */
    public static void left(ServerPlayer player, Departure departure) {
        if (departure == null) return;
        of(player.level().getServer()).ifPresent(standIns -> standIns.remember(player.getUUID(), departure));
    }

    /**
     * {@code player} landed on a sortie. It left from where it started watching, if it was watching; else from
     * {@code departure}, read just before it went (null when it was not in camp).
     */
    public static void sortie(ServerPlayer player, Departure departure) {
        var server = player.level().getServer();
        of(server).ifPresent(standIns -> {
            var record = standIns.records.get(player.getUUID());
            if (record == null && departure != null) record = standIns.remember(player.getUUID(), departure);
            if (record == null) return;
            record.sortieTick = server.getTickCount();
            record.fell = false; record.quiet = false;
            record.formRead = record.worthRead = record.healthRead = NEVER;
        });
    }

    /** {@code player} took damage; a sortie's stand-in flashes red with it. */
    public static void hurt(ServerPlayer player) {
        of(player.level().getServer()).map(standIns -> standIns.records.get(player.getUUID()))
                .filter(record -> record.sortieTick >= 0).ifPresent(record -> record.hurt = true);
    }

    /**
     * {@code player}'s body has just taken its stand-in's place (a deliberate return landed on it, or a watch ended
     * normally): the stand-in goes without smoke.
     */
    public static void tookPlace(ServerPlayer player) {
        of(player.level().getServer()).map(standIns -> standIns.records.get(player.getUUID())).ifPresent(record -> record.quiet = true);
    }

    /** {@code player} died on its sortie: its stand-in shatters when it goes. */
    public static void fell(ServerPlayer player) {
        of(player.level().getServer()).map(standIns -> standIns.records.get(player.getUUID()))
                .filter(record -> record.sortieTick >= 0).ifPresent(record -> record.fell = true);
    }

    /**
     * Where monster {@code id} lands on a deliberate return (docs/plan/营地替身.md 7): its sortie's stand-in, facing its
     * way, while the camp it left is still the one installed. The caller checks that the body still fits there.
     */
    public static Optional<LobbyWorld.LandingSpot> returnSpot(MinecraftServer server, UUID id) {
        var lobby = LobbyWorld.open(server);
        if (!lobby.ready()) return Optional.empty();
        return of(server).map(standIns -> standIns.records.get(id))
                .filter(record -> record.sortieTick >= 0 && record.departed == lobby.planGeneration() && record.generation == record.departed)
                .map(record -> new LobbyWorld.LandingSpot(LobbyWorld.position(record.point), record.point.yaw()));
    }

    /** The server is stopping: every stand-in goes, quietly. */
    public void forget() {
        router.requireThread();
        records.clear(); gone.clear(); tethers = List.of();
        clear();
    }

    // ---- For tests and status ------------------------------------------------------------------------------------

    /** Where monster {@code id}'s stand-in stands now; empty without one. */
    public Optional<Point> standIn(UUID id) {
        router.requireThread();
        return Optional.ofNullable(records.get(id)).map(record -> record.point);
    }

    /** Every statue this exact connection currently shows. */
    public List<Integer> view(ServerPlayer observer) { return statues(observer); }

    /** The statue of monster {@code id}'s stand-in on this exact connection; empty while it shows none. */
    public OptionalInt statue(ServerPlayer observer, UUID id) {
        router.requireThread();
        var viewer = current(observer);
        if (viewer == null) return OptionalInt.empty();
        return viewer.stands.stream().filter(stand -> stand.record.owner.equals(id) && stand.model != null)
                .mapToInt(stand -> stand.model.getId()).findFirst();
    }

    // ---- The departures ------------------------------------------------------------------------------------------

    /** Remembers where and how {@code owner} left, placing its stand-in; null when it cannot stand anywhere. */
    private Record remember(UUID owner, Departure departure) {
        router.requireThread();
        var server = departure.level().getServer();
        var lobby = LobbyWorld.open(server);
        var round = RoundRuntime.snapshot(server).orElse(null);
        var participant = round == null ? null : round.participants().get(owner);
        if (!lobby.ready() || departure.level() != lobby.holdingLevel() || participant == null || participant.monsterRole() == null) return null;
        var kept = records.get(owner);
        if (kept != null && kept.round.equals(round.roundId())) return kept;
        var point = place(lobby, departure, owner);
        if (point == null) return null;
        var worn = new ArrayList<>(departure.worn());
        worn.set(HEAD, new ItemStack(CampHeads.head(participant.monsterRole())));
        var record = new Record(owner, round.roundId(), departure.name(), departure.profile(), participant.monsterRole(),
                List.copyOf(worn), lobby.planGeneration(), point, Math.floorMod(owner.hashCode(), 20));
        records.put(owner, record);
        return record;
    }

    /**
     * Where a stand-in stands: where its body left, come down to the ground (at most {@link #GROUND_DEPTH} blocks, else
     * the nearest courtyard landing), then moved clear of the booth figures and the other stand-ins
     * ({@link StandInSpacing}) and brought down to the ground again there, unless that fails.
     */
    private Point place(LobbyWorld lobby, Departure departure, UUID owner) {
        var from = departure.position();
        var at = ground(lobby.holdingLevel(), from, GROUND_DEPTH).orElse(null);
        if (at == null) at = nearestLanding(lobby, from).map(LobbyWorld::position).orElse(null);
        if (at == null) return null;
        var stand = spaced(lobby, at, owner);
        return new Point(stand.x, stand.y, stand.z, departure.yaw());
    }

    /** {@code at} moved clear of the booth figures and the stand-ins of this lobby, on the ground there; else {@code at}. */
    private Vec3 spaced(LobbyWorld lobby, Vec3 at, UUID owner) {
        var plan = lobby.plan();
        int generation = lobby.planGeneration();
        var booths = new ArrayList<StandInSpacing.Flat>();
        for (var function : BOOTH_POINTS) for (var point : plan.points(function)) if (sameFloor(point, at)) booths.add(flat(point));
        for (var function : BOOTH_MODELS) for (var model : plan.models(function)) if (sameFloor(model.point(), at)) booths.add(flat(model.point()));
        // Only stand-ins already standing in this lobby: one still waiting to move out of the last stands nowhere here.
        var others = records.values().stream().filter(r -> !r.owner.equals(owner) && r.generation == generation && sameFloor(r.point, at))
                .map(r -> flat(r.point)).toList();
        var spaced = StandInSpacing.place(new StandInSpacing.Flat(at.x, at.z), booths, others);
        if (spaced.x() == at.x && spaced.z() == at.z) return at;
        return ground(lobby.holdingLevel(), new Vec3(spaced.x(), at.y + .5, spaced.z()), GROUND_DEPTH + .5).orElse(at);
    }

    private static boolean sameFloor(Point point, Vec3 at) { return Math.abs(point.y() - at.y) < SAME_FLOOR; }

    private static StandInSpacing.Flat flat(Point point) { return new StandInSpacing.Flat(point.x(), point.z()); }

    /** The courtyard landing one can stand on nearest {@code from}. */
    private static Optional<Point> nearestLanding(LobbyWorld lobby, Vec3 from) {
        var level = lobby.holdingLevel();
        return LandingRules.candidates(lobby.plan(), Landing.MONSTER).stream()
                .filter(point -> RoundWorldBundle.safeStanding(level, point))
                .min(Comparator.comparingDouble(point -> LobbyWorld.position(point).distanceToSqr(from)));
    }

    /**
     * The highest spot a body can stand on straight below {@code from} (itself included), at most {@code depth} blocks
     * down, both ends included: feet resting on the top of something solid, with room for the body above. Felt for in
     * steps of {@link #GROUND_STEP}: wherever the body has room, a step further down is looked under, and the first
     * surface met there is the floor. A start with no room for the body (inside a wall or under a low ceiling) is
     * passed over, not given up on. Empty when nothing to stand on is met that far down.
     */
    static Optional<Vec3> ground(ServerLevel level, Vec3 from, double depth) {
        int steps = (int) Math.floor(depth / GROUND_STEP + 1e-9);
        for (int i = 0; i <= steps; i++) {
            var feet = new Vec3(from.x, from.y - i * GROUND_STEP, from.z);
            if (!fits(level, feet)) continue;
            var under = footing(feet);
            if (level.noBlockCollision(null, under)) continue;
            // Whatever is met under the feet now tops out within this step: the body had room a step higher.
            double top = feet.y - GROUND_STEP;
            for (var shape : level.getBlockCollisions(null, under)) if (!shape.isEmpty()) top = Math.max(top, shape.max(Direction.Axis.Y));
            var at = new Vec3(from.x, Math.min(top, feet.y), from.z);
            if (fits(level, at) && supported(level, at)) return Optional.of(at);
        }
        return Optional.empty();
    }

    /** Whether something solid lies right under feet at {@code feet}. */
    private static boolean supported(ServerLevel level, Vec3 feet) {
        return !level.noBlockCollision(null, footing(feet).move(0, -1.0E-4, 0));
    }

    /** The thin slab just under a body's feet, as wide as the body. */
    private static AABB footing(Vec3 feet) {
        return new AABB(feet.x - .3, feet.y - GROUND_STEP, feet.z - .3, feet.x + .3, feet.y, feet.z + .3).deflate(1.0E-7, 0, 1.0E-7);
    }

    /** Whether a standing body has room at {@code feet}, in loaded chunks inside the border. */
    private static boolean fits(ServerLevel level, Vec3 feet) {
        var box = body(feet);
        for (int x = Mth.floor(box.minX) >> 4; x <= Mth.floor(box.maxX) >> 4; x++)
            for (int z = Mth.floor(box.minZ) >> 4; z <= Mth.floor(box.maxZ) >> 4; z++)
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
        return level.getWorldBorder().isWithinBounds(box) && level.noBlockCollision(null, box);
    }

    private static AABB body(Vec3 feet) {
        return new AABB(feet.x - .3, feet.y, feet.z - .3, feet.x + .3, feet.y + 1.8, feet.z + .3).deflate(1.0E-7);
    }

    /** A new lobby was installed: every stand-in moves to a courtyard landing of it, spaced apart. */
    private void relocate(LobbyWorld lobby) {
        for (var record : List.copyOf(records.values())) {
            if (record.generation == lobby.planGeneration()) continue;
            var landing = nearestLanding(lobby, LobbyWorld.position(record.point)).orElse(null);
            if (landing == null) { records.remove(record.owner); continue; }
            var stand = spaced(lobby, LobbyWorld.position(landing), record.owner);
            record.point = new Point(stand.x, stand.y, stand.z, record.point.yaw());
            record.generation = lobby.planGeneration();
            record.version++;
        }
    }

    // ---- What each camp monster does -----------------------------------------------------------------------------

    /**
     * Each camp monster's status this tick ({@link CampStandIn.Status}): what it waits for (not on a sortie), whom it
     * watches, its sortie. A stand-in whose status no longer has a pose goes ({@link #end}). A monster that is none any
     * more, or of another round, takes its stand-in with it without a word. Stand-ins only stand while the race is on
     * (the challenge or the rescue): once it settles every one of them ends.
     */
    private void refresh(MinecraftServer server, RoundSnapshot round, int now) {
        var participants = round.participants();
        for (var record : List.copyOf(records.values())) {
            var p = participants.get(record.owner);
            if (!record.round.equals(round.roundId()) || p == null
                    || p.role() != ParticipantRole.MONSTER_LOBBY && p.role() != ParticipantRole.MONSTER_DEPLOYED)
                records.remove(record.owner);
        }
        if (round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE) {
            for (var record : List.copyOf(records.values())) end(record);
            tethers = List.of();
            return;
        }
        var next = new ArrayList<Tether>();
        var posed = new HashSet<Record>();
        for (var player : server.getPlayerList().getPlayers()) {
            var p = participants.get(player.getUUID());
            if (p == null || p.role() != ParticipantRole.MONSTER_LOBBY && p.role() != ParticipantRole.MONSTER_DEPLOYED) continue;
            var record = records.get(player.getUUID());
            var status = status(player, p, record, participants, now);
            if (record == null) {
                // Only a body still in camp draws its own tether; it has no stand-in.
                if (LobbyWorld.isLobby(player.level()))
                    for (var link : CampStandIn.links(status)) if (link.origin() == CampStandIn.Origin.BODY)
                        next.add(new Tether(player, null, link, Math.floorMod(player.getUUID().hashCode(), 20)));
                continue;
            }
            var pose = CampStandIn.standIn(status).orElse(null);
            if (pose == null) continue; // Goes below, with the records whose owner is offline.
            posed.add(record);
            record.status = status;
            record.links = CampStandIn.links(status);
            if (pose != record.pose) { record.pose = pose; record.version++; }
            var said = CampStandIn.plaque(record.name, status).orElseThrow();
            if (!said.equals(record.said)) { record.said = said; record.plaque = text(said); }
            for (var link : record.links) {
                if (link.origin() == CampStandIn.Origin.BODY && !LobbyWorld.isLobby(player.level())) continue;
                next.add(new Tether(player, record, link, record.phase));
            }
        }
        // A stand-in not refreshed above lost its pose this tick, or its owner went offline.
        for (var record : List.copyOf(records.values())) if (!posed.contains(record)) end(record);
        tethers = List.copyOf(next);
    }

    /**
     * {@code record}'s stand-in goes: shattered after a fall, quietly when its body has taken its place
     * ({@link #tookPlace}), in a puff of smoke otherwise. Never guessed from where the body is.
     */
    private void end(Record record) {
        records.remove(record.owner);
        gone.put(record, record.fell ? Exit.SHATTER : record.quiet ? Exit.QUIET : Exit.POOF);
    }

    private CampStandIn.Status status(ServerPlayer player, Participant p, Record record, Map<UUID, Participant> participants, int now) {
        boolean deployed = p.role() == ParticipantRole.MONSTER_DEPLOYED;
        var waiting = deployed ? Optional.<CampStandIn.Target>empty() : LobbyRuntime.huntTarget(player).flatMap(id -> target(participants, id));
        var watching = Observation.watching(player).flatMap(watch -> target(participants, watch.target()));
        // A body already back in camp (a settling round sends it there before the round says so) is out on no sortie.
        boolean out = deployed && record != null && record.sortieTick >= 0 && !LobbyWorld.isLobby((ServerLevel) player.level());
        var sortie = out ? sortie(player, p, record, participants, now) : Optional.<CampStandIn.Sortie>empty();
        return new CampStandIn.Status(waiting, watching, sortie);
    }

    private static Optional<CampStandIn.Target> target(Map<UUID, Participant> participants, UUID id) {
        return Optional.ofNullable(participants.get(id)).map(p -> new CampStandIn.Target(id, p.name()));
    }

    /**
     * The sortie as it stands. Its form, worth and health are each read again every {@link #SORTIE_PERIOD} ticks on
     * their own (the worth scans the damage queues, so never more often); a wound reads the health at once. The distance
     * to the target is left out here: {@link #emissions} reads it afresh for every emission of the tether.
     */
    private Optional<CampStandIn.Sortie> sortie(ServerPlayer player, Participant p, Record record, Map<UUID, Participant> participants, int now) {
        var target = p.quarry().flatMap(id -> target(participants, id)).orElse(null);
        if (target == null) return Optional.empty();
        if (now - record.formRead >= SORTIE_PERIOD) {
            var form = MonsterRoles.currentForm(player);
            String label = form == null ? MonsterForm.label(p.monsterRole()) : form.label;
            record.form = MonsterCreeper.charged(player) ? "带电" + label : label;
            record.formRead = now;
        }
        if (now - record.worthRead >= SORTIE_PERIOD) {
            var worth = MonsterRoundRuntime.worth(player);
            record.worth = worth.isPresent() ? OptionalInt.of(MonsterWorth.level(worth.getAsInt())) : OptionalInt.empty();
            record.worthRead = now;
        }
        if (record.hurt || now - record.healthRead >= SORTIE_PERIOD) {
            record.health = player.getHealth(); record.maxHealth = player.getMaxHealth();
            record.healthRead = now;
        }
        return Optional.of(new CampStandIn.Sortie(target, record.form, record.worth, record.health, record.maxHealth,
                elapsed(record, now), OptionalDouble.empty()));
    }

    private static long elapsed(Record record, int now) { return Math.max(0, now - record.sortieTick) * 50L; }

    /** The plaque: the name, then the body's health (the heart red, the numbers by their band) or whom it watches. */
    static BoothPlaque.Text text(CampStandIn.Plaque plaque) {
        Component status = plaque.health().<Component>map(health -> Component.empty()
                        .append(Component.literal("❤").withStyle(ChatFormatting.RED)).append(" ")
                        .append(Component.literal(health.current() + "/" + health.max()).withStyle(switch (health.tier()) {
                            case GOOD -> ChatFormatting.GREEN;
                            case WARN -> ChatFormatting.YELLOW;
                            case LOW -> ChatFormatting.RED;
                        })))
                .orElseGet(() -> Component.literal(plaque.status()).withStyle(ChatFormatting.GRAY));
        var headline = List.of(BoothPlaque.Line.of(Component.literal(plaque.name())), BoothPlaque.Line.of(status));
        var details = plaque.details().isEmpty() ? List.<BoothPlaque.Line>of()
                : List.of(BoothPlaque.Line.dotted(plaque.details().stream().<Component>map(Component::literal).toList()));
        return new BoothPlaque.Text(headline, details);
    }

    // ---- Each viewer ---------------------------------------------------------------------------------------------

    @Override
    void tick(MinecraftServer server) {
        router.requireThread();
        var lobby = LobbyWorld.open(server);
        // Keeps the departures through a lobby switch: they move into the new camp once it is ready.
        if (!lobby.ready()) { if (hasViewers()) clear(); return; }
        var round = RoundRuntime.snapshot(server).orElse(null);
        if (round == null) { records.clear(); tethers = List.of(); }
        else {
            relocate(lobby);
            refresh(server, round, server.getTickCount());
        }
        prune();
        if (!records.isEmpty() || !tethers.isEmpty())
            admit(server, (observer, id) -> new StandInViewer(observer, id, records.values().stream().map(StandInStand::new).toList(),
                    TEAM_PREFIX + teams++));
        int now = server.getTickCount();
        var emissions = emissions(server, now);
        for (var viewer : viewers()) {
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            reconcile(viewer, packets::add);
            viewer.bundle(packets);
            // The figures on this viewer's page, read once for every gaze and tether of the tick.
            var figures = new Figures(viewer);
            rebuild(viewer, stand -> stand.record.version, (index, stand, spawn, after) -> build(viewer, stand, figures, spawn, after, now));
            packets = new ArrayList<>();
            var eye = viewer.owner.getEyePosition();
            for (var stand : viewer.stands) {
                if (stand.model == null) continue;
                var record = stand.record;
                if (stand.plaque.text() != record.plaque) stand.plaque.say(record.plaque, DETAIL_LINES, packets::add);
                stand.plaque.approach(eye, packets::add);
                if (record.hurt) packets.add(new ClientboundHurtAnimationPacket(stand.model.getId(), 0));
                if (stand.raisedAt >= 0 && now - stand.raisedAt >= SPYGLASS_RENEW) {
                    // The client's use runs out: lowered and raised again at once.
                    packets.add(using(stand.model, (byte) 0));
                    packets.add(using(stand.model, USING_MAIN_HAND));
                    stand.raisedAt = now;
                }
                if ((now + record.phase) % GAZE_PERIOD == 0) gaze(figures, stand);
                stand.turn.turn(stand.model, stand.gazeYaw, stand.gazePitch, false, packets::add);
            }
            for (var emission : emissions) tether(viewer, figures, emission, packets::add);
            viewer.bundle(packets);
        }
        for (var record : records.values()) record.hurt = false;
        gone.clear();
    }

    /**
     * Brings the viewer's stands to the stand-ins there are now: one that went shows how it went where it stood (see
     * {@link #refresh}) and is removed, a new one gets a stand its next rebuild builds.
     */
    private void reconcile(StandInViewer viewer, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var kept = new ArrayList<StandInStand>(viewer.stands.size());
        var shown = new HashSet<Record>();
        var removed = new ArrayList<Integer>();
        boolean changed = false;
        for (var stand : viewer.stands) {
            if (records.get(stand.record.owner) == stand.record && stand.point.equals(stand.record.point)) {
                kept.add(stand); shown.add(stand.record); continue;
            }
            changed = true;
            if (stand.model == null) continue;
            exit(gone.getOrDefault(stand.record, Exit.QUIET), stand, viewer, send);
            stand.ids().forEach(removed::add);
            leaveTeam(viewer, stand, send);
            stand.forget();
        }
        for (var record : records.values()) {
            if (shown.contains(record)) continue;
            kept.add(new StandInStand(record));
            changed = true;
        }
        if (!removed.isEmpty()) send.accept(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
        if (changed) viewer.restand(kept);
    }

    /** Builds a stand-in for one viewer: its statue in the pose of the moment under its plaque, out of the push. */
    private void build(StandInViewer viewer, StandInStand stand, Figures figures, Consumer<Packet<? super ClientGamePacketListener>> spawn,
                       Consumer<Packet<? super ClientGamePacketListener>> after, int now) {
        var record = stand.record;
        var level = viewer.owner.level();
        var model = CampMannequins.statue(level, record.point, 0, record.profile, record.gear(record.pose));
        stand.show(model, BoothPlaque.over(level, record.point, PlaqueLayout.WIDEST, record.plaque, DETAIL_LINES, viewer.owner.getEyePosition()), spawn);
        stand.built = record.pose;
        stand.turn = new StatueTurn(record.point.yaw());
        stand.gazeYaw = record.point.yaw(); stand.gazePitch = 0;
        gaze(figures, stand);
        leaveTeam(viewer, stand, after);
        joinTeam(viewer, stand, model, after);
        stand.raisedAt = -1;
        if (record.pose == CampStandIn.Pose.WATCH) {
            // After the equipment: the client takes the item in use from the hand when the flag arrives.
            model.getEntityData().set(MonsterLivingAccessor.ror$livingFlags(), USING_MAIN_HAND);
            var values = model.getEntityData().packDirty();
            if (values != null) after.accept(new ClientboundSetEntityDataPacket(model.getId(), values));
            stand.raisedAt = now;
        }
    }

    private static ClientboundSetEntityDataPacket using(Mannequin model, byte flags) {
        return new ClientboundSetEntityDataPacket(model.getId(), List.of(SynchedEntityData.DataValue.create(MonsterLivingAccessor.ror$livingFlags(), flags)));
    }

    private static void joinTeam(StandInViewer viewer, StandInStand stand, Mannequin model, Consumer<Packet<? super ClientGamePacketListener>> send) {
        if (!viewer.teamSent) {
            send.accept(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(viewer.team, true));
            viewer.teamSent = true;
        }
        stand.member = model.getStringUUID();
        viewer.scoreboard.addPlayerToTeam(stand.member, viewer.team);
        send.accept(ClientboundSetPlayerTeamPacket.createPlayerPacket(viewer.team, stand.member, ClientboundSetPlayerTeamPacket.Action.ADD));
    }

    private static void leaveTeam(StandInViewer viewer, StandInStand stand, Consumer<Packet<? super ClientGamePacketListener>> send) {
        if (stand.member == null) return;
        if (viewer.scoreboard.getPlayersTeam(stand.member) == viewer.team) viewer.scoreboard.removePlayerFromTeam(stand.member, viewer.team);
        if (viewer.teamSent) send.accept(ClientboundSetPlayerTeamPacket.createPlayerPacket(viewer.team, stand.member, ClientboundSetPlayerTeamPacket.Action.REMOVE));
        stand.member = null;
    }

    /**
     * Where each target's figure stands on one viewer's courtyard page, read from the hunt display once a tick and only
     * when something asks.
     */
    private final class Figures {
        private final StandInViewer viewer;
        private Map<UUID, Vec3> figures;
        Figures(StandInViewer viewer) { this.viewer = viewer; }
        Vec3 of(UUID target) {
            if (figures == null) figures = router.projections().figures(viewer.owner);
            return figures.get(target);
        }
    }

    /** The stand-in turns to the figure of its first tether's target on this viewer's page; else to where it faced. */
    private void gaze(Figures figures, StandInStand stand) {
        var record = stand.record;
        var figure = record.links.isEmpty() ? null : figures.of(record.links.getFirst().target());
        if (figure == null) { stand.gazeYaw = record.point.yaw(); stand.gazePitch = 0; return; }
        var gaze = HeadTurns.toward(record.point, EYE, figure.add(0, EYE, 0), Double.MAX_VALUE, 180, MAX_PITCH);
        if (!gaze.watching()) return;
        stand.gazeYaw = gaze.yaw(); stand.gazePitch = gaze.pitch();
    }

    /**
     * The tethers whose period comes round this tick, the same for every viewer: where each starts, chest high on the
     * stand-in or on the body in camp, and whether it flows fast. A sortie's distance to its target, which decides
     * that, is read now ({@link CampStandIn#links} with the live distance), never from an older reading.
     */
    private List<Emission> emissions(MinecraftServer server, int now) {
        var out = new ArrayList<Emission>();
        for (var tether : tethers) {
            var link = tether.link();
            if ((now + tether.phase()) % link.tether().period() != 0) continue;
            var start = link.origin() == CampStandIn.Origin.BODY ? tether.owner().position().add(0, CHEST, 0)
                    : LobbyWorld.position(tether.record().point).add(0, CHEST, 0);
            boolean fast = link.fast();
            var status = tether.record() == null ? null : tether.record().status;
            if (link.tether() == CampStandIn.Tether.SORTIE && status != null && status.sortie().isPresent()) {
                var body = tether.owner();
                var quarry = server.getPlayerList().getPlayer(link.target());
                var distance = quarry != null && quarry.level() == body.level()
                        ? OptionalDouble.of(quarry.position().distanceTo(body.position())) : OptionalDouble.empty();
                var s = status.sortie().get();
                var live = new CampStandIn.Status(status.waiting(), status.watching(), Optional.of(new CampStandIn.Sortie(s.target(),
                        s.form(), s.worthLevel(), s.health(), s.maxHealth(), s.elapsedMillis(), distance)));
                fast = CampStandIn.links(live).stream().anyMatch(l -> l.target().equals(link.target()) && l.fast());
            }
            out.add(new Emission(tether, start, fast));
        }
        return out;
    }

    /**
     * One emission's particle for one viewer: a trail flowing from its start to the target's figure on this viewer's
     * page, chest high; nothing when the figure is not on that page.
     */
    private void tether(StandInViewer viewer, Figures figures, Emission emission, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var link = emission.tether().link();
        if (link.origin() == CampStandIn.Origin.BODY && emission.tether().owner().level() != viewer.owner.level()) return;
        var figure = figures.of(link.target());
        if (figure == null) return;
        var start = emission.start();
        var end = figure.add(0, CHEST, 0);
        int ticks = CampStandIn.travelTicks(start.distanceTo(end), emission.fast());
        send.accept(new ClientboundLevelParticlesPacket(new TrailParticleOption(end, link.tether().color(), ticks), true, true,
                start.x, start.y, start.z, 0, 0, 0, 0, 1));
    }

    /** How a stand-in goes where it stood: in pieces with the sound of a broken armour stand, in a puff, or simply. */
    private void exit(Exit exit, StandInStand stand, StandInViewer viewer, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var at = LobbyWorld.position(stand.point).add(0, 1, 0);
        switch (exit) {
            case SHATTER -> {
                send.accept(new ClientboundSoundPacket(Holder.direct(SoundEvents.ARMOR_STAND_BREAK), SoundSource.PLAYERS,
                        at.x, at.y, at.z, 1f, 1f, random.nextLong()));
                send.accept(new ClientboundLevelParticlesPacket(new ItemParticleOption(ParticleTypes.ITEM, drop(stand.record.role)), false, false,
                        at.x, at.y, at.z, .25f, .5f, .25f, .08f, 10));
            }
            case POOF -> send.accept(new ClientboundLevelParticlesPacket(ParticleTypes.POOF, false, false,
                    at.x, at.y, at.z, .2f, .4f, .2f, .02f, 8));
            case QUIET -> {}
        }
    }

    /** What the role drops in vanilla, whose pieces a shattered stand-in falls to. */
    static Item drop(MonsterRole role) {
        return switch (role) {
            case ZOMBIE -> Items.ROTTEN_FLESH;
            case SKELETON -> Items.BONE;
            case CREEPER -> Items.GUNPOWDER;
        };
    }

    // ---- Clicks and the replay -----------------------------------------------------------------------------------

    /** Right-clicking a stand-in says on the action bar what its monster is doing; nothing else happens. */
    @Override
    void open(ServerPlayer observer, StandInViewer viewer, StandInStand stand) { describe(observer, stand.record); }

    /** A left click says the same, when it may reach the stand-in. */
    @Override
    void strike(ServerPlayer observer, StandInViewer viewer, StandInStand stand) {
        if (router.validate(observer, viewer.round, LobbyContext.HISTORY, stand.model.position().add(0, 1, 0)) == LobbyInteractions.Result.ACCEPTED)
            describe(observer, stand.record);
    }

    private void describe(ServerPlayer observer, Record record) {
        var status = record.status;
        if (status == null) return;
        // The time out is the one thing that moves every second: read now.
        if (status.sortie().isPresent()) {
            var s = status.sortie().get();
            status = new CampStandIn.Status(status.waiting(), status.watching(), Optional.of(new CampStandIn.Sortie(s.target(), s.form(),
                    s.worthLevel(), s.health(), s.maxHealth(), elapsed(record, observer.level().getServer().getTickCount()), s.distance())));
        }
        CampStandIn.describe(record.name, status).ifPresent(line -> Notices.hint(observer, line));
    }

    /** After the statues: the team that stops them pushing, and the spyglasses raised again after their equipment. */
    @Override
    void restateAfter(StandInViewer viewer, Consumer<Packet<?>> out) {
        if (viewer.teamSent) out.accept(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(viewer.team, true));
        for (var stand : viewer.stands) {
            if (stand.model == null || stand.raisedAt < 0) continue;
            out.accept(using(stand.model, (byte) 0));
            out.accept(using(stand.model, USING_MAIN_HAND));
        }
    }
}
