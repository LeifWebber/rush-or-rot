package dev.rushorrot.revival;

import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.LooseTotem;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemDropSpot;
import dev.rushorrot.core.round.TotemPlace;
import dev.rushorrot.core.round.TotemDrop;
import dev.rushorrot.core.round.TotemExpiry;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.RoundAudience;
import dev.rushorrot.round.RoundSession;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.component.DamageResistant;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.TeamColor;

/**
 * Revival totems lying in the world (docs/plan/复生图腾掉落.md 2.3, 2.4; docs/plan/复生图腾守恒.md 1.1 to 1.5): every
 * hardcore human life that ends, and every revival totem that saves one, releases a totem that no monster earned, at
 * the moment of the death or the save ({@link TotemDrop#release}). Any human of the round or monster out hunting may
 * take it, except the very human life that released it ({@link LooseTotem#ownedBy}). The committed round's
 * {@code looseTotems} registry is the only proof a floor totem may be taken, and a floor totem is known by its drop
 * token alone, never by its entity object: a chunk unload removes the object and a portal replaces it.
 *
 * <p>The platform judges the release at the death or the save, and the engine judges it again on commit, against a round
 * that may have changed in between (the killing monster revived at the altar while its leftover struck). Every release
 * therefore prepares a drop, and the engine's judgement alone decides whether it lies in the world: one judged a
 * monster's kill is <em>held</em>, not spawned, and spawned where it was prepared only if the commit registers it after all;
 * one judged dropped is spawned at once and removed if the commit pays it to a monster instead.
 *
 * <p>A drop goes through two states. <em>Pending</em> (memory only): spawned (or held) at the death or the save, its event
 * not committed yet; touching it does nothing and the patrol leaves it alone. <em>Registered</em>: the committed snapshot lists its
 * token; it can be taken once {@link #PICKUP_DELAY_NANOS} have passed since it was registered, until the round ends.
 * The entity never despawns on its own ({@code setUnlimitedLifetime}): vanilla's lifetime counts entity ticks, which a faster tick rate or a paused race with chunks still simulating would run ahead of the
 * registry, so the patrol alone removes it once its registration is gone. A pending drop
 * whose death committed without registering it (vetoed on commit, a settling or round-ending batch, a failed commit,
 * another round) is removed, and only a registered drop is announced. Registration lives in the snapshot, so it
 * survives a restart or a checkpoint restore together with the world; a pending drop does not, and is swept.
 *
 * <p>Every floor totem refuses native pickup, hoppers and mobs ({@code setNeverPickUp}); a player takes one through a
 * committed {@code TOTEM_PICKUP} first, as camp coins do. Its gold outline comes from a team that exists in packets
 * only ({@value #TEAM}), whose members are the drops' entity UUIDs; the server scoreboard is never written. A drop
 * whose death was below the world lies where the fall began; a registered drop the void takes returns once to where it
 * was dropped, then to the dimension's arrival point ({@link #returnFromVoid}). Wherever a registered drop goes (the
 * void, water, a fall, a portal), the patrol brings its registration along ({@link #follow}).
 */
public final class TotemDrops {
    /** The packet-only team that gives floor totems their gold glow. */
    public static final String TEAM = "ror_totem_drop";
    /**
     * Like the 40 ticks of {@code Inventory.dropAll}, two seconds since registration: nobody snatches a drop the instant
     * its owner falls. Counted in race time, whose registry survives a restart or a reload, or else in server time since
     * this server saw it registered ({@link #takeable}): race time stands still in a rescue, an administrator's pause and
     * a race without a connected human, and the drop of the death that opened a rescue would otherwise never be takeable.
     */
    static final long PICKUP_DELAY_NANOS = 2_000_000_000L;
    static final String PICKUP_TIP = "获得复生图腾 · 拿在手上阵亡时原地复生";
    private static final String PICKUP_TAUGHT = "revival_totem_pickup";
    private static final String DROP_TOLD = "revival_totem_drop";
    private static final String FORCED_TOLD = "revival_totem_forced";
    private static final String OWN_TOLD = "revival_totem_own";
    static final String OWN_TIP = "这是你用掉的复生图腾，自己捡不回来";
    /**
     * How far, in blocks, a registered drop may lie from its registration before the patrol moves the registration
     * ({@link #follow}). A drop carried by flowing water is not re-registered every second, and an offset this small
     * means nothing to the {@link TotemAttendance} radius (128 blocks by default) nor to the locator bar.
     */
    static final int FOLLOW_SLACK_BLOCKS = 8;

    /** What the floor totems read from and ask of the round runtime. */
    public interface Access {
        /** The committed round projected to now ({@code RoundSession.view}): its registry and race clock decide. */
        Optional<RoundSnapshot> view();
        /** False once the session can no longer commit a pending death (failed, stopping): pending drops are void. */
        boolean open();
        /** {@link RevivalTotems#projectsHuman}: only a human whose inventory shows the balance may take a totem. */
        boolean collects(ServerPlayer player);
        /** A monster's body out hunting that may act now: the only monster that may take a totem. */
        boolean hunts(ServerPlayer player);
        /** Re-projects the taker's stack once the pickup is committed. */
        void refresh(ServerPlayer player);
        /** {@code RoundSession.requestLooseTotemPickup}. */
        void requestPickup(UUID round, UUID token, UUID player, int life, int sortie, Consumer<RoundSession.Reply> reply);
        /** {@code RoundSession.totemSaveDropInFlight}: the save that dropped {@code token} may still register it. */
        boolean saveInFlight(UUID token);
        /**
         * {@code RoundSession.looseTotemMoved}: asks the round to register that {@code token} now lies at {@code place};
         * asked again every patrol until the registration reads it, so it may be a no-op.
         */
        void relocate(UUID round, UUID token, TotemPlace place);
        /** A monotonic server clock, in nanoseconds, for the pickup delay while race time stands still. */
        default long nanoTime() { return System.nanoTime(); }
    }

    /** Where a floor totem lies, or is to lie. */
    public record Place(ServerLevel level, Vec3 at) {
        public Place { Objects.requireNonNull(level); Objects.requireNonNull(at); }
    }

    /**
     * A drop prepared at a death of {@code victim}'s human life {@code life}, or at a save of it ({@code save}), whose
     * event has not committed yet; {@code paid} when it was judged a monster's kill then, so it is held rather than
     * spawned. Once registered, where it lies is read from the snapshot ({@link LooseTotem#place}), which a restart keeps.
     */
    private record Pending(UUID round, UUID victim, int life, boolean save, boolean paid) {}

    private static final Map<MinecraftServer, TotemDrops> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    /** In death order, so an announcement names the first victim of its batch. */
    private final Map<UUID, Pending> pending = new LinkedHashMap<>();
    /** Where each prepared drop is to be spawned once its event is captured; a commit inside the capture keeps it. */
    private final Map<UUID, Place> unspawned = new HashMap<>();
    /** Where each captured drop judged a monster's kill would lie, spawned there only if its commit registers it anyway. */
    private final Map<UUID, Place> held = new HashMap<>();
    /** Tokens whose pickup is being committed; a second toucher waits for the answer. */
    private final Set<UUID> claimed = new HashSet<>();
    /**
     * {@link Access#nanoTime} when this server first saw each token registered: at the commit that registered it, or,
     * for one registered before a restart, at the first patrol or touch after it. Memory only; registered tokens only.
     */
    private final Map<UUID, Long> seenRegistered = new HashMap<>();
    private final Scoreboard scoreboard = new Scoreboard();
    private PlayerTeam team = goldTeam(scoreboard);
    /** Player to the connection that last received the team: a reconnect or a new round sends it again. */
    private final Map<UUID, Object> informed = new HashMap<>();
    private UUID round;

    private TotemDrops(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new TotemDrops(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /**
     * Normal shutdown, before the worlds are saved: the session drains its queued events afterwards without telling any
     * listener, so a held drop its death batch registers then would never be spawned, its registration left pointing at
     * nothing after the restart. Each held drop is spawned now instead, where it was prepared, and saved with the world:
     * the first patrol after the restart keeps the ones registered and removes the rest, as for any pending drop.
     */
    public static void prepareStop(MinecraftServer server) {
        var drops = INSTANCES.get(server);
        if (drops == null) return;
        drops.held.forEach((token, place) -> {
            var drop = drops.pending.get(token);
            if (drop != null) spawn(place, token, drop.round());
        });
        drops.held.clear();
    }

    private static PlayerTeam goldTeam(Scoreboard scoreboard) {
        var team = scoreboard.addPlayerTeam(TEAM);
        team.setColor(Optional.of(TeamColor.GOLD));
        return team;
    }

    /**
     * {@code AFTER_DEATH}, before the death is captured: the drop of every death that releases a totem
     * ({@link TotemDrop#release} against the session's committed round), whoever it is judged to go to now, since the
     * engine judges again on commit and alone decides whether it lies in the world. A death below the world drops where
     * the fall began ({@link #place}). The returned token is pending until {@link #captured}.
     */
    public static Optional<TotemDropSpot> prepareDrop(ServerPlayer victim, RoundSnapshot round, Optional<CombatOrigin> killCredit) {
        return prepare(victim, round, killCredit, false);
    }

    /**
     * In {@code TotemSave}, before the save is booked: the drop of this hit, which a revival totem is about to survive,
     * prepared as for a death ({@link #prepareDrop}), against the round as the session sees it now. The returned token is
     * pending until {@link #captured} and stays so while its save is in flight.
     */
    public static Optional<TotemDropSpot> prepareSaveDrop(ServerPlayer victim, Optional<CombatOrigin> killCredit) {
        var drops = INSTANCES.get(victim.level().getServer());
        var round = drops == null ? null : drops.access.view().orElse(null);
        return round == null ? Optional.empty() : prepare(victim, round, killCredit, true);
    }

    private static Optional<TotemDropSpot> prepare(ServerPlayer victim, RoundSnapshot round, Optional<CombatOrigin> killCredit, boolean save) {
        var drops = INSTANCES.get(victim.level().getServer());
        var participant = round.participants().get(victim.getUUID());
        if (drops == null || participant == null) return Optional.empty();
        var release = TotemDrop.release(round, victim.getUUID(), killCredit).orElse(null);
        if (release == null) return Optional.empty();
        var token = UUID.randomUUID();
        var place = place(victim);
        drops.pending.put(token, new Pending(round.roundId(), victim.getUUID(), participant.lifeSequence(), save,
                release instanceof TotemDrop.Release.ToMonster));
        drops.unspawned.put(token, place);
        return Optional.of(new TotemDropSpot(token, corePlace(place)));
    }

    /** The engine's record of {@code place}: the level's key and the block the totem lies in. */
    static TotemPlace corePlace(Place place) {
        var at = net.minecraft.core.BlockPos.containing(place.at());
        return new TotemPlace(place.level().dimension().identifier().toString(), at.getX(), at.getY(), at.getZ());
    }

    /**
     * Where a totem released by {@code victim} lies: at the body, unless nothing below it would ever stop the totem (a
     * death below the world, or in mid-air over the void, as when shot or knocked off the End island). Then it lies
     * where vanilla's {@code startingToFallPosition} says the fall began, on the nearest standing ground there. Without a
     * recorded start (a glide, a teleport), a death below the world drops at the dimension's arrival point
     * ({@link #arrival}), one in mid-air at the body, which the void then returns ({@link #returnFromVoid}).
     */
    static Place place(ServerPlayer victim) {
        var level = victim.level();
        var body = new Place(level, new Vec3(victim.getX(), victim.getEyeY() - 0.3, victim.getZ()));
        boolean below = victim.getY() < level.getMinY();
        if (!below && !overVoid(level, victim.blockPosition())) return body;
        var start = ((dev.rushorrot.revival.mixin.TotemFallStartAccessor) victim).ror$fallStart();
        if (start == null || start.y < level.getMinY()) return below ? arrival(level) : body;
        return new Place(level, ground(level, start).orElse(start));
    }

    /** Whether nothing solid and no fluid lies in the column from {@code at} down to the world's floor. */
    private static boolean overVoid(ServerLevel level, net.minecraft.core.BlockPos at) {
        if (!level.isLoaded(at)) return false;
        var cursor = at.mutable();
        for (int y = Math.min(at.getY(), level.getMaxY()); y >= level.getMinY(); y--) {
            cursor.setY(y);
            var state = level.getBlockState(cursor);
            if (!state.getCollisionShape(level, cursor).isEmpty() || !state.getFluidState().isEmpty()) return false;
        }
        return true;
    }

    /** The standing spot closest to {@code near}, within two blocks across and three down; empty over open air. */
    private static Optional<Vec3> ground(ServerLevel level, Vec3 near) {
        var origin = net.minecraft.core.BlockPos.containing(near);
        Vec3 best = null;
        for (int dy = 1; dy >= -3; dy--) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            var feet = origin.offset(dx, dy, dz);
            var floor = feet.below();
            if (!level.isLoaded(feet) || !level.getBlockState(floor).isFaceSturdy(level, floor, net.minecraft.core.Direction.UP)
                    || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()) continue;
            var at = Vec3.atBottomCenterOf(feet);
            if (best == null || at.distanceToSqr(near) < best.distanceToSqr(near)) best = at;
        }
        return Optional.ofNullable(best);
    }

    /**
     * The dimension's arrival point, always standing ground: the End's obsidian platform, otherwise the round's spawn
     * (a round level answers its bundle's respawn data, which lies in the round's Overworld).
     */
    static Place arrival(ServerLevel level) {
        if (dev.rushorrot.world.RoundWorldBundle.semanticDimension(level).equals(net.minecraft.world.level.Level.END)) {
            return new Place(level, Vec3.atBottomCenterOf(ServerLevel.END_SPAWN_POINT));
        }
        var spawn = level.getRespawnData();
        var target = level.getServer().getLevel(spawn.dimension());
        return new Place(target == null ? level : target, Vec3.atBottomCenterOf(spawn.pos()));
    }

    /**
     * After {@code captureDeath} or {@code captureTotemSave}: a captured death drops its totem at the body, in the same
     * tick as vanilla's death loot, and a booked save at the saved human's feet as its totem pops; a death the session
     * did not take, or a save it refused, drops nothing. A drop judged a monster's kill is held until its commit
     * ({@link #settle}). A commit that already ran inside the capture has decided.
     */
    public static void captured(ServerPlayer victim, UUID round, UUID token, boolean accepted) {
        var drops = INSTANCES.get(victim.level().getServer());
        if (drops == null) return;
        var place = drops.unspawned.remove(token);
        if (!accepted) { drops.pending.remove(token); return; }
        boolean registered = drops.access.view().filter(r -> r.looseTotems().containsKey(token)).isPresent();
        var pending = drops.pending.get(token);
        if (place == null || pending == null && !registered) return;
        if (!registered && pending.paid()) { drops.held.put(token, place); return; }
        drops.member(victim.level().getServer(), spawn(place, token, round));
    }

    /** The floor totem itself: fireproof, invulnerable, never picked up natively, named and glowing. */
    static ItemEntity spawn(Place place, UUID token, UUID round) {
        var level = place.level();
        var at = place.at();
        var stack = RevivalTotems.dropped(token, round, place);
        stack.set(DataComponents.DAMAGE_RESISTANT, new DamageResistant(
                level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(DamageTypeTags.IS_FIRE)));
        var item = new ItemEntity(level, at.x, at.y, at.z, stack);
        item.setNeverPickUp();
        item.setUnlimitedLifetime();
        item.setPermanentlyInvulnerable(true);
        item.setCustomName(Component.literal("复生图腾").withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        item.setCustomNameVisible(true);
        item.setGlowingTag(true);
        level.addFreshEntity(item);
        return item;
    }

    /**
     * Every commit ({@code eventType} is the committed event's, {@code RoundSession.committedEventType}) settles
     * pending drops: registered ones become takeable and are announced, a held one spawned first where it was prepared;
     * those whose death committed without registering them, or whose round is gone, are removed. A {@link RoundEngine#TOTEM_RETURN} tick then removes and
     * tells the totems that went back to the witch ({@link #returned(String, RoundSnapshot, RoundSnapshot)}).
     */
    public static void onCommitted(MinecraftServer server, String eventType, RoundSnapshot before, RoundSnapshot after) {
        var drops = INSTANCES.get(server);
        if (drops == null) return;
        drops.settle(server, after);
        var returned = returned(eventType, before, after);
        if (!returned.isEmpty()) drops.returnToCamp(server, before, after, returned);
    }

    /**
     * The registered totems a commit returned to the wandering trader's stock, in registry order: on a
     * {@link RoundEngine#TOTEM_RETURN} tick, those registered before and not after (nothing else changes the registry
     * on that tick); empty for any other commit. The hook for anything else that must forget a returned totem.
     */
    public static Map<UUID, LooseTotem> returned(String eventType, RoundSnapshot before, RoundSnapshot after) {
        if (!RoundEngine.TOTEM_RETURN.equals(eventType) || !before.roundId().equals(after.roundId())) return Map.of();
        var returned = new LinkedHashMap<UUID, LooseTotem>();
        before.looseTotems().forEach((token, totem) -> { if (!after.looseTotems().containsKey(token)) returned.put(token, totem); });
        return returned;
    }

    /**
     * Totems that returned to the wandering trader: their loaded entities go at once (the patrol would remove them
     * within a second anyway, and an unloaded one when its chunk is next patrolled); the round's humans are told each
     * totem's power is gone, and every monster, in camp or out, that the trader now holds that many more.
     */
    private void returnToCamp(MinecraftServer server, RoundSnapshot before, RoundSnapshot after, Map<UUID, LooseTotem> returned) {
        removeLoaded(server, returned.keySet());
        var lines = returned.values().stream().map(totem -> faded(name(after, totem.victim()))).toList();
        for (var player : RoundAudience.humans(server, after)) lines.forEach(line -> Notices.personal(player, line));
        var stocked = stockedLine(returned.size(), dev.rushorrot.core.round.Emeralds.totemThreshold(after.rules()));
        for (var player : RoundAudience.monsters(server, after)) Notices.personal(player, stocked);
    }

    static String faded(String victim) { return Notices.name(victim) + " 留下的复生图腾的图腾之力已消散"; }

    static String stockedLine(int totems, int threshold) {
        return "流浪商人那里多了 " + Notices.key(totems) + " 个复生图腾 · 身上" + Notices.EMERALDS + "满 " + Notices.key(threshold) + " 个可换取";
    }

    /**
     * {@code RoundSession.totemAttendance}: which of {@code round}'s registered totems someone is near now
     * ({@link TotemAttendance}), from where the server's players stand.
     */
    public static Set<UUID> attended(MinecraftServer server, RoundSnapshot round) {
        if (round.looseTotems().isEmpty()) return Set.of();
        var stands = new HashMap<UUID, TotemAttendance.Stand>();
        for (var player : server.getPlayerList().getPlayers()) {
            stands.put(player.getUUID(), new TotemAttendance.Stand(
                    player.level().dimension().identifier().toString(), player.getX(), player.getZ()));
        }
        return TotemAttendance.attended(round, stands);
    }

    private void settle(MinecraftServer server, RoundSnapshot after) {
        var killed = new ArrayList<LooseTotem>();
        var forced = new ArrayList<LooseTotem>();
        var unclaimed = new ArrayList<LooseTotem>();
        var doomed = new HashSet<UUID>();
        for (var it = pending.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            var drop = entry.getValue();
            var totem = drop.round().equals(after.roundId()) ? after.looseTotems().get(entry.getKey()) : null;
            if (totem == null && waiting(after, entry.getKey(), drop)) continue;
            if (totem != null) seenRegistered.putIfAbsent(entry.getKey(), access.nanoTime());
            // Judged a monster's kill at the death, yet the engine dropped it: it lies where it was prepared after all.
            var hold = held.remove(entry.getKey());
            if (totem != null && hold != null) member(server, spawn(hold, entry.getKey(), drop.round()));
            if (totem != null && totem.source() == LooseTotem.Source.UNCLAIMED) unclaimed.add(totem);
            else if (totem != null) (drop.save() ? forced : killed).add(totem);
            // A held drop never lay in the world: nothing to look for.
            else if (hold == null) doomed.add(entry.getKey());
            it.remove();
        }
        if (!doomed.isEmpty()) removeLoaded(server, doomed);
        if (!killed.isEmpty()) announce(server, after, killed, false);
        if (!forced.isEmpty()) announce(server, after, forced, true);
        if (!unclaimed.isEmpty()) announceUnclaimed(server, after, unclaimed);
    }

    /**
     * The pending event has not committed yet. A death's: its human life is still the committed one of a live round. A
     * save's: the session still holds its event, which releases it before any listener sees the commit. A recovery
     * drops every queued event, so a round outside RUNNING and RESCUE can no longer register the token.
     */
    private boolean waiting(RoundSnapshot round, UUID token, Pending drop) {
        var victim = round == null ? null : round.participants().get(drop.victim());
        if (victim == null || !access.open() || !round.roundId().equals(drop.round())
                || round.phase() != dev.rushorrot.core.round.RoundPhase.RUNNING
                && round.phase() != dev.rushorrot.core.round.RoundPhase.RESCUE) return false;
        return drop.save() ? access.saveInFlight(token)
                : victim.role() == ParticipantRole.HUMAN_ACTIVE && victim.lifeSequence() == drop.life();
    }

    private static void removeLoaded(MinecraftServer server, Set<UUID> tokens) {
        for (var level : server.getAllLevels()) {
            for (var item : level.getEntities(EntityTypeTest.forClass(ItemEntity.class),
                    item -> RevivalTotems.dropToken(item.getItem()).filter(tokens::contains).isPresent())) item.discard();
        }
    }

    /**
     * T1 once per player and round, to everyone of the round still playing (humans and monsters, connected, a player
     * still entering included) except the commit's attackers and victims and administrative spectators. The attacker's
     * name stays out: the native death message already names both, this line only adds that something now lies there.
     * Drops from deaths ({@link #DROP_TOLD}) and from forced-out totems ({@link #FORCED_TOLD}) are each told once.
     */
    private void announce(MinecraftServer server, RoundSnapshot after, List<LooseTotem> drops, boolean forced) {
        var involved = new HashSet<UUID>();
        var victims = new LinkedHashSet<UUID>();
        for (var drop : drops) { involved.add(drop.victim()); drop.killer().ifPresent(involved::add); victims.add(drop.victim()); }
        var first = name(after, victims.iterator().next());
        String line = forced ? forcedLine(first, victims.size()) : killedLine(first, victims.size());
        for (var player : RoundAudience.of(server, after)) {
            if (involved.contains(player.getUUID())) continue;
            if (Notices.firstInRound(player, after.roundId(), forced ? FORCED_TOLD : DROP_TOLD)) Notices.hint(player, line);
        }
    }

    /**
     * An unclaimed drop (an accident, a suicide, the environment forcing a totem out) tells everyone of the round still
     * playing where it lies, every time (守恒 1.5): one chat line per drop, the victim included, since its own drop is
     * worth fetching once that life is over. The death message, or the in-place revival's line, already says what
     * happened; this line only adds where, so a death and a save read alike.
     */
    private void announceUnclaimed(MinecraftServer server, RoundSnapshot after, List<LooseTotem> drops) {
        var lines = drops.stream().map(drop -> unclaimedLine(server, name(after, drop.victim()), drop.place(), after.rules())).toList();
        for (var player : RoundAudience.of(server, after)) lines.forEach(line -> Notices.personal(player, line));
    }

    private static String name(RoundSnapshot round, UUID id) {
        return Optional.ofNullable(round.participants().get(id)).map(Participant::name).orElse("一名人类");
    }

    /** The void sent a registered drop to the arrival point, far from where it was told to lie: everyone hears again. */
    static String movedLine(String victim, Place place) {
        var at = net.minecraft.core.BlockPos.containing(place.at());
        return Notices.name(victim) + " 留下的复生图腾被送到了 " + dimension(place.level())
                + " " + Notices.key("(" + at.getX() + ", " + at.getY() + ", " + at.getZ() + ")");
    }

    /**
     * Where a registered unclaimed drop lies, read from the snapshot so it reads the same after a restart; that the
     * locator bar shows it, and in a round whose totems return to the witch, how long it waits for someone.
     */
    static String unclaimedLine(MinecraftServer server, String victim, TotemPlace place, RulesConfig rules) {
        var id = net.minecraft.resources.Identifier.tryParse(place.dimension());
        var level = id == null ? null : server.getLevel(net.minecraft.resources.ResourceKey.create(Registries.DIMENSION, id));
        return Notices.name(victim) + " 留下的复生图腾在 " + (level == null ? "主世界" : dimension(level))
                + " " + Notices.key("(" + place.x() + ", " + place.y() + ", " + place.z() + ")") + " · 定位栏上可见"
                + " · " + span(TotemExpiry.expireNanos(rules)) + "内无人拾取将回到营地";
    }

    /** A rule's span as players read it: whole minutes where it is some, otherwise seconds (a shortened test rule). */
    private static String span(long nanos) {
        long seconds = Math.max(1, (nanos + 999_999_999L) / 1_000_000_000L);
        return seconds % 60 == 0 ? Notices.key(seconds / 60) + " 分钟" : Notices.key(seconds) + " 秒";
    }

    private static String dimension(ServerLevel level) {
        var semantic = dev.rushorrot.world.RoundWorldBundle.semanticDimension(level);
        if (semantic.equals(net.minecraft.world.level.Level.NETHER)) return "下界";
        if (semantic.equals(net.minecraft.world.level.Level.END)) return "末地";
        return "主世界";
    }

    static String killedLine(String first, int victims) {
        return victims == 1 ? Notices.key(first) + " 被人类击杀，掉落了复生图腾"
                : Notices.key(first) + " 等 " + Notices.key(victims) + " 人被人类击杀，掉落了复生图腾";
    }

    static String forcedLine(String first, int victims) {
        return victims == 1 ? Notices.key(first) + " 被人类逼出复生图腾，掉落了 1 个"
                : Notices.key(first) + " 等 " + Notices.key(victims) + " 人被人类逼出复生图腾，各掉落了 1 个";
    }

    /**
     * {@code ItemEntity.playerTouch} on any floor revival totem, after native pickup was cancelled: a drop registered at
     * least {@link #PICKUP_DELAY_NANOS} ago ({@link #takeable}) and not being claimed is taken by a human whose inventory shows
     * the balance and has room for one more (the stack it already holds, a balance already beyond a full stack, or a
     * free slot; otherwise, like vanilla, nothing happens), or by a monster out hunting, which needs no room: its balance
     * shows at the altar. The human life that released it is told once a round that it never takes it back. The entity
     * is removed only after the commit.
     */
    public static void touch(ServerPlayer player, ItemEntity item) {
        var drops = INSTANCES.get(player.level().getServer());
        if (drops != null) drops.pickup(player, item);
    }

    private void pickup(ServerPlayer player, ItemEntity item) {
        var token = RevivalTotems.dropToken(item.getItem()).orElse(null);
        if (token == null || pending.containsKey(token) || claimed.contains(token)) return;
        if (!player.isAlive() || player.isSpectator()) return;
        // The gates other playerTouch mixins apply (a frozen competition, a protected lobby body, a monster that may
        // not act) are all inside the projection's PROJECT state for a human (unlocked competition, verified round body
        // of an active human) and inside hunts() for a monster, so the outcome does not depend on which HEAD injection
        // runs first.
        var r = access.view().orElse(null);
        var registered = r == null ? null : r.looseTotem(token).orElse(null);
        if (registered == null || !takeable(r, token, registered)) return;
        var p = r.participants().get(player.getUUID());
        if (p == null || !p.online()) return;
        if (registered.ownedBy(p)) {
            if (Notices.firstInRound(player, r.roundId(), OWN_TOLD)) Notices.refuse(player, OWN_TIP);
            return;
        }
        boolean human = p.role() == ParticipantRole.HUMAN_ACTIVE;
        if (human ? !access.collects(player) || !room(player, p)
                : p.role() != ParticipantRole.MONSTER_DEPLOYED || !access.hunts(player)) return;
        claimed.add(token);
        UUID roundId = r.roundId();
        access.requestPickup(roundId, token, p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), reply -> {
            claimed.remove(token);
            if (!reply.success()) return;
            // A stale object (unloaded or carried through a portal meanwhile) is left to the patrol: its token is gone.
            if (!item.isRemoved()) { player.take(item, 1); item.discard(); }
            access.refresh(player);
            // A monster's gain is told like a kill's, with the altar (LobbyRuntime).
            if (human && Notices.firstInRound(player, roundId, PICKUP_TAUGHT)) Notices.hint(player, PICKUP_TIP);
        });
    }

    /**
     * Whether {@link #PICKUP_DELAY_NANOS} have passed since {@code registered} was registered, of race time or of server
     * time, whichever reaches it first. Race time is ahead only across a restart, which forgets when the drop was seen.
     */
    private boolean takeable(RoundSnapshot r, UUID token, LooseTotem registered) {
        if (r.challengeNanos() - registered.droppedAtChallengeNanos() >= PICKUP_DELAY_NANOS) return true;
        long now = access.nanoTime();
        return now - seenRegistered.computeIfAbsent(token, t -> now) >= PICKUP_DELAY_NANOS;
    }

    /** Whether the projection has room for one more totem (design 1.3). */
    private static boolean room(ServerPlayer player, Participant p) {
        if (p.revivalCharges() >= RevivalTotems.MAX_STACK) return true;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++) {
            var stack = inventory.getItem(i);
            if (RevivalTotems.is(stack) && stack.getCount() < stack.getMaxStackSize()) return true;
        }
        var offhand = inventory.getItem(Inventory.SLOT_OFFHAND);
        if (RevivalTotems.is(offhand) && offhand.getCount() < offhand.getMaxStackSize()) return true;
        return inventory.getFreeSlot() >= 0;
    }

    /**
     * {@code Entity.onBelowWorld} of a floor totem: a drop still pending or registered is not destroyed but returned,
     * the first time to where it was dropped, after that (it was dropped over open air) to the dimension's arrival
     * point, which is normally standing ground (the End platform can be mined away; vanilla rebuilds it when a player
     * arrives). Reaching the arrival point is told again, with its coordinates, to everyone of the round still playing:
     * whoever followed the first coordinates would find nothing. A registered drop's registration moves with it at
     * once, and the patrol repeats that from the entity ({@link #follow}). Anything else falls as vanilla's void decides. True when it was returned.
     */
    public static boolean returnFromVoid(ItemEntity item) {
        if (!(item.level() instanceof ServerLevel level)) return false;
        var drops = INSTANCES.get(level.getServer());
        var token = RevivalTotems.dropToken(item.getItem()).orElse(null);
        if (drops == null || token == null) return false;
        var round = drops.access.view().orElse(null);
        var registered = round == null ? null : round.looseTotems().get(token);
        if (registered == null && !drops.pending.containsKey(token)) return false;
        var first = RevivalTotems.returnedFromVoid(item.getItem()) ? Optional.<Place>empty()
                : RevivalTotems.dropPlace(level.getServer(), item.getItem());
        var target = first.orElseGet(() -> arrival(level));
        if (first.isEmpty() && registered != null) {
            var line = movedLine(name(round, registered.victim()), target);
            for (var player : RoundAudience.of(level.getServer(), round)) Notices.personal(player, line);
        }
        RevivalTotems.markReturnedFromVoid(item.getItem());
        item.setDeltaMovement(Vec3.ZERO);
        item.resetFallDistance();
        if (target.level() == level) item.teleportTo(target.at().x, target.at().y, target.at().z);
        else item.teleport(new net.minecraft.world.level.portal.TeleportTransition(target.level(), target.at(), Vec3.ZERO,
                item.getYRot(), item.getXRot(), net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
        // Asked here and not left to the patrol alone: the arrival point's chunk may be unloaded, and the patrol sees
        // only loaded entities. The patrol still repeats it should this request not commit (a restart, a pending drop).
        if (registered != null) drops.access.relocate(round.roundId(), token, corePlace(target));
        return true;
    }

    /** {@code HopperBlockEntity.addItem(Container, ItemEntity)}, which hopper minecarts share: never a revival totem. */
    public static boolean hopperRefuses(ItemEntity item) { return RevivalTotems.is(item.getItem()); }

    public static void tick(MinecraftServer server) {
        var drops = INSTANCES.get(server);
        if (drops == null) return;
        drops.inform(server);
        if (server.getTickCount() % 20 == 0) drops.patrol(server);
    }

    /** Sends the glow team to whoever does not have it for this connection and round yet. */
    private void inform(MinecraftServer server) {
        var current = access.view().map(RoundSnapshot::roundId).orElse(null);
        if (!Objects.equals(current, round)) {
            round = current;
            claimed.clear();
            seenRegistered.clear();
            for (var player : server.getPlayerList().getPlayers()) {
                if (informed.get(player.getUUID()) == player.connection) player.connection.send(ClientboundSetPlayerTeamPacket.createRemovePacket(team));
            }
            scoreboard.removePlayerTeam(team);
            team = goldTeam(scoreboard);
            informed.clear();
        }
        informed.keySet().retainAll(server.getPlayerList().getPlayers().stream().map(ServerPlayer::getUUID).toList());
        for (var player : server.getPlayerList().getPlayers()) {
            if (informed.get(player.getUUID()) == player.connection) continue;
            player.connection.send(introduction());
            informed.put(player.getUUID(), player.connection);
        }
    }

    /**
     * The glow team as a client that has none is sent it: created with every floor totem outlined so far. An informed
     * client has since been sent each later member ({@link #member}), and none ever leaves before the round does, so
     * this is also everything an informed client holds of the team.
     */
    private Packet<?> introduction() { return ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true); }

    /**
     * The packets that bring a client that has only the server's own teams to what {@code observer}'s client is shown
     * of the glow team right now (the server scoreboard never holds it): the team with all its members, once this
     * connection has been sent it for the current round; empty otherwise. Server thread; it only reads, and sends nothing.
     */
    public static List<Packet<?>> restatement(ServerPlayer observer) {
        var drops = INSTANCES.get(observer.level().getServer());
        if (drops == null || drops.informed.get(observer.getUUID()) != observer.connection) return List.of();
        return List.of(drops.introduction());
    }

    /** Puts a floor totem into the glow team, telling everyone who already has the team. */
    private void member(MinecraftServer server, ItemEntity item) {
        var name = item.getScoreboardName();
        if (team.getPlayers().contains(name)) return;
        scoreboard.addPlayerToTeam(name, team);
        var join = ClientboundSetPlayerTeamPacket.createPlayerPacket(team, name, ClientboundSetPlayerTeamPacket.Action.ADD);
        for (var player : server.getPlayerList().getPlayers()) {
            if (informed.get(player.getUUID()) == player.connection) player.connection.send(join);
        }
    }

    /**
     * Once a second over every loaded world: a floor revival totem stays only while it is pending or registered. Copies
     * without a token (a projected copy that slipped out) and drops of another round go too, so a new round's empty
     * registry clears the last round's drops. A registered drop's registration follows where it lies ({@link #follow}).
     */
    static void patrol(MinecraftServer server) {
        var drops = INSTANCES.get(server);
        if (drops != null) drops.sweep(server);
    }

    private void sweep(MinecraftServer server) {
        var r = access.view().orElse(null);
        pending.entrySet().removeIf(entry -> !waiting(r, entry.getKey(), entry.getValue()));
        // A drop is spawned in the same call that captured its event; one left here was never captured (that call threw).
        unspawned.keySet().retainAll(pending.keySet());
        held.keySet().retainAll(pending.keySet());
        if (r == null) seenRegistered.clear();
        else seenRegistered.keySet().retainAll(r.looseTotems().keySet());
        for (var level : server.getAllLevels()) {
            for (var item : level.getEntities(EntityTypeTest.forClass(ItemEntity.class), item -> RevivalTotems.is(item.getItem()))) {
                var token = RevivalTotems.dropToken(item.getItem()).orElse(null);
                var registered = token == null || r == null ? null : r.looseTotem(token).orElse(null);
                if (registered != null) {
                    seenRegistered.putIfAbsent(token, access.nanoTime());
                    member(server, item);
                    follow(r, token, registered, new Place(level, item.position()));
                }
                else if (token != null && pending.containsKey(token)) member(server, item);
                else item.discard();
            }
        }
    }

    /**
     * Brings a registration to where its drop now lies, once that is in another dimension or more than
     * {@link #FOLLOW_SLACK_BLOCKS} away, so attendance and the locator bar ({@code TotemWaypoints}) follow it: the void's
     * return, water, a fall, a portal. Read from the entity every patrol, so a move not committed before a restart is
     * made after it. A pending drop waits: its registration records where it was dropped, and the next patrol corrects it.
     */
    private void follow(RoundSnapshot r, UUID token, LooseTotem registered, Place now) {
        var place = corePlace(now);
        var at = registered.place();
        long dx = place.x() - at.x(), dy = place.y() - at.y(), dz = place.z() - at.z();
        if (place.dimension().equals(at.dimension())
                && dx * dx + dy * dy + dz * dz <= (long) FOLLOW_SLACK_BLOCKS * FOLLOW_SLACK_BLOCKS) return;
        // The request may commit at once, its listeners inside it; the patrol's entity list is already a copy.
        access.relocate(r.roundId(), token, place);
    }
}
