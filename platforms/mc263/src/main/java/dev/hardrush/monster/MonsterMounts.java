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
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A horseman's own mount (docs/plan/骑兵形态.md §4): the horse its {@linkplain MonsterForm#mount form} rides, tamed and
 * saddled so that a vanilla client takes the reins. It is the sortie's companion ({@link MonsterCompanions#adopt}), so it
 * dies without loot whenever the owner's companions do: the monster's death, a return, the end of the sortie or the
 * round, a disconnect. Leaving the horseman form sends it away at once. A dead mount is never replaced.
 * <p>
 * Nobody but its rider climbs on, feeds, unsaddles, leashes or opens a monster's horse; anyone may strike it.
 */
public final class MonsterMounts {
    /** The rider a horse belongs to, beside the companion tags that tie it to the sortie. */
    private static final String MOUNT = "hardrush.mount-of=";
    /** Farthest a rider may have wandered from its horse before the landing's boarding gives up. */
    private static final double BOARDING_REACH_SQR = 6 * 6;
    /**
     * Each rider's horse, held by reference: a horse just added to a section that does not yet track entities (a landing
     * a tick or two before its chunks do) is missing from {@code Level.getEntity(UUID)} although it exists.
     */
    private static final Map<UUID, AbstractHorse> MOUNTS = new HashMap<>();
    /** Riders whose horse waits under them for their own skin to be shown first (see {@link #tick}). */
    private static final Set<UUID> BOARDING = new HashSet<>();
    private static boolean initialized;

    private MonsterMounts() {}

    /** Ahead of every other right-click on a creature: the monster's own controls never get a guarded horse. */
    static void initialize() {
        if (initialized) return;
        initialized = true;
        UseEntityCallback.EVENT.register(MonsterMounts::interact);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { MOUNTS.clear(); BOARDING.clear(); });
    }

    /**
     * A monster's horse, its own mount or one a monster box or horseman egg let out: no one opens, feeds, saddles,
     * unsaddles, leashes or rides it, save a horseman climbing back on its own mount.
     */
    public static boolean guarded(Entity entity) {
        return entity instanceof AbstractHorse && MonsterCompanions.owner(entity) != null;
    }

    /** Whether {@code entity} is some monster player's own mount. */
    public static boolean isMount(Entity entity) {
        if (entity == null) return false;
        for (String tag : entity.entityTags()) if (tag.startsWith(MOUNT)) return true;
        return false;
    }

    /** The live mount {@code player} rides as a horseman, wherever it is; null once it is gone. */
    public static AbstractHorse mount(ServerPlayer player) {
        var horse = MOUNTS.get(player.getUUID());
        if (horse == null) return null;
        var reason = horse.getRemovalReason();
        if (reason == null) {
            if (mountOf(horse, player)) return horse;
            MOUNTS.remove(player.getUUID());
            return null;
        }
        if (reason.shouldDestroy()) { MOUNTS.remove(player.getUUID()); return null; }
        // Unloaded or moved across dimensions: the live copy carries the same UUID. Kept while it is out of reach.
        for (ServerLevel level : player.level().getServer().getAllLevels())
            if (level.getEntity(horse.getUUID()) instanceof AbstractHorse live && mountOf(live, player)) {
                MOUNTS.put(player.getUUID(), live);
                return live;
            }
        return null;
    }

    private static boolean mountOf(Entity horse, ServerPlayer player) {
        return horse.isAlive() && !horse.isRemoved() && !MonsterCompanions.isDismissing(horse)
                && horse.entityTags().contains(MOUNT + player.getUUID()) && player.getUUID().equals(MonsterCompanions.owner(horse));
    }

    private static InteractionResult interact(Player p, Level level, InteractionHand hand, Entity target, EntityHitResult hit) {
        if (!(p instanceof ServerPlayer player) || !guarded(target)) return InteractionResult.PASS;
        var form = MonsterRoles.currentForm(player);
        if (form != null && form.mount() != null && mountOf(target, player)) {
            // Climbing back on is native; sneaking off again is too.
            if (player.getVehicle() != target && MonsterRoundRuntime.canAct(player)) board(player, (AbstractHorse) target);
            return InteractionResult.SUCCESS;
        }
        // Its owner's other uses of a companion horse (the soulcatcher) are the monster's own controls.
        if (form != null && player.getUUID().equals(MonsterCompanions.owner(target)) && !isMount(target)) return InteractionResult.PASS;
        return InteractionResult.FAIL;
    }

    /**
     * {@code player} just landed as a horseman (bound already): its mount comes out under it. A skeleton horse comes
     * down with the skeleton trap's lightning flash ({@code SkeletonTrapGoal.tick}), which harms nothing. The rider
     * climbs on once its own skin is shown ({@link #tick}).
     */
    static void summon(ServerPlayer player, MonsterForm form) {
        var type = form.mount();
        if (type == null) return;
        dismiss(player);
        var level = player.level();
        var horse = type.create(level, EntitySpawnReason.TRIGGERED);
        if (horse == null) return;
        horse.snapTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0);
        horse.yHeadRot = horse.getYRot(); horse.yBodyRot = horse.getYRot();
        // The native roll of speed, jump and health (ZombieHorse/SkeletonHorse.randomizeAttributes), always as a grown horse.
        horse.finalizeSpawn(level, level.getCurrentDifficultyAt(horse.blockPosition()), EntitySpawnReason.TRIGGERED,
                new AgeableMob.AgeableMobGroupData(false));
        horse.setAge(0);
        // AbstractHorse.getControllingPassenger: a saddled horse is steered by the player on it; the saddle slot wants it tame.
        horse.setTamed(true);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        // Slain, it leaves its native loot only: the saddle is no prize (§4).
        horse.setDropChance(EquipmentSlot.SADDLE, 0);
        horse.setPersistenceRequired();
        MonsterCompanions.adopt(player, horse);
        horse.entityTags().add(MOUNT + player.getUUID());
        if (!level.addFreshEntity(horse)) { horse.discard(); return; }
        MOUNTS.put(player.getUUID(), horse);
        BOARDING.add(player.getUUID());
        if (type == EntityTypes.SKELETON_HORSE) herald(level, horse.position());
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
     * A horseman just put down somewhere new (a retrack): its live mount comes along under it, across dimensions too.
     * A dead one stays dead.
     */
    static void follow(ServerPlayer player) {
        var horse = mount(player);
        if (horse == null || player.getVehicle() == horse) return;
        horse.ejectPassengers();
        if (horse.level() != player.level()) {
            if (!(horse.teleport(new TeleportTransition(player.level(), player.position(), Vec3.ZERO, player.getYRot(), 0,
                    TeleportTransition.DO_NOTHING)) instanceof AbstractHorse moved)) return;
            MOUNTS.put(player.getUUID(), moved);
        } else {
            horse.getNavigation().stop();
            horse.snapTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0);
            horse.setDeltaMovement(Vec3.ZERO);
            horse.resetFallDistance();
        }
        BOARDING.add(player.getUUID());
    }

    /**
     * Leaving the horseman form, or the sortie's companions leaving ({@link MonsterCompanions#clearOwner}): the mount
     * is gone at once, dropping nothing and playing no death.
     */
    static void dismiss(ServerPlayer player) {
        BOARDING.remove(player.getUUID());
        var horse = mount(player);
        MOUNTS.remove(player.getUUID());
        if (horse == null) return;
        horse.ejectPassengers();
        horse.discard();
    }

    /**
     * Seats riders waiting on their horse. The owner's own skin is refreshed with a Respawn packet, which a rider would
     * fall off by ({@code MonsterSkin.canRefresh} waits for the dismount instead), so a landing's boarding waits until
     * the skin is shown: the refresh runs at the end of the landing's tick ({@code MonsterDisguise.tick}, after
     * {@code MonsterRoles.tick}), and the rider is seated at the start of the next one's.
     */
    static void tick(MinecraftServer server) {
        for (UUID id : List.copyOf(BOARDING)) {
            var player = server.getPlayerList().getPlayer(id);
            var form = player == null ? null : MonsterRoles.currentForm(player);
            var horse = form == null || form.mount() == null ? null : mount(player);
            if (horse == null || !player.isAlive()) { BOARDING.remove(id); continue; }
            if (MonsterDisguise.skinRefreshPending(player)) continue;
            BOARDING.remove(id);
            if (horse.level() == player.level() && player.getVehicle() != horse && horse.distanceToSqr(player) <= BOARDING_REACH_SQR)
                board(player, horse);
        }
    }

    /** {@code AbstractHorse.doPlayerRide}, forced past a held sneak key or a boarding cooldown. */
    private static void board(ServerPlayer player, AbstractHorse horse) {
        horse.setEating(false);
        horse.clearStanding();
        player.setYRot(horse.getYRot());
        player.setXRot(horse.getXRot());
        player.startRiding(horse, true, true);
    }
}
