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
    /** Riders whose mount waits under them for their own skin to be shown first (see {@link #tick}). */
    private static final Set<UUID> BOARDING = new HashSet<>();
    private static boolean initialized;

    private MonsterMounts() {}

    /** Ahead of every other right-click on a creature: the monster's own controls never get a guarded mount. */
    static void initialize() {
        if (initialized) return;
        initialized = true;
        UseEntityCallback.EVENT.register(MonsterMounts::interact);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { MOUNTS.clear(); BOARDING.clear(); });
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
        mount.ejectPassengers();
        if (mount.level() != player.level()) {
            if (!(mount.teleport(new TeleportTransition(player.level(), player.position(), Vec3.ZERO, player.getYRot(), 0,
                    TeleportTransition.DO_NOTHING)) instanceof Mob moved)) return;
            MOUNTS.put(player.getUUID(), moved);
        } else {
            mount.getNavigation().stop();
            mount.snapTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0);
            mount.setDeltaMovement(Vec3.ZERO);
            mount.resetFallDistance();
        }
        BOARDING.add(player.getUUID());
    }

    /**
     * Leaving the rider's form, or the sortie's companions leaving ({@link MonsterCompanions#clearOwner}): the mount
     * is gone at once, dropping nothing and playing no death.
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
