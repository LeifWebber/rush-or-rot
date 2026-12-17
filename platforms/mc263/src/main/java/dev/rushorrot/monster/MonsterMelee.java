package dev.rushorrot.monster;

import dev.rushorrot.combat.CombatRuntime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A monster player's melee (docs/plan/怪物近战.md). Reach is measured as a player's is, from the eyes to the target's
 * hitbox, and those eyes are the native body's: the round's {@code monster.meleeReach} by hand or with any weapon, and a
 * weapon's own reach as a mob holds it ({@link AttackRange} × {@code mob_factor}, a spear's 1–2.25) when it has one.
 *
 * <p>A native mob strikes the tick its target comes in range; a player cannot see that range. So a click readies a
 * strike for {@link #READY_TICKS}: the first tick within it that the interval allows and a target stands in reach, in
 * sight and in front, the native body strikes. A target the player aimed at comes first; otherwise the nearest human,
 * and only without one the nearest other creature that is no monster, companion or mount. A zombie's spear stabs along
 * the player's aim when that finds a target, else turned toward the chosen one. A click that readied nothing while a
 * target stood just out of reach whiffs, for its owner's ears alone.</p>
 */
public final class MonsterMelee {
    /** How long one click stays ready: half a second. */
    static final int READY_TICKS = 10;
    /** "Just short" for the whiff: this far past reach. */
    static final double WHIFF_MARGIN = 1.5;
    /** The front: 60 degrees either side of the player's facing, on the level. */
    private static final double FRONT_COS = Math.cos(Math.toRadians(60));
    private static final Map<UUID, State> STATES = new HashMap<>();

    private MonsterMelee() {}

    /**
     * A left click: on {@code aimed}, the creature under the crosshair, or on nothing in particular (a swing, a stab).
     * Strikes at once if it can, and readies the rest of the window either way.
     * @return whether a blow landed at once
     */
    public static boolean click(ServerPlayer player, Entity aimed) {
        var body = MonsterRoles.body(player);
        if (body == null || !usable(player, body)) return false;
        var state = state(player);
        long now = now(player);
        // The rest of the click that just landed a blow (its closing punch) readies no other.
        if (state.struckAt == now) return false;
        state.readyUntil = now + READY_TICKS;
        // The punch that closes a click on a creature names nothing: it keeps the creature that click named.
        if (aimed instanceof LivingEntity living) state.aimed = living;
        else if (state.clicked != now) state.aimed = null;
        state.clicked = now;
        return attempt(player, body, state, now, false);
    }

    /** Once per server tick of a bound body: a ready click strikes, or runs out and perhaps whiffs. */
    static void tick(ServerPlayer player) {
        var state = STATES.get(player.getUUID());
        if (state == null || state.player != player || state.readyUntil == Long.MIN_VALUE) return;
        var body = MonsterRoles.body(player);
        long now = now(player);
        if (body == null || !usable(player, body)) { cancel(player); return; }
        if (now <= state.readyUntil) { attempt(player, body, state, now, true); return; }
        boolean whiff = !MonsterMining.digging(player) && justShort(player, body);
        state.readyUntil = Long.MIN_VALUE; state.aimed = null;
        if (whiff && player.connection != null) player.connection.send(new ClientboundSoundPacket(
                Holder.direct(SoundEvents.PLAYER_ATTACK_NODAMAGE), SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(), 1F, 1F, player.getRandom().nextLong()));
    }

    /** Drops a ready click; the interval since the last blow stays. */
    static void cancel(ServerPlayer player) {
        var state = STATES.get(player.getUUID());
        if (state != null) { state.readyUntil = Long.MIN_VALUE; state.aimed = null; }
    }

    /** The role is over: nothing of this body's melee stays. */
    static void forget(ServerPlayer player) { STATES.remove(player.getUUID()); }

    static void reset() { STATES.clear(); }

    /** The reach {@code body}'s held weapon strikes within, from its native eyes; null for a body that never swings. */
    static Reach reach(ServerPlayer player, MonsterBow.Body body) {
        if (body.form() == MonsterForm.CREEPER) return null;
        MonsterRoles.syncNativeContext(player);
        var model = body.model();
        var weapon = model.getMainHandItem();
        var range = weapon.get(DataComponents.ATTACK_RANGE);
        boolean stab = MonsterNativeWeapons.stabs(model, weapon);
        int interval = stab ? Math.max(1, weapon.getAttackAnimation().duration()) : (int) body.value("zombie.meleeIntervalTicks");
        if (range == null) return new Reach(0, body.value("monster.meleeReach"), stab, interval);
        return new Reach(range.effectiveMinRange(model) - range.hitboxMargin(),
                range.effectiveMaxRange(model) + range.hitboxMargin(), stab, interval);
    }

    /** From the native eyes to a hitbox, in blocks: {@code [min, max]}; a stab also needs its line to find the target. */
    record Reach(double min, double max, boolean stab, int interval) {
        boolean holds(double distance) { return distance >= min && distance <= max; }
    }

    private static boolean attempt(ServerPlayer player, MonsterBow.Body body, State state, long now, boolean late) {
        // A player using an item (a spear's charge, a bow's draw) cannot attack, nor can its ready click.
        if (now < state.nextStrike || player.isUsingItem()) return false;
        var reach = reach(player, body);
        if (reach == null) return false;
        var model = body.model();
        var target = target(player, model, reach, state.aimed);
        if (target == null) return false;
        state.nextStrike = now + reach.interval(); state.struckAt = now;
        state.readyUntil = Long.MIN_VALUE; state.aimed = null;
        var animation = model.getMainHandItem().getAttackAnimation();
        boolean hit;
        // The model never ticks in the world, so its blow asks for its side's difficulty here: what a husk's hunger, a
        // burning zombie's fire and a bitten villager's fate are rolled against.
        try (var hard = MonsterDifficulty.pin()) {
            if (reach.stab()) {
                if (target.aim() != null) aim(model, target.aim());
                MonsterNativeWeapons.stab(player, model);
                hit = true;
            } else {
                hit = model.doHurtTarget(player.level(), target.entity());
            }
        }
        // A blow later than its click swings again, for the others and for its owner: that is when it lands.
        if (late) player.swing(InteractionHand.MAIN_HAND, animation, true);
        MonsterRoles.afterNativeAttack(player);
        return hit;
    }

    /** The creature to strike, and for a stab, where to turn first (null: along the player's own aim). */
    private record Target(LivingEntity entity, Vec3 aim) {}

    private static Target target(ServerPlayer player, Mob model, Reach reach, LivingEntity aimed) {
        var level = (ServerLevel) player.level();
        if (reach.stab()) {
            // The player's own line comes first, as the crosshair does for a swing.
            var along = stabbed(model, level, player);
            if (along != null) return new Target(along, null);
        } else if (aimed != null && strikable(player, level, aimed) && inReach(player, model, reach, aimed)) {
            return new Target(aimed, null);
        }
        var eyes = model.getEyePosition();
        for (var candidate : candidates(player, level, reach.max())) {
            if (!reach.holds(distance(eyes, candidate)) || !player.hasLineOfSight(candidate)) continue;
            if (!reach.stab()) return new Target(candidate, null);
            var point = aimPoint(eyes, candidate);
            aim(model, point);
            boolean found = stabbed(model, level, player) == candidate;
            MonsterRoles.syncNativeContext(player);
            if (found) return new Target(candidate, point);
        }
        return null;
    }

    /** Legal targets around, humans first and each kind nearest first, in front of the player. */
    private static List<LivingEntity> candidates(ServerPlayer player, ServerLevel level, double radius) {
        var eyes = player.getEyePosition();
        return level.getEntitiesOfClass(LivingEntity.class, player.getBoundingBox().inflate(radius + 1),
                        entity -> entity != player && front(player, entity) && automatic(player, level, entity))
                .stream()
                .sorted(Comparator.<LivingEntity>comparingInt(entity -> human(player, level, entity) ? 0 : 1)
                        .thenComparingDouble(entity -> distance(eyes, entity)))
                .toList();
    }

    /** Whom a ready click picks by itself: a human, or a creature that is no monster, companion or mount. */
    private static boolean automatic(ServerPlayer player, ServerLevel level, LivingEntity entity) {
        if (!strikable(player, level, entity) || dev.rushorrot.pact.DuskPactRuntime.shields(player, entity)) return false;
        if (human(player, level, entity)) return true;
        return !(entity instanceof ServerPlayer) && !(entity instanceof Enemy)
                && MonsterCompanions.owner(entity) == null && !MonsterMounts.isMount(entity);
    }

    private static boolean human(ServerPlayer player, ServerLevel level, LivingEntity entity) {
        return MonsterRoles.legalHumanTarget(player.getUUID(), level, entity);
    }

    /** Any creature this body may strike at all, as an aimed click may. */
    private static boolean strikable(ServerPlayer player, ServerLevel level, Entity entity) {
        return entity instanceof LivingEntity && MonsterRoles.legalTarget(player.getUUID(), level, entity)
                && !player.isPassengerOfSameVehicle(entity);
    }

    private static boolean inReach(ServerPlayer player, Mob model, Reach reach, LivingEntity target) {
        return reach.holds(distance(model.getEyePosition(), target)) && player.hasLineOfSight(target);
    }

    /** The nearest legal creature the native stab would find along {@code model}'s head as it stands. */
    private static LivingEntity stabbed(Mob model, ServerLevel level, ServerPlayer player) {
        var range = model.getAttackRangeWith(model.getMainHandItem());
        var eyes = model.getEyePosition();
        return ProjectileUtil.getHitEntitiesAlong(model, range,
                        entity -> entity != player && strikable(player, level, entity)
                                && !dev.rushorrot.pact.DuskPactRuntime.shields(player, entity), ClipContext.Block.COLLIDER)
                .map(block -> List.<EntityHitResult>of(), entities -> entities).stream()
                .map(hit -> (LivingEntity) hit.getEntity())
                .min(Comparator.comparingDouble(entity -> distance(eyes, entity))).orElse(null);
    }

    /** The target's middle, at eye level when the eyes are within its height: a level thrust stays level. */
    private static Vec3 aimPoint(Vec3 eyes, LivingEntity target) {
        var box = target.getBoundingBox();
        double y = box.getYsize() > 0.2 ? Math.clamp(eyes.y, box.minY + 0.1, box.maxY - 0.1) : box.getCenter().y;
        return new Vec3(box.getCenter().x, y, box.getCenter().z);
    }

    private static void aim(Mob model, Vec3 point) {
        var to = point.subtract(model.getEyePosition());
        float yaw = (float) Math.toDegrees(Math.atan2(to.z, to.x)) - 90F;
        float pitch = (float) -Math.toDegrees(Math.atan2(to.y, to.horizontalDistance()));
        model.setYRot(yaw); model.setYHeadRot(yaw); model.setXRot(pitch);
    }

    /** A target this click came just short of: in sight and in front, past reach by at most {@link #WHIFF_MARGIN}. */
    private static boolean justShort(ServerPlayer player, MonsterBow.Body body) {
        var reach = reach(player, body);
        if (reach == null) return false;
        var level = (ServerLevel) player.level();
        var eyes = body.model().getEyePosition();
        boolean shortOf = false;
        for (var candidate : candidates(player, level, reach.max() + WHIFF_MARGIN)) {
            double distance = distance(eyes, candidate);
            if (distance > reach.max() + WHIFF_MARGIN || !player.hasLineOfSight(candidate)) continue;
            // One in reach was kept off by the interval, not by distance.
            if (reach.holds(distance)) return false;
            shortOf |= distance > reach.max();
        }
        return shortOf;
    }

    private static boolean front(ServerPlayer player, Entity entity) {
        var look = Vec3.directionFromRotation(0, player.getYRot());
        var to = entity.getBoundingBox().getCenter().subtract(player.position());
        double flat = Math.sqrt(to.x * to.x + to.z * to.z);
        return flat < 0.5 || (look.x * to.x + look.z * to.z) / flat >= FRONT_COS;
    }

    private static double distance(Vec3 eyes, Entity entity) {
        return Math.sqrt(entity.getBoundingBox().distanceToSqr(eyes));
    }

    private static boolean usable(ServerPlayer player, MonsterBow.Body body) {
        return player.isAlive() && !player.isSpectator() && body.model() != null && body.form() != MonsterForm.CREEPER
                && MonsterRoundRuntime.canAct(player) && !CombatRuntime.rejectDamage(player.level());
    }

    private static long now(ServerPlayer player) { return player.level().getServer().getTickCount(); }

    private static State state(ServerPlayer player) {
        var current = STATES.get(player.getUUID());
        if (current != null && current.player == player) return current;
        var fresh = new State(player);
        if (current != null) fresh.nextStrike = current.nextStrike;
        STATES.put(player.getUUID(), fresh);
        return fresh;
    }

    private static final class State {
        final ServerPlayer player;
        long readyUntil = Long.MIN_VALUE, nextStrike = Long.MIN_VALUE, clicked = Long.MIN_VALUE, struckAt = Long.MIN_VALUE;
        LivingEntity aimed;
        State(ServerPlayer player) { this.player = player; }
    }
}
