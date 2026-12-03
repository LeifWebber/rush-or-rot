package dev.hardrush.monster;

import dev.hardrush.disguise.MonsterDisguise;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.nautilus.AbstractNautilus;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A rider's own mount (docs/plan/骑兵形态.md §4, docs/plan/溺尸骑兵.md §3): the mount or zombie nautilus its
 * {@linkplain MonsterForm#mount form} rides, tamed and saddled so that a vanilla client takes the reins
 * ({@code AbstractHorse/AbstractNautilus.getControllingPassenger}). It is the sortie's companion
 * ({@link MonsterCompanions#adopt}), so it dies without loot whenever the owner's companions do: the monster's death, a
 * return, the end of the sortie or the round, a disconnect. Leaving the rider's form sends it away at once. A dead
 * mount is never replaced.
 * <p>
 * Nobody but its rider climbs on, feeds, unsaddles, leashes or opens a monster's mount; anyone may strike it.
 * <p>
 * A mount with a {@linkplain MonsterForm#pillion back seat} (a husk horseman's camel husk) comes out with its pillion
 * rider aboard, an ordinary companion of the owner's: it stays in its seat while the rider is off, never steering, and
 * travels along with the mount. Off a mount that dies or is sent away, it walks after its owner like any companion. An
 * owner has one pillion rider at most: a fresh mount takes the live one back into its back seat, wherever it walks, and
 * only a dead one is replaced, as a rider's form taken again hands out its mount afresh. The sortie's end takes it
 * with the mount ({@link #disband}).
 */
public final class MonsterMounts {
    /** The rider a mount belongs to, beside the companion tags that tie it to the sortie. */
    private static final String MOUNT = "hardrush.mount-of=";
    /** Farthest a rider may have wandered from its mount before the landing's boarding gives up. */
    private static final double BOARDING_REACH_SQR = 6 * 6;
    /**
     * Each rider's mount, held by reference: a mount just added to a section that does not yet track entities (a landing
     * a tick or two before its chunks do) is missing from {@code Level.getEntity(UUID)} although it exists.
     */
    private static final Map<UUID, Mob> MOUNTS = new HashMap<>();
    /** Each rider's pillion companion, held by reference for the same reason as its mount. */
    private static final Map<UUID, Mob> PILLIONS = new HashMap<>();
    /** Riders whose mount waits under them for their own skin to be shown first (see {@link #tick}). */
    private static final Set<UUID> BOARDING = new HashSet<>();
    private static boolean initialized;

    private MonsterMounts() {}

    /** Ahead of every other right-click on a creature: the monster's own controls never get a guarded mount. */
    static void initialize() {
        if (initialized) return;
        initialized = true;
        UseEntityCallback.EVENT.register(MonsterMounts::interact);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { MOUNTS.clear(); PILLIONS.clear(); BOARDING.clear(); });
    }

    /**
     * A monster's mount or nautilus, its own mount or one a monster box or rider egg let out: no one opens, feeds,
     * tames, saddles, unsaddles, shears, leashes or rides it, save a rider climbing back on its own mount.
     */
    public static boolean guarded(Entity entity) {
        return rideable(entity) && MonsterCompanions.owner(entity) != null;
    }

    /** A kind of creature a player steers once it is tamed and saddled: what a monster's mount is. */
    private static boolean rideable(Entity entity) {
        return entity instanceof AbstractHorse || entity instanceof AbstractNautilus;
    }

    /** Whether {@code entity} is some monster player's own mount. */
    public static boolean isMount(Entity entity) {
        if (entity == null) return false;
        for (String tag : entity.entityTags()) if (tag.startsWith(MOUNT)) return true;
        return false;
    }

    /** The live mount {@code player} rides as a rider, wherever it is; null once it is gone. */
    public static Mob mount(ServerPlayer player) {
        var mount = MOUNTS.get(player.getUUID());
        if (mount == null) return null;
        var reason = mount.getRemovalReason();
        if (reason == null) {
            if (mountOf(mount, player)) return mount;
            MOUNTS.remove(player.getUUID());
            return null;
        }
        if (reason.shouldDestroy()) { MOUNTS.remove(player.getUUID()); return null; }
        // Unloaded or moved across dimensions: the live copy carries the same UUID. Kept while it is out of reach.
        for (ServerLevel level : player.level().getServer().getAllLevels())
            if (level.getEntity(mount.getUUID()) instanceof Mob live && mountOf(live, player)) {
                MOUNTS.put(player.getUUID(), live);
                return live;
            }
        return null;
    }

    /**
     * The live pillion companion that came out with {@code player}'s mount, wherever it is, seated or walking; null once
     * it is gone. Like the mount, it is found again across a dimension change or a reload by its UUID.
     */
    public static Mob pillion(ServerPlayer player) {
        var rider = PILLIONS.get(player.getUUID());
        if (rider == null) return null;
        var reason = rider.getRemovalReason();
        if (reason == null) {
            if (companionOf(rider, player)) return rider;
            PILLIONS.remove(player.getUUID());
            return null;
        }
        if (reason.shouldDestroy()) { PILLIONS.remove(player.getUUID()); return null; }
        for (ServerLevel level : player.level().getServer().getAllLevels())
            if (level.getEntity(rider.getUUID()) instanceof Mob live && companionOf(live, player)) {
                PILLIONS.put(player.getUUID(), live);
                return live;
            }
        return null;
    }

    private static boolean companionOf(Entity mob, ServerPlayer player) {
        return mob.isAlive() && !mob.isRemoved() && !MonsterCompanions.isDismissing(mob) && player.getUUID().equals(MonsterCompanions.owner(mob));
    }

    /**
     * A monster's own horse answers its rider's reins only: with the rider off, whoever sits in front now (its pillion
     * companion) does not steer it, as {@code Mob.getControllingPassenger} would have it (and {@code
     * CamelHusk.isMobControlled}). Its own native idling ({@code CamelAi}: wandering, sitting down) goes on as usual,
     * and its pillion shoots from its back.
     */
    public static boolean reinsWithheld(AbstractHorse horse) {
        return !(horse.getFirstPassenger() instanceof Player) && horse.getFirstPassenger() != null && isMount(horse);
    }

    /**
     * Whether {@code player} may sprint now: only in the saddle of its own mount, when that is one whose rider sprints
     * natively ({@code Entity.canSprint}: a camel, which also dashes on the jump key). A body on foot, or on a horse,
     * never sprints.
     */
    public static boolean sprints(ServerPlayer player) {
        var vehicle = player.getVehicle();
        return vehicle instanceof Mob mount && vehicle.canSprint() && mount(player) == mount;
    }

    private static boolean mountOf(Entity mount, ServerPlayer player) {
        return mount.isAlive() && !mount.isRemoved() && !MonsterCompanions.isDismissing(mount)
                && mount.entityTags().contains(MOUNT + player.getUUID()) && player.getUUID().equals(MonsterCompanions.owner(mount));
    }

    private static InteractionResult interact(Player p, Level level, InteractionHand hand, Entity target, EntityHitResult hit) {
        if (!(p instanceof ServerPlayer player) || !guarded(target)) return InteractionResult.PASS;
        var form = MonsterRoles.currentForm(player);
        if (form != null && form.mount() != null && mountOf(target, player)) {
            // Climbing back on is native; sneaking off again is too.
            if (player.getVehicle() != target && MonsterRoundRuntime.canAct(player)) board(player, (Mob) target);
            return InteractionResult.SUCCESS;
        }
        // Its owner's other uses of a companion mount (the soulcatcher) are the monster's own controls.
        if (form != null && player.getUUID().equals(MonsterCompanions.owner(target)) && !isMount(target)) return InteractionResult.PASS;
        return InteractionResult.FAIL;
    }

    /**
     * {@code player} just landed as a rider (bound already): its mount comes out under it. A skeleton mount comes
     * down with the skeleton trap's lightning flash ({@code SkeletonTrapGoal.tick}), which harms nothing. The rider
     * climbs on once its own skin is shown ({@link #tick}).
     */
    static void summon(ServerPlayer player, MonsterForm form) {
        var type = form.mount();
        if (type == null) return;
        dismiss(player);
        var level = player.level();
        var mount = type.create(level, EntitySpawnReason.TRIGGERED);
        if (mount == null) return;
        mount.snapTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0);
        mount.yHeadRot = mount.getYRot(); mount.yBodyRot = mount.getYRot();
        // The native roll of a mount's speed, jump and health (ZombieHorse/SkeletonHorse.randomizeAttributes) or of a
        // nautilus's variant (ZombieNautilus.finalizeSpawn), always grown.
        mount.finalizeSpawn(level, level.getCurrentDifficultyAt(mount.blockPosition()), EntitySpawnReason.TRIGGERED,
                new AgeableMob.AgeableMobGroupData(false));
        if (mount instanceof AgeableMob ageable) ageable.setAge(0);
        // AbstractHorse/AbstractNautilus.getControllingPassenger: a saddled mount is steered by the player on it; the
        // saddle slot wants it tame (canUseSlot). A nautilus is tamed without the taming advancement, and owned by its
        // rider: TamableAnimal.readAdditionalSaveData tames only an owned one again, so an unowned one would come back
        // wild from an unloaded chunk or a trip across dimensions (Entity.teleport recreates it from its saved data).
        if (mount instanceof AbstractHorse equine) equine.setTamed(true);
        else if (mount instanceof TamableAnimal tamable) { tamable.setTame(true, false); tamable.setOwner(player); }
        mount.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        // Slain, it leaves its native loot only: the saddle is no prize (§4).
        mount.setDropChance(EquipmentSlot.SADDLE, 0);
        mount.setPersistenceRequired();
        MonsterCompanions.adopt(player, mount);
        mount.entityTags().add(MOUNT + player.getUUID());
        if (!level.addFreshEntity(mount)) { mount.discard(); return; }
        MOUNTS.put(player.getUUID(), mount);
        BOARDING.add(player.getUUID());
        if (type == EntityTypes.SKELETON_HORSE) herald(level, mount.position());
        if (form.pillion() != null) seatPillion(player, mount, form.pillion());
    }

    /**
     * The pillion rider of a fresh mount takes its seat at once; the rider, seated later ({@link #tick}), goes in front
     * of it ({@code Entity.addPassenger} puts a player first). A live one of {@code type} the owner already has (off an
     * earlier mount, walking now) is brought back to it, across dimensions too; only without one does a new one come out.
     */
    private static void seatPillion(ServerPlayer player, Mob mount, EntityType<? extends Mob> type) {
        var walking = pillion(player);
        if (walking != null && walking.getType() == type) { reseat(player, walking, mount); return; }
        newPillion(player, mount, type);
    }

    /** {@code pillion} put down at its owner's feet and seated behind on {@code mount}. */
    private static void reseat(ServerPlayer player, Mob pillion, Mob mount) {
        pillion.stopRiding();
        if (!(bring(pillion, player) instanceof Mob moved)) return;
        PILLIONS.put(player.getUUID(), moved);
        moved.startRiding(mount, true, false);
    }

    /**
     * A new pillion companion, finalized as {@code Husk.finalizeSpawn} makes the parched behind a camel husk's rider:
     * native equipment, no change to its aim, its arrows or its temper.
     */
    private static void newPillion(ServerPlayer player, Mob mount, EntityType<? extends Mob> type) {
        var level = player.level();
        var rider = type.create(level, EntitySpawnReason.JOCKEY);
        if (rider == null) return;
        rider.snapTo(mount.getX(), mount.getY(), mount.getZ(), mount.getYRot(), 0);
        rider.finalizeSpawn(level, level.getCurrentDifficultyAt(mount.blockPosition()), EntitySpawnReason.JOCKEY, null);
        rider.setPersistenceRequired();
        MonsterCompanions.adopt(player, rider);
        if (!rider.startRiding(mount, true, false) || !level.addFreshEntity(rider)) { rider.discard(); return; }
        PILLIONS.put(player.getUUID(), rider);
    }

    /** {@code SkeletonTrapGoal.tick}'s bolt: {@code setVisualOnly} strikes nothing, converts nothing and lights no fire. */
    private static void herald(ServerLevel level, Vec3 at) {
        var bolt = EntityTypes.LIGHTNING_BOLT.create(level, EntitySpawnReason.TRIGGERED);
        if (bolt == null) return;
        bolt.snapTo(at);
        bolt.setVisualOnly(true);
        level.addFreshEntity(bolt);
    }

    /**
     * A rider just put down somewhere new (a retrack): its live mount comes along under it, across dimensions too.
     * A dead one stays dead.
     */
    static void follow(ServerPlayer player) {
        var mount = mount(player);
        if (mount == null || player.getVehicle() == mount) return;
        var pillion = pillion(player);
        mount.ejectPassengers();
        if (!(bring(mount, player) instanceof Mob moved)) return;
        MOUNTS.put(player.getUUID(), moved);
        BOARDING.add(player.getUUID());
        // Its pillion rider comes along with it, seated behind again (walking, it would only follow on foot).
        if (pillion != null) reseat(player, pillion, moved);
    }

    /** {@code mob} put down where {@code player} stands, across dimensions too: the same entity, or its copy there; null if it failed. */
    private static Entity bring(Mob mob, ServerPlayer player) {
        if (mob.level() != player.level())
            return mob.teleport(new TeleportTransition(player.level(), player.position(), Vec3.ZERO, player.getYRot(), 0,
                    TeleportTransition.DO_NOTHING));
        mob.getNavigation().stop();
        mob.snapTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0);
        mob.setDeltaMovement(Vec3.ZERO);
        mob.resetFallDistance();
        return mob;
    }

    /**
     * Leaving the rider's form: the mount is gone at once, dropping nothing and playing no death. Its pillion rider
     * stays the owner's companion, on foot now, and remembered: a rider's form taken again seats it on the new mount.
     */
    static void dismiss(ServerPlayer player) {
        BOARDING.remove(player.getUUID());
        var mount = mount(player);
        MOUNTS.remove(player.getUUID());
        if (mount == null) return;
        mount.ejectPassengers();
        mount.discard();
    }

    /**
     * The sortie's companions leaving ({@link MonsterCompanions#clearOwner}): the mount is gone as on {@link #dismiss},
     * and its pillion rider, seated or walking, is dismissed like any companion. Both by reference: they may sit in a
     * section that tracks no entities yet, outside the companions' own index.
     */
    static void disband(ServerPlayer player) {
        var pillion = pillion(player);
        PILLIONS.remove(player.getUUID());
        dismiss(player);
        if (pillion != null) MonsterCompanions.dismiss(pillion);
    }

    /**
     * Seats riders waiting on their mount. The owner's own skin is refreshed with a Respawn packet, which a rider would
     * fall off by ({@code MonsterSkin.canRefresh} waits for the dismount instead), so a landing's boarding waits until
     * the skin is shown: the refresh runs at the end of the landing's tick ({@code MonsterDisguise.tick}, after
     * {@code MonsterRoles.tick}), and the rider is seated at the start of the next one's.
     */
    static void tick(MinecraftServer server) {
        for (UUID id : List.copyOf(BOARDING)) {
            var player = server.getPlayerList().getPlayer(id);
            var form = player == null ? null : MonsterRoles.currentForm(player);
            var mount = form == null || form.mount() == null ? null : mount(player);
            if (mount == null || !player.isAlive()) { BOARDING.remove(id); continue; }
            if (MonsterDisguise.skinRefreshPending(player)) continue;
            BOARDING.remove(id);
            if (mount.level() == player.level() && player.getVehicle() != mount && mount.distanceToSqr(player) <= BOARDING_REACH_SQR)
                board(player, mount);
        }
    }

    /** {@code AbstractHorse/AbstractNautilus.doPlayerRide}, forced past a held sneak key or a boarding cooldown. */
    private static void board(ServerPlayer player, Mob mount) {
        if (mount instanceof AbstractHorse equine) { equine.setEating(false); equine.clearStanding(); }
        player.setYRot(mount.getYRot());
        player.setXRot(mount.getXRot());
        player.startRiding(mount, true, true);
    }
}
