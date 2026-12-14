package dev.rushorrot.lobby;

import com.mojang.datafixers.util.Pair;
import com.mojang.math.Transformation;
import dev.rushorrot.core.lobby.LobbyContext;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.monster.MonsterForm;
import dev.rushorrot.monster.mixin.CreeperPoweredAccessor;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.world.mixin.BlockDisplayAccessor;
import dev.rushorrot.world.mixin.DisplayAccessor;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.VaultBlock;
import net.minecraft.world.level.block.entity.vault.VaultState;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.TeamColor;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Courtyard models sent to each viewer as packets, without spawning entities in the lobby world. */
public final class LobbyRoleModels {
    /** A free creeper, a chained one, one let out for a price, and one a second payment called lightning down on. */
    enum CreeperState {
        NATIVE, LOCKED, UNLOCKED, CHARGED;
        boolean chained() { return this == LOCKED; }
        boolean paid() { return this == UNLOCKED || this == CHARGED; }
    }
    /** {@code price}: what the next right-click costs, or 0 when it only selects the role. */
    record CreeperBooth(CreeperState state, int price) {
        static final CreeperBooth NATIVE = new CreeperBooth(CreeperState.NATIVE, 0);
    }

    private record Model(LobbyFunction function, Point point, Mob mob) {}
    /**
     * One chain segment or the lock on a locked booth creeper, posed in the booth's frame: the display shares the
     * creeper's position and yaw, so +Z is the creeper's front and Y is height above its feet.
     */
    private record Link(Display.BlockDisplay display, boolean chain, Vector3fc center, Quaternionfc rotation, Vector3fc scale) {
        /**
         * Slid {@code slide} blocks round the creeper's body and let out by {@code strain} around its chest. Sliding
         * along the face a link lies on, rather than turning about the spine, keeps the chain off the unturning body.
         */
        Transformation posed(float slide, float strain) {
            var moved = new Vector3f(center).sub(CHEST).mul(strain).add(CHEST).add(around().mul(slide));
            return frame(moved, rotation, new Vector3f(scale).mul(strain));
        }

        /**
         * Slid off onto the booth floor clear of the feet: a chain tips over and lies flat, the lock lands squashed in
         * front of the toes. Left where they hung, the front and back pieces would land inside the legs and vanish.
         */
        Transformation fallen() {
            boolean face = facing();
            float z = Math.copySign(LEG_REACH + (chain ? CHAIN_REACH : scale.z() / 2 + .02f), center.z());
            var floor = new Vector3f(center.x(), 0, face ? z : center.z());
            if (!chain) {
                var flat = new Vector3f(scale.x(), scale.y() * .3f, scale.z());
                return frame(floor.add(0, flat.y / 2, 0), rotation, flat);
            }
            var axis = rotation.transform(new Vector3f(0, 1, 0));
            var level = new Vector3f(axis.x, 0, axis.z);
            if (level.lengthSquared() < 1e-4f) level.set(1, 0, 0);
            var lying = new Quaternionf().rotationTo(new Vector3f(0, 1, 0), level.normalize());
            return frame(floor.add(0, CHAIN_LIE, 0), lying, scale);
        }

        /** Whether the link hangs on the creeper's front or back rather than on one of its sides. */
        private boolean facing() { return Math.abs(center.z()) >= BODY_HALF_DEPTH; }

        /** The way round the body, turning left seen from above: along the face this link lies on. */
        private Vector3f around() {
            return facing() ? new Vector3f(Math.signum(center.z()), 0, 0) : new Vector3f(0, 0, -Math.signum(center.x()));
        }
    }
    /** The chains and lock on one booth creeper, and when that creeper next struggles against them. */
    private static final class Shackles {
        final Model creeper;
        final List<Link> links;
        /** Server tick at which the next struggle is due. */
        int struggleAt;
        /** Server tick at which the running struggle began, or -1. */
        int struggleFrom = -1;
        Shackles(Model creeper, List<Link> links, int struggleAt) {
            this.creeper = creeper;
            this.links = links;
            this.struggleAt = struggleAt;
        }
    }
    private static final class Viewer {
        final ServerPlayer owner;
        final ServerGamePacketListenerImpl connection;
        /** The client level the models were spawned into; see {@link ClientLevelLoad#ror$levelEpoch()}. */
        final int epoch;
        final UUID round;
        final List<Point> creeperPoints;
        final Map<Integer, Model> models = new LinkedHashMap<>();
        final List<Shackles> shackles = new ArrayList<>();
        /** Chains and locks still playing their fall after an unlock, removed at {@link #fallenAt}. */
        List<Entity> fallen = List.of();
        int fallenAt;
        /** Server tick at which a refused creeper stops swelling, or -1. */
        int hissUntil = -1;
        /** The shackles a hissing creeper is straining, let back in when it calms. */
        Shackles strained;
        /** Server tick until which booth clicks are dropped, so the held click that unlocked does not also pay for the charge. */
        int deafUntil;
        CreeperBooth creeper;
        PlayerTeam goldTeam;
        boolean open;
        Viewer(ServerPlayer owner, UUID round, List<Point> creeperPoints, CreeperBooth creeper, boolean open) {
            this.owner = owner;
            this.connection = owner.connection;
            this.epoch = ClientLevelLoad.epoch(owner);
            this.round = round;
            this.creeperPoints = creeperPoints;
            this.creeper = creeper;
            this.open = open;
        }
        void add(Model model) { models.put(model.mob.getId(), model); }
        List<Model> creepers() {
            return models.values().stream().filter(model -> model.function == LobbyFunction.ROLE_CREEPER).toList();
        }
        IntStream ids() {
            return IntStream.concat(models.keySet().stream().mapToInt(Integer::intValue),
                    Stream.concat(links().map(Link::display), fallen.stream()).mapToInt(Entity::getId));
        }
        Stream<Link> links() { return shackles.stream().flatMap(shackled -> shackled.links.stream()); }
    }

    /**
     * The plain models: every role booth, in declaration order, but the creeper's, which stands shackled apart; then the
     * witch merchant and the wandering trader.
     */
    private static final List<LobbyFunction> NATIVE_MODELS = Stream.concat(Arrays.stream(LobbyFunction.values())
            .filter(function -> function.monsterRole().isPresent() && function != LobbyFunction.ROLE_CREEPER),
            Stream.of(LobbyFunction.MERCHANT, LobbyFunction.TRADER)).toList();
    static final String CREEPER_TEAM_PREFIX = "ror_creeper_booth_";
    private static final int BUNDLE_LIMIT = 4000;
    /**
     * The chains wrap the creeper's own body ({@code CreeperModel}: 8 x 12 x 4 pixels between its legs and head), so
     * they stay well inside the booth's 1x1x2 column, the only space a lobby pack promises around a model point.
     */
    private static final float BODY_HALF_WIDTH = .25f, BODY_HALF_DEPTH = .125f, BODY_BOTTOM = .375f, BODY_TOP = 1.125f;
    /** How far the front legs reach forward, and the hind legs back, from the creeper's middle. */
    private static final float LEG_REACH = .375f;
    private static final Vector3fc CHEST = new Vector3f(0, .75f, 0);
    /** Chain block scale: its 3-pixel links come out about 1.3 creeper pixels wide; segments keep the links square. */
    private static final float CHAIN = .45f;
    /** How far a chain's crossed planes reach out from its axis, so the chain sits on the body rather than in it. */
    private static final float CHAIN_REACH = CHAIN * 1.5f / 16 * (float) Math.sqrt(.5) + .005f;
    private static final float CHAIN_LIE = CHAIN_REACH;
    private static final BlockState CHAIN_STATE = Blocks.IRON_CHAIN.defaultBlockState().setValue(ChainBlock.AXIS, Direction.Axis.Y);
    private static final int FALL_TICKS = 8;
    /** A struggle comes every 5 to 10 seconds, and only while the viewer is close enough to be watched. */
    private static final int STRUGGLE_MIN = 100, STRUGGLE_SPREAD = 100, STRUGGLE_TICKS = 8;
    /** How far the chains slide round the body, and the head turns, each way in a struggle. */
    private static final float STRUGGLE_SLIDE = .03f, STRUGGLE_SHAKE = 20;
    /** How far the chains give as a refused creeper swells; it only widens a few percent in 14 ticks. */
    private static final float STRAIN = 1.06f;
    private static final int STRAIN_TICKS = 3, SLACK_TICKS = 5;
    /** Well short of the 30 ticks a creeper swells before it would burst. */
    private static final int HISS_TICKS = 14;
    /** A native held right-click repeats every 4 ticks. */
    private static final int DEAF_TICKS = 20;
    private static final double WATCH_RANGE = 8;
    private static final float WATCH_YAW = 60, WATCH_PITCH = 30;
    private final LobbyInteractions router;
    private final Map<UUID, Viewer> displays = new HashMap<>();
    private static int lastNativeId = -1;

    LobbyRoleModels(LobbyInteractions router) { this.router = router; }

    /** Clickable IDs belong to this exact connection and round, like the human hunt projections. */
    public Map<LobbyFunction, List<Integer>> view(ServerPlayer observer) {
        router.requireThread();
        var display = current(observer);
        if (display == null) return Map.of();
        var ids = new EnumMap<LobbyFunction, List<Integer>>(LobbyFunction.class);
        display.models.forEach((id, model) -> ids.computeIfAbsent(model.function, ignored -> new ArrayList<>()).add(id));
        ids.replaceAll((function, list) -> List.copyOf(list));
        return Collections.unmodifiableMap(ids);
    }

    /** The chains and locks a locked creeper booth currently shows this viewer; empty in any other state. */
    public List<Integer> shackles(ServerPlayer observer) {
        router.requireThread();
        var display = current(observer);
        if (display == null) return List.of();
        return display.links().map(link -> link.display.getId()).toList();
    }

    void tick(MinecraftServer server) {
        router.requireThread();
        for (var display : List.copyOf(displays.values())) {
            // A display the client may have dropped is rebuilt below with fresh IDs, in this same tick.
            if (!available(display.owner, display.round) || current(display.owner) != display) remove(display.owner);
        }
        var round = router.round();
        boolean open = LobbyRuntime.courtyardOpen(server);
        int now = server.getTickCount();
        boolean sparkle = now % 40 == 0;
        for (var display : displays.values()) {
            // One bundle a tick, so the many chain links of a struggle or a fall all start moving on the same client tick.
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            Consumer<Packet<? super ClientGamePacketListener>> send = packets::add;
            var creeper = LobbyRuntime.creeperBooth(display.owner);
            if (display.open != open || !display.creeper.equals(creeper)) {
                for (var model : display.models.values()) {
                    if (display.open == open && model.function != LobbyFunction.ROLE_CREEPER) continue;
                    name(model, open, creeper);
                    metadata(model.mob, send);
                }
            }
            display.open = open;
            if (!display.fallen.isEmpty() && now >= display.fallenAt) {
                send.accept(new ClientboundRemoveEntitiesPacket(display.fallen.stream().mapToInt(Entity::getId).toArray()));
                display.fallen = List.of();
            }
            if (display.hissUntil >= 0 && now >= display.hissUntil) calm(display, send);
            if (display.creeper.state != creeper.state) restate(display, creeper, now, packets);
            else if (sparkle && creeper.state.paid()) {
                for (var point : display.creeperPoints) send.accept(particles(point, creeper.state, false));
            }
            display.creeper = creeper;
            watch(display, now, send);
            bundle(display, packets);
        }
        for (var observer : server.getPlayerList().getPlayers()) {
            if (!available(observer, round) || displays.containsKey(observer.getUUID())) continue;
            var plan = LobbyWorld.open(server).plan();
            var points = plan.models(LobbyFunction.ROLE_CREEPER).stream().map(placed -> placed.point()).toList();
            var display = new Viewer(observer, round, points, LobbyRuntime.creeperBooth(observer), open);
            for (var function : NATIVE_MODELS) for (var placed : plan.models(function)) display.add(nativeModel(observer, function, placed.point()));
            for (var point : points) display.add(nativeModel(observer, LobbyFunction.ROLE_CREEPER, point));
            displays.put(observer.getUUID(), display);
            for (var model : display.models.values()) name(model, open, display.creeper);
            spawnModels(display, display.connection::send);
            dress(display, CreeperState.NATIVE, now, display.connection::send);
        }
    }

    /**
     * The packets that bring a client that has only the server's own state to what {@code observer}'s client is shown
     * of the courtyard models right now, none of which the world holds: every model, chain, lock and falling piece this
     * exact connection shows, as it shows them now, then the gold team of paid booths. Empty while this connection shows
     * none ({@link #current}). Server thread; it only reads, and sends nothing.
     */
    public List<Packet<?>> restatement(ServerPlayer observer) {
        var display = current(observer);
        if (display == null) return List.of();
        var packets = new ArrayList<Packet<?>>();
        spawnModels(display, packets::add);
        // Each piece's data is its current pose; the creepers' data their current glow, charge and swell.
        spawnLinks(display, packets::add);
        display.fallen.forEach(piece -> spawn(piece, packets::add));
        // After the creepers, as live: a client finds an entity's team by its UUID when it draws it, in either order.
        if (display.goldTeam != null) packets.add(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(display.goldTeam, true));
        return packets;
    }

    private static void spawnModels(Viewer display, Consumer<Packet<? super ClientGamePacketListener>> send) {
        for (var model : display.models.values()) spawn(model.mob, send);
    }

    private static void spawnLinks(Viewer display, Consumer<Packet<? super ClientGamePacketListener>> send) {
        display.links().forEach(link -> spawn(link.display, send));
    }

    /** The booth keeps its creeper through every state; only the chains, the gold glow and the charge around it change. */
    private static void restate(Viewer display, CreeperBooth next, int now, List<Packet<? super ClientGamePacketListener>> packets) {
        var before = display.creeper.state;
        if (before.chained() && !next.state.chained()) {
            calm(display, packets::add);
            if (next.state.paid()) {
                fall(display, now, packets);
                display.deafUntil = now + DEAF_TICKS;
            } else packets.add(new ClientboundRemoveEntitiesPacket(display.links().mapToInt(link -> link.display.getId()).toArray()));
            display.shackles.clear();
        }
        if (before.paid() && !next.state.paid() && display.goldTeam != null) {
            packets.add(ClientboundSetPlayerTeamPacket.createRemovePacket(display.goldTeam));
            display.goldTeam = null;
        }
        // Lightning strikes a creeper already let out; one found charged on arrival, or chained again, just changes.
        if (before == CreeperState.UNLOCKED && next.state == CreeperState.CHARGED) {
            for (var point : display.creeperPoints) packets.add(strike(display.owner, point));
        }
        display.creeper = next;
        dress(display, before, now, packets::add);
    }

    private static void bundle(Viewer display, List<Packet<? super ClientGamePacketListener>> packets) {
        // A native client rejects a bundle above 4096 packets; a lobby with many booths spans several, still in order.
        for (int from = 0; from < packets.size(); from += BUNDLE_LIMIT)
            display.connection.send(new ClientboundBundlePacket(packets.subList(from, Math.min(packets.size(), from + BUNDLE_LIMIT))));
    }

    /** Brings the already spawned creepers and what surrounds them from {@code before} to the current booth state. */
    private static void dress(Viewer display, CreeperState before, int now, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var creepers = display.creepers();
        if (creepers.isEmpty()) return;
        var state = display.creeper.state;
        if (state.chained() && !before.chained()) {
            // A spent ticket chains the creeper again at once; only the unlock is animated.
            for (var model : creepers) display.shackles.add(new Shackles(model, shackle(display.owner, model.point),
                    nextStruggle(display.owner, now)));
            spawnLinks(display, send);
        }
        for (var model : creepers) {
            model.mob.setGlowingTag(state.paid());
            model.mob.getEntityData().set(CreeperPoweredAccessor.ror$poweredData(), state == CreeperState.CHARGED);
            changed(model.mob, send);
        }
        if (state.paid() && display.goldTeam == null) {
            var scoreboard = new Scoreboard();
            // All booths for this viewer share a team, with only this connection's fake UUIDs.
            var team = scoreboard.addPlayerTeam(CREEPER_TEAM_PREFIX + creepers.getFirst().mob.getId());
            team.setColor(Optional.of(TeamColor.GOLD));
            for (var model : creepers) scoreboard.addPlayerToTeam(model.mob.getStringUUID(), team);
            send.accept(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
            display.goldTeam = team;
        }
    }

    /** A lightning bolt only this viewer is sent ({@link dev.rushorrot.notice.ClientEffects#lightning}). */
    private static Packet<? super ClientGamePacketListener> strike(ServerPlayer observer, Point point) {
        var bolt = new LightningBolt(EntityTypes.LIGHTNING_BOLT, observer.level());
        place(bolt, point, 0);
        return dev.rushorrot.notice.ClientEffects.lightning(bolt);
    }

    /**
     * The paid-for lock springs open and the chains slide off the creeper onto the booth floor, then {@link #tick} removes
     * the pieces.
     */
    private static void fall(Viewer display, int now, List<Packet<? super ClientGamePacketListener>> packets) {
        display.links().forEach(link -> {
            if (!link.chain) ((BlockDisplayAccessor) link.display).ror$setBlockState(lock(VaultState.UNLOCKING));
            pose(link, link.fallen(), FALL_TICKS, packets::add);
        });
        if (!display.fallen.isEmpty())
            packets.add(new ClientboundRemoveEntitiesPacket(display.fallen.stream().mapToInt(Entity::getId).toArray()));
        display.fallen = display.links().<Entity>map(Link::display).toList();
        display.fallenAt = now + FALL_TICKS + 2;
        for (var point : display.creeperPoints) {
            packets.add(particles(point, CreeperState.UNLOCKED, true));
            packets.add(new ClientboundSoundPacket(Holder.direct(SoundEvents.VAULT_OPEN_SHUTTER), SoundSource.BLOCKS,
                    point.x(), point.y() + .75, point.z(), 1f, 1f, display.owner.getRandom().nextLong()));
        }
    }

    /** Sends a link its new pose, played over {@code ticks}. */
    private static void pose(Link link, Transformation pose, int ticks, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var accessor = (DisplayAccessor) link.display;
        accessor.ror$setTransformationInterpolationDuration(ticks);
        // The client only starts a new interpolation when this value arrives with the transformation.
        accessor.ror$setTransformationInterpolationDelay(0);
        accessor.ror$setTransformation(pose);
        changed(link.display, send);
    }

    /**
     * Every courtyard model follows its viewer with its head, as far as it can without turning its body from where its
     * point faces. A chained creeper also jerks its head side to side every few seconds, rattling its chains round its body.
     */
    private static void watch(Viewer display, int now, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var eye = display.owner.getEyePosition();
        for (var model : display.models.values()) {
            var gaze = HeadTurns.toward(model.point, model.mob.getEyeHeight(), eye, WATCH_RANGE, WATCH_YAW, WATCH_PITCH);
            float yaw = gaze.yaw();
            var shackled = display.shackles.stream().filter(candidate -> candidate.creeper == model).findFirst().orElse(null);
            if (shackled != null) yaw += struggle(display, shackled, gaze.watching(), now, send);
            HeadTurns.turn(model.mob, yaw, gaze.pitch(), send);
        }
    }

    /** How far a chained creeper's struggle turns its head this tick; starts the next struggle when one is due. */
    private static float struggle(Viewer display, Shackles shackled, boolean watching, int now,
            Consumer<Packet<? super ClientGamePacketListener>> send) {
        var point = shackled.creeper.point;
        float shake = 0;
        if (shackled.struggleFrom < 0 && now >= shackled.struggleAt) {
            // Nobody close enough to see it: wait for the next one rather than saving it up for their approach.
            if (!watching || display.hissUntil >= 0) shackled.struggleAt = nextStruggle(display.owner, now);
            else {
                shackled.struggleFrom = now;
                send.accept(new ClientboundSoundPacket(Holder.direct(SoundEvents.CHAIN_HIT), SoundSource.HOSTILE,
                        point.x(), point.y() + .75, point.z(), .6f, .8f + display.owner.getRandom().nextFloat() * .3f,
                        display.owner.getRandom().nextLong()));
            }
        }
        if (shackled.struggleFrom >= 0) {
            int step = now - shackled.struggleFrom;
            // Left, right, settle: each phase sets the chains moving and holds the head for 3, 3 and 2 ticks.
            float side = step < 3 ? 1 : step < 6 ? -1 : 0;
            if (step == 0 || step == 3 || step == 6) {
                for (var link : shackled.links)
                    pose(link, link.posed(side * STRUGGLE_SLIDE, 1), step == 6 ? 2 : 3, send);
            }
            shake = side * STRUGGLE_SHAKE;
            if (step >= STRUGGLE_TICKS) {
                shackled.struggleFrom = -1;
                shackled.struggleAt = nextStruggle(display.owner, now);
            }
        }
        return shake;
    }

    private static int nextStruggle(ServerPlayer observer, int now) {
        return now + STRUGGLE_MIN + observer.getRandom().nextInt(STRUGGLE_SPREAD + 1);
    }

    /**
     * The nearest creeper with a price on it answers a click it cannot honour by swelling and hissing for a moment,
     * straining any chains it wears. Only the client animates the swelling: the template is never ticked, and a client
     * creeper never explodes on its own.
     */
    void hiss(ServerPlayer observer) {
        router.requireThread();
        var display = current(observer);
        if (display == null || display.creeper.price <= 0) return;
        var nearest = display.creepers().stream()
                .min(Comparator.comparingDouble(model -> model.mob.distanceToSqr(observer))).orElse(null);
        if (nearest == null) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        Consumer<Packet<? super ClientGamePacketListener>> send = packets::add;
        int now = observer.level().getServer().getTickCount();
        ((Creeper) nearest.mob).setSwellDir(1);
        changed(nearest.mob, send);
        var point = nearest.point;
        send.accept(new ClientboundSoundPacket(Holder.direct(SoundEvents.CREEPER_PRIMED), SoundSource.HOSTILE,
                point.x(), point.y() + 1, point.z(), 1f, .5f, observer.getRandom().nextLong()));
        var shackled = display.shackles.stream().filter(candidate -> candidate.creeper == nearest).findFirst().orElse(null);
        // A held click repeats every 4 ticks; chains already strained just stay so; resending the same pose would only
        // restart its interpolation and make them pulse.
        if (shackled != null && display.strained != shackled) {
            if (display.strained != null) slacken(display.strained, send);
            shackled.struggleFrom = -1;
            shackled.struggleAt = nextStruggle(observer, now);
            for (var link : shackled.links) pose(link, link.posed(0, STRAIN), STRAIN_TICKS, send);
            display.strained = shackled;
            send.accept(new ClientboundSoundPacket(Holder.direct(SoundEvents.CHAIN_PLACE), SoundSource.HOSTILE,
                    point.x(), point.y() + .75, point.z(), .8f, .6f, observer.getRandom().nextLong()));
        }
        display.hissUntil = now + HISS_TICKS;
        bundle(display, packets);
    }

    private static void calm(Viewer display, Consumer<Packet<? super ClientGamePacketListener>> send) {
        if (display.hissUntil < 0) return;
        display.hissUntil = -1;
        for (var model : display.creepers()) {
            ((Creeper) model.mob).setSwellDir(-1);
            changed(model.mob, send);
        }
        if (display.strained != null) slacken(display.strained, send);
        display.strained = null;
    }

    private static void slacken(Shackles shackled, Consumer<Packet<? super ClientGamePacketListener>> send) {
        for (var link : shackled.links) pose(link, link.posed(0, 1), SLACK_TICKS, send);
    }

    private static Model nativeModel(ServerPlayer observer, LobbyFunction function, Point point) {
        // Templates bypass spawn admission: the peaceful lobby never spawns a live mob.
        // A role booth shows its role's base form, an archer with its bow.
        var form = function.monsterRole().map(MonsterForm::base).orElse(null);
        Mob entity = form != null ? form.type.create(observer.level(), new EntitySpawnRequest(EntitySpawnReason.COMMAND, true))
                : function == LobbyFunction.MERCHANT ? new Witch(EntityTypes.WITCH, observer.level())
                : function == LobbyFunction.TRADER ? new WanderingTrader(EntityTypes.WANDERING_TRADER, observer.level())
                : null;
        if (entity == null) throw new IllegalStateException("Not a model function");
        place(entity, point, 0);
        entity.setYHeadRot(point.yaw());
        entity.setNoAi(true); entity.setNoGravity(true); entity.setSilent(true);
        entity.setCustomNameVisible(true);
        if (form != null && form.archer()) entity.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
        return new Model(function, point, entity);
    }

    /**
     * Chains wrapped round the creeper's body below its turning head: an X across its front, another across its back,
     * and a belt round its waist, all meeting on its chest where a small vault hangs as the lock.
     */
    private static List<Link> shackle(ServerPlayer observer, Point point) {
        var links = new ArrayList<Link>();
        float front = BODY_HALF_DEPTH + CHAIN_REACH, side = BODY_HALF_WIDTH + CHAIN_REACH;
        float low = BODY_BOTTOM + .05f, high = BODY_TOP - .05f, waist = CHEST.y();
        for (float face : new float[]{front, -front}) {
            // The two strands of an X stand a hair apart so they never fight over the same pixels where they cross.
            float apart = Math.copySign(.01f, face);
            strand(links, observer, point, new Vector3f(-BODY_HALF_WIDTH, low, face), new Vector3f(BODY_HALF_WIDTH, high, face));
            strand(links, observer, point, new Vector3f(BODY_HALF_WIDTH, low, face + apart),
                    new Vector3f(-BODY_HALF_WIDTH, high, face + apart));
            float belt = face - apart / 2;
            strand(links, observer, point, new Vector3f(-side, waist, belt), new Vector3f(side, waist, belt));
        }
        for (float x : new float[]{side, -side})
            strand(links, observer, point, new Vector3f(x, waist, -front), new Vector3f(x, waist, front));
        var lockScale = new Vector3f(.2f, .2f, .1f);
        var lockCenter = new Vector3f(0, waist - lockScale.y / 2, front + CHAIN_REACH + lockScale.z / 2);
        links.add(link(observer, point, lock(VaultState.ACTIVE), false, lockCenter, new Quaternionf(), lockScale));
        return List.copyOf(links);
    }

    /** A chain from {@code from} to {@code to}, cut into segments about as long as the chain is wide. */
    private static void strand(List<Link> links, ServerPlayer observer, Point point, Vector3f from, Vector3f to) {
        var along = new Vector3f(to).sub(from);
        float length = along.length();
        int segments = Math.max(1, Math.round(length / CHAIN));
        var rotation = new Quaternionf().rotationTo(new Vector3f(0, 1, 0), new Vector3f(along).normalize());
        var scale = new Vector3f(CHAIN, length / segments, CHAIN);
        for (int i = 0; i < segments; i++) {
            var center = new Vector3f(along).mul((i + .5f) / segments).add(from);
            links.add(link(observer, point, CHAIN_STATE, true, center, rotation, scale));
        }
    }

    private static Link link(ServerPlayer observer, Point point, BlockState state, boolean chain, Vector3fc center,
            Quaternionfc rotation, Vector3fc scale) {
        return new Link(blockDisplay(observer, point, state, frame(center, rotation, scale)), chain,
                new Vector3f(center), new Quaternionf(rotation), new Vector3f(scale));
    }

    /** The lock's face, keyhole forward: lit while locked, open once paid. */
    private static BlockState lock(VaultState state) {
        return Blocks.VAULT.defaultBlockState().setValue(VaultBlock.FACING, Direction.SOUTH).setValue(VaultBlock.STATE, state);
    }

    /** A unit block scaled and turned about its own middle, which lands on {@code center}. */
    private static Transformation frame(Vector3fc center, Quaternionfc rotation, Vector3fc scale) {
        var corner = new Vector3f(center).sub(rotation.transform(new Vector3f(scale).mul(.5f), new Vector3f()));
        return new Transformation(corner, new Quaternionf(rotation), new Vector3f(scale), null);
    }

    private static Display.BlockDisplay blockDisplay(ServerPlayer observer, Point point, BlockState state, Transformation transform) {
        var block = new Display.BlockDisplay(EntityTypes.BLOCK_DISPLAY, observer.level());
        place(block, point, 0);
        ((BlockDisplayAccessor) block).ror$setBlockState(state);
        ((DisplayAccessor) block).ror$setTransformation(transform);
        return block;
    }

    private static void place(Entity entity, Point point, double height) {
        if (entity.getId() <= lastNativeId) throw new IllegalStateException("Native entity IDs exhausted; restart required");
        lastNativeId = entity.getId();
        entity.setPos(point.x(), point.y() + height, point.z());
        entity.setYRot(point.yaw());
    }

    private static ClientboundLevelParticlesPacket particles(Point point, CreeperState state, boolean burst) {
        var kind = state == CreeperState.CHARGED ? ParticleTypes.ELECTRIC_SPARK : ParticleTypes.WAX_ON;
        return new ClientboundLevelParticlesPacket(kind, false, false, point.x(), point.y() + .8, point.z(),
                burst ? .33f : .25f, burst ? .45f : .3f, burst ? .33f : .25f, .02f, burst ? 20 : 3);
    }

    private static void spawn(Entity entity, Consumer<Packet<? super ClientGamePacketListener>> send) {
        send.accept(new ClientboundAddEntityPacket(entity.getId(), entity.getUUID(), entity.getX(), entity.getY(),
                entity.getZ(), entity.getXRot(), entity.getYRot(), entity.getType(), 0, Vec3.ZERO, entity.getYHeadRot()));
        metadata(entity, send);
        if (entity instanceof Mob mob && !mob.getMainHandItem().isEmpty()) {
            send.accept(new ClientboundSetEquipmentPacket(mob.getId(),
                    List.of(Pair.of(EquipmentSlot.MAINHAND, mob.getMainHandItem().copy()))));
        }
    }

    private static void metadata(Entity entity, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var values = entity.getEntityData().getNonDefaultValues();
        if (values != null) send.accept(new ClientboundSetEntityDataPacket(entity.getId(), values));
    }

    /** Sends what changed since the last call, including values that went back to their default. */
    private static void changed(Entity entity, Consumer<Packet<? super ClientGamePacketListener>> send) {
        var values = entity.getEntityData().packDirty();
        if (values != null) send.accept(new ClientboundSetEntityDataPacket(entity.getId(), values));
    }

    /** Outside a personal hunt the name tag says when the model works, instead of a sign beside it. */
    private static void name(Model model, boolean open, CreeperBooth booth) {
        String who = model.function.monsterRole().map(MonsterForm::label)
                .orElseGet(() -> switch (model.function) {
                    case MERCHANT -> "女巫商人";
                    case TRADER -> "流浪商人";
                    default -> throw new IllegalStateException("Not a model function");
                });
        String what = "右键选择角色";
        if (!open) what = "极限挑战时开放";
        else if (model.function == LobbyFunction.MERCHANT || model.function == LobbyFunction.TRADER) what = "右键交易";
        else if (model.function == LobbyFunction.ROLE_CREEPER) what = switch (booth.state) {
            case NATIVE -> what;
            case LOCKED -> booth.price + " 怪物币解锁";
            case UNLOCKED -> booth.price > 0 ? "已解锁 · 再付 " + booth.price + " 怪物币引雷" : "已解锁 · 右键选择角色";
            case CHARGED -> "已带电";
        };
        model.mob.setCustomName(Component.literal(who + " · " + what));
    }

    private boolean available(ServerPlayer observer, UUID round) {
        // Same availability gate as the former lecterns; the existing facility action owns role restrictions.
        return router.validate(observer, round, LobbyContext.RULES, observer.getEyePosition()) == LobbyInteractions.Result.ACCEPTED;
    }

    LobbyInteractions.Result click(ServerPlayer observer, ServerboundInteractPacket packet) {
        var display = current(observer);
        if (display == null) return LobbyInteractions.Result.UNREGISTERED;
        var model = display.models.get(packet.entityId());
        if (model == null) return LobbyInteractions.Result.UNREGISTERED;
        var result = router.validate(observer, display.round, LobbyContext.RULES, model.mob.position().add(0, .5, 0));
        var hit = packet.location();
        if (result == LobbyInteractions.Result.ACCEPTED && (packet.hand() != InteractionHand.MAIN_HAND
                || hit != null && (!Double.isFinite(hit.lengthSqr()) || hit.lengthSqr() > 9)))
            result = LobbyInteractions.Result.INPUT;
        if (result == LobbyInteractions.Result.ACCEPTED && model.function == LobbyFunction.ROLE_CREEPER
                && observer.level().getServer().getTickCount() < display.deafUntil) return result;
        if (result == LobbyInteractions.Result.ACCEPTED) LobbyRuntime.activate(observer, model.function, null, true);
        return result;
    }

    /** This exact connection's display, as long as no respawn packet since it spawned may have dropped its models. */
    private Viewer current(ServerPlayer observer) {
        var display = displays.get(observer.getUUID());
        return display != null && display.owner == observer && display.connection == observer.connection
                && display.epoch == ClientLevelLoad.epoch(observer) ? display : null;
    }

    void remove(ServerPlayer observer) {
        router.requireThread();
        var display = displays.get(observer.getUUID());
        if (display == null || display.owner != observer) return;
        displays.remove(observer.getUUID());
        if (!display.connection.isAcceptingMessages()) return;
        // Entities disappear on dimension changes; teams live on the original connection's scoreboard.
        if (display.goldTeam != null) display.connection.send(ClientboundSetPlayerTeamPacket.createRemovePacket(display.goldTeam));
        if (display.connection == observer.connection && LobbyWorld.isLobby(observer.level()))
            display.connection.send(new ClientboundRemoveEntitiesPacket(display.ids().toArray()));
    }

    void clear() { router.requireThread(); for (var display : List.copyOf(displays.values())) remove(display.owner); }
}
