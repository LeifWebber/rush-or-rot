package dev.rushorrot.monster;

import dev.rushorrot.core.round.MonsterBoxPool;
import dev.rushorrot.core.round.MonsterBoxPool.Result;
import dev.rushorrot.monster.mixin.CreeperPoweredAccessor;
import dev.rushorrot.notice.Notices;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;

/**
 * A zombie's monster box (docs/plan/怪物盲盒.md): a bound spawn egg that lets out a random creature drawn by the
 * soulcatcher's tier. What it lets out is the owner's companion, like a hatched egg's zombie: it never aims at its
 * owner, its damage and kills credit the owner, and it dies without loot when the owner's sortie ends. The one
 * exception is the backfire, which comes out wild and after its owner.
 */
public final class MonsterBox {
    public static final String PURPOSE = "monster_box";
    /** The box's promise, in {@link Notices} markup; the witch's shop says it under the box too. */
    public static final String TAGLINE = "**升级拘魂袋**，它能开出**更疯狂的东西**";
    private static final String USAGE = "右键方块或水面，放出一只随机生物";
    private static final Rarity[] RARITIES = {Rarity.COMMON, Rarity.UNCOMMON, Rarity.RARE, Rarity.EPIC};
    /** The sculk shrieker's warden search (SculkShriekerBlockEntity → SpawnUtil.trySpawnMob): 20 tries, ±5 across, ±6 up and down. */
    private static final int WARDEN_ATTEMPTS = 20, WARDEN_RANGE_XZ = 5, WARDEN_RANGE_Y = 6;

    private static final java.util.Set<EntityType<?>> OFF_HAND_SHOWN = java.util.Set.of(EntityTypes.ZOMBIE, EntityTypes.HUSK,
            EntityTypes.DROWNED, EntityTypes.ZOMBIE_VILLAGER, EntityTypes.SKELETON, EntityTypes.STRAY, EntityTypes.BOGGED,
            EntityTypes.PARCHED, EntityTypes.WITHER_SKELETON, EntityTypes.PIGLIN_BRUTE);

    private MonsterBox() {}

    /** {@code count} boxes for this deployment, named in the colour of its soulcatcher's rarity. */
    public static ItemStack stack(ServerPlayer player, int count) {
        var stack = new ItemStack(Items.ZOMBIE_SPAWN_EGG, count);
        stack.set(DataComponents.ITEM_NAME, Component.literal("怪物盲盒"));
        stack.set(DataComponents.RARITY, RARITIES[Math.min(MonsterSoulcatcher.tier(player), RARITIES.length - 1)]);
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        dev.rushorrot.notice.ItemText.lore(stack, TAGLINE);
        return MonsterItems.bind(player, stack, PURPOSE);
    }

    public static boolean isBox(ServerPlayer player, ItemStack stack) { return MonsterItems.matches(player, stack, PURPOSE); }

    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        return isBox(player, stack) ? Optional.of(USAGE) : Optional.empty();
    }

    /** Boxes carried over a pause or an upgrade take this deployment's colour; their count is kept. */
    public static void refresh(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (isBox(player, stack)) inventory.setItem(i, stack(player, stack.getCount()));
        }
    }

    /** Right-click on a block: the clicked face, as a native spawn egg picks it. */
    public static boolean useOn(ServerPlayer player, InteractionHand hand, BlockHitResult hit) {
        if (!usable(player, player.getItemInHand(hand))) return false;
        var landing = MonsterCompanions.landingOn(player, hit);
        return landing != null && open(player, hand, landing);
    }

    /** Right-click into the air: only a liquid source along the view takes the creature, as with a native egg. */
    public static boolean use(ServerPlayer player, InteractionHand hand) {
        if (!usable(player, player.getItemInHand(hand))) return false;
        var landing = MonsterCompanions.landingInLiquid(player);
        return landing != null && open(player, hand, landing);
    }

    private static boolean usable(ServerPlayer player, ItemStack stack) {
        return player.isAlive() && MonsterRoundRuntime.canAct(player) && !MonsterRoles.binding(player).isEmpty() && isBox(player, stack);
    }

    /**
     * Where the landing is refused (unloaded, outside the border, protected) the box is kept and nothing is drawn, so a
     * refusal never tells what was inside. Anywhere else the creature comes out without asking whether it fits.
     *
     * <p>Invariant: every refusal a player can provoke happens before the draw. A failure after it keeps the box, so a
     * check added to {@link #letOut} (room, light, anything the player controls) would become a free redraw; such a
     * check belongs ahead of the draw, and must not depend on the result.
     */
    static boolean open(ServerPlayer player, InteractionHand hand, MonsterCompanions.Landing landing) {
        if (!MonsterCompanions.landable(player, landing)) { Notices.refuse(player, "这里放不出生物"); return false; }
        dev.rushorrot.lobby.LobbyRuntime.interruptChannel(player, "使用物品");
        var result = MonsterBoxPool.draw(MonsterSoulcatcher.tier(player), player.getRandom().nextInt(MonsterBoxPool.TOTAL));
        var mob = letOut(player, landing, result);
        // Only the level refusing the entity itself gets here; nothing the player chose decides it.
        if (mob == null) { Notices.refuse(player, "怪物盲盒没能打开"); return false; }
        player.getItemInHand(hand).shrink(1);
        player.inventoryMenu.broadcastChanges();
        var level = player.level();
        level.gameEvent(player, GameEvent.ENTITY_PLACE, landing.pos());
        if (result.companion()) {
            for (Entity body : mob.getSelfAndPassengers().toList())
                if (body instanceof Mob companion && showsOffHand(companion) && player.getRandom().nextInt(100) < MonsterBoxPool.TOTEM_PERCENT) handTotem(companion);
        }
        announce(level, mob, result.fanfare(MonsterSoulcatcher.tier(player)));
        String told = "开出：" + Notices.key(result.title());
        Notices.hint(player, switch (result) {
            case WITHER -> told + " · 正在蓄力，快离开";
            case IRON_GOLEM -> told + " · 它冲你来了，快跑";
            default -> told;
        });
        return true;
    }

    /**
     * Whether players see what this creature holds in its off hand. Only the species drawn with the humanoid model
     * show both hands: the zombies, the skeletons and the piglin brute. A totem nobody can see would be a death that
     * nobody can read, so the rest (no hands at all, or a model that shows only the main hand, like the illagers'
     * and the witch's) never get one.
     */
    static boolean showsOffHand(Mob mob) { return OFF_HAND_SHOWN.contains(mob.getType()); }

    /**
     * A totem of undying in the off hand, never told to the owner: any creature holding one is saved by it once
     * (LivingEntity.checkTotemDeathProtection reads both hands of every living entity). Dying spends it, so it never
     * drops. An off hand the native spawn already filled is left alone.
     */
    static boolean handTotem(Mob mob) {
        if (!mob.getOffhandItem().isEmpty()) return false;
        mob.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
        return true;
    }

    /**
     * Sounds in the level, so the humans nearby hear them too. A notable result clinks like a vault; a jackpot
     * carries twice as far; a backfire lands like an anvil.
     */
    private static void announce(ServerLevel level, Mob mob, MonsterBoxPool.Fanfare fanfare) {
        switch (fanfare) {
            case NOTABLE -> level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.VAULT_EJECT_ITEM, SoundSource.HOSTILE, 1, 1);
            case JACKPOT -> level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.HOSTILE, 2, 1);
            case BACKFIRE -> level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.ANVIL_LAND, SoundSource.HOSTILE, 1, .8F);
            case NONE -> {}
        }
    }

    /**
     * Builds {@code result} at the landing and lets it out: as the owner's companions, riders and mounts alike, or for
     * a backfire wild and angry at the owner. Null when the level refuses the creature (e.g. a hostile in peaceful), in
     * which case nothing is left behind.
     */
    static Mob letOut(ServerPlayer player, MonsterCompanions.Landing landing, Result result) {
        var root = build(player, landing, result);
        return result.companion() ? letOut(player, root) : turnLoose(player, root);
    }

    /**
     * Lets {@code root} out as nobody's: it keeps its native allegiances, earns its opener nothing and outlives the
     * sortie. It starts on the opener, who stands nearest; after that its own goals choose, and those already take a
     * monster player for the species it wears (NearestSpeciesTargetMixin), so an iron golem hunts a zombie player and
     * the zombies around them as it hunts any zombie.
     */
    private static Mob turnLoose(ServerPlayer player, Mob root) {
        if (root == null || !player.level().addFreshEntity(root)) return null;
        root.setTarget(player);
        return root;
    }

    /**
     * Lets {@code root}, built but not yet in the level, out with everything riding it as the owner's companions. Null
     * when there is nothing to let out or the level refuses it, in which case nothing is left behind.
     */
    static Mob letOut(ServerPlayer player, Mob root) {
        var level = player.level();
        if (root == null) return null;
        var bodies = root.getSelfAndPassengers().toList();
        for (Entity body : bodies) {
            if (!(body instanceof Mob mob)) continue;
            MonsterCompanions.adopt(player, mob);
            mob.setPersistenceRequired();
        }
        if (!level.addFreshEntity(root)) { bodies.forEach(Entity::discard); return null; }
        for (Entity body : bodies) if (body != root) level.addFreshEntity(body);
        return root;
    }

    private static Mob build(ServerPlayer player, MonsterCompanions.Landing landing, Result result) {
        var level = player.level();
        return switch (result) {
            case ZOMBIE, HUSK, DROWNED, ZOMBIE_VILLAGER -> zombie(player, landing, zombieType(result), false);
            case BABY_ZOMBIE -> zombie(player, landing, EntityTypes.ZOMBIE, true);
            case ZOMBIE_HORSEMAN -> squad(player, landing, MonsterForm.ZOMBIE_HORSEMAN);
            case CHICKEN_JOCKEY -> {
                // As Zombie.finalizeSpawn makes one: a jockey chicken carrying a baby zombie.
                var chicken = placed(player, landing, EntityTypes.CHICKEN, EntitySpawnReason.JOCKEY, null);
                if (chicken == null) yield null;
                ((Chicken) chicken).setChickenJockey(true);
                var baby = rider(level, chicken, EntityTypes.ZOMBIE, new Zombie.ZombieGroupData(true, false));
                if (baby instanceof Zombie zombie) zombie.setBaby(true);
                yield chicken;
            }
            case SPIDER_JOCKEY -> {
                // As Spider.finalizeSpawn makes one; a spider that already rolled its own native rider keeps it.
                var spider = placed(player, landing, EntityTypes.SPIDER, EntitySpawnReason.SPAWN_ITEM_USE, null);
                if (spider != null && !spider.isVehicle()) rider(level, spider, EntityTypes.SKELETON, null);
                yield spider;
            }
            case WITHER -> {
                // Summoned like the soul-sand build (WitherSkullBlock): charging and invulnerable, then a blast and a global sound.
                var wither = EntityTypes.WITHER.create(level, EntitySpawnReason.TRIGGERED);
                if (wither == null) yield null;
                MonsterCompanions.placeAnyway(player, wither, landing);
                wither.makeInvulnerable();
                yield wither;
            }
            case WARDEN -> warden(player, landing);
            case CHARGED_CREEPER -> {
                // As lightning leaves one (Creeper.thunderHit), without the bolt.
                var creeper = placed(player, landing, EntityTypes.CREEPER, EntitySpawnReason.SPAWN_ITEM_USE, null);
                if (creeper != null) creeper.getEntityData().set(CreeperPoweredAccessor.ror$poweredData(), true);
                yield creeper;
            }
            case BABY_RABBIT, BABY_VILLAGER -> {
                var young = placed(player, landing, simpleType(result), EntitySpawnReason.SPAWN_ITEM_USE, null);
                if (young != null) young.setBaby(true);
                yield young;
            }
            // Listed one by one, with no default: a result added to the pool fails to compile until it is built here.
            case SKELETON, SPIDER, STRAY, BOGGED, PARCHED, CAVE_SPIDER, SLIME, MAGMA_CUBE,
                 CREEPER, WITCH, PILLAGER, VINDICATOR, WITHER_SKELETON, BLAZE,
                 EVOKER, BREEZE, PIGLIN_BRUTE, RAVAGER, IRON_GOLEM, CHICKEN, PIG, VILLAGER ->
                    placed(player, landing, simpleType(result), EntitySpawnReason.SPAWN_ITEM_USE, null);
        };
    }

    /**
     * The native rider of {@code form}'s kind on its mount, placed at the landing but not yet in the level, as vanilla
     * only makes them where they spawn naturally: a zombie horse carrying a grown zombie with an iron spear
     * (ZombieHorse.finalizeSpawn), a camel husk carrying a grown husk with an iron spear and a parched behind
     * (Husk.finalizeSpawn), or a zombie nautilus carrying a grown drowned with a trident (Drowned.finalizeSpawn).
     * The box's 僵尸骑兵 and a squad egg's ({@link MonsterCompanions}) alike. No mount is tamed nor saddled: the
     * rider in front steers it as a native one does.
     */
    static Mob squad(ServerPlayer player, MonsterCompanions.Landing landing, MonsterForm form) {
        if (form.squad() == null) throw new IllegalArgumentException("No squad for " + form);
        // Always grown, never a foal too small to carry its rider. A lone spawn's group data already rolls no foal
        // (AgeableMob.finalizeSpawn skips the first of a group); asking for no baby and setting the age keep that explicit.
        var mount = placed(player, landing, form.mount(), EntitySpawnReason.SPAWN_ITEM_USE,
                new net.minecraft.world.entity.AgeableMob.AgeableMobGroupData(false));
        if (mount == null) return null;
        if (mount instanceof net.minecraft.world.entity.AgeableMob ageable) ageable.setAge(0);
        // Explicit group data: a grown rider, and no chicken (Zombie) or camel (Husk: not a natural spawn) of its own.
        var rider = rider(player.level(), mount, form.type, new Zombie.ZombieGroupData(false, false));
        var weapon = form.gear != null && !form.gear.worn() ? form.gear.item().get().getItem() : null;
        if (rider != null && weapon != null) rider.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(weapon));
        // Seated after the rider, so the rider in front steers (Mob.getControllingPassenger, CamelHusk.isMobControlled).
        if (form.pillion() != null) rider(player.level(), mount, form.pillion(), null);
        return mount;
    }

    private static Mob zombie(ServerPlayer player, MonsterCompanions.Landing landing, EntityType<? extends Zombie> type, boolean baby) {
        // Explicit group data keeps the box's own odds: no native baby roll and no native chicken jockey.
        var zombie = (Zombie) placed(player, landing, type, EntitySpawnReason.SPAWN_ITEM_USE, new Zombie.ZombieGroupData(baby, false));
        if (zombie != null) zombie.setBaby(baby);
        return zombie;
    }

    /** A native spawn-egg creature at the landing, finalized like one; null when the level refuses the type. */
    private static Mob placed(ServerPlayer player, MonsterCompanions.Landing landing, EntityType<? extends Mob> type,
                              EntitySpawnReason reason, net.minecraft.world.entity.SpawnGroupData data) {
        var level = player.level();
        var mob = type.create(level, reason);
        if (mob == null) return null;
        MonsterCompanions.placeAnyway(player, mob, landing);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), reason, data);
        return mob;
    }

    private static Mob rider(ServerLevel level, Mob mount, EntityType<? extends Mob> type, net.minecraft.world.entity.SpawnGroupData data) {
        var rider = type.create(level, EntitySpawnReason.JOCKEY);
        if (rider == null) return null;
        rider.snapTo(mount.getX(), mount.getY(), mount.getZ(), mount.getYRot(), 0);
        rider.finalizeSpawn(level, level.getCurrentDifficultyAt(mount.blockPosition()), EntitySpawnReason.JOCKEY, data);
        rider.startRiding(mount, false, false);
        return rider;
    }

    /**
     * The warden digs its way out, as a sculk shrieker summons it: a spot found by the shrieker's own search around the
     * landing, or the landing itself when none is found, so a box is never refused for want of room.
     */
    private static Mob warden(ServerPlayer player, MonsterCompanions.Landing landing) {
        var level = player.level();
        var random = level.getRandom();
        for (int attempt = 0; attempt < WARDEN_ATTEMPTS; attempt++) {
            var pos = landing.pos().offset(Mth.randomBetweenInclusive(random, -WARDEN_RANGE_XZ, WARDEN_RANGE_XZ), WARDEN_RANGE_Y,
                    Mth.randomBetweenInclusive(random, -WARDEN_RANGE_XZ, WARDEN_RANGE_XZ)).mutable();
            if (!level.getWorldBorder().isWithinBounds(pos) || !onTopOfCollider(level, pos)) continue;
            var warden = EntityTypes.WARDEN.create(level, null, pos.immutable(), EntitySpawnReason.TRIGGERED, false, false);
            if (warden == null) return null;
            if (warden.checkSpawnRules(level, EntitySpawnReason.TRIGGERED) && warden.checkSpawnObstruction(level)) return warden;
            warden.discard();
        }
        return placed(player, landing, EntityTypes.WARDEN, EntitySpawnReason.TRIGGERED, null);
    }

    /**
     * SpawnUtil's downward scan with {@code Strategy.ON_TOP_OF_COLLIDER}: the first full-topped block with room above,
     * leaving {@code pos} just above it. Only loaded chunks are read, so the search never loads terrain.
     */
    private static boolean onTopOfCollider(ServerLevel level, BlockPos.MutableBlockPos pos) {
        if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return false;
        var above = new BlockPos.MutableBlockPos().set(pos);
        var aboveState = level.getBlockState(above);
        for (int y = WARDEN_RANGE_Y; y >= -WARDEN_RANGE_Y; y--) {
            pos.move(Direction.DOWN);
            above.setWithOffset(pos, Direction.UP);
            var state = level.getBlockState(pos);
            if (aboveState.getCollisionShape(level, above).isEmpty() && Block.isFaceFull(state.getCollisionShape(level, pos), Direction.UP)) {
                pos.move(Direction.UP);
                return true;
            }
            aboveState = state;
        }
        return false;
    }

    private static EntityType<? extends Zombie> zombieType(Result result) {
        return switch (result) {
            case HUSK -> EntityTypes.HUSK;
            case DROWNED -> EntityTypes.DROWNED;
            case ZOMBIE_VILLAGER -> EntityTypes.ZOMBIE_VILLAGER;
            default -> EntityTypes.ZOMBIE;
        };
    }

    private static EntityType<? extends Mob> simpleType(Result result) {
        return switch (result) {
            case SKELETON -> EntityTypes.SKELETON;
            case SPIDER -> EntityTypes.SPIDER;
            case STRAY -> EntityTypes.STRAY;
            case BOGGED -> EntityTypes.BOGGED;
            case PARCHED -> EntityTypes.PARCHED;
            case CAVE_SPIDER -> EntityTypes.CAVE_SPIDER;
            case SLIME -> EntityTypes.SLIME;
            case MAGMA_CUBE -> EntityTypes.MAGMA_CUBE;
            case CREEPER -> EntityTypes.CREEPER;
            case WITCH -> EntityTypes.WITCH;
            case PILLAGER -> EntityTypes.PILLAGER;
            case VINDICATOR -> EntityTypes.VINDICATOR;
            case WITHER_SKELETON -> EntityTypes.WITHER_SKELETON;
            case BLAZE -> EntityTypes.BLAZE;
            case EVOKER -> EntityTypes.EVOKER;
            case BREEZE -> EntityTypes.BREEZE;
            case PIGLIN_BRUTE -> EntityTypes.PIGLIN_BRUTE;
            case RAVAGER -> EntityTypes.RAVAGER;
            case CHICKEN -> EntityTypes.CHICKEN;
            case PIG -> EntityTypes.PIG;
            case VILLAGER, BABY_VILLAGER -> EntityTypes.VILLAGER;
            case BABY_RABBIT -> EntityTypes.RABBIT;
            case IRON_GOLEM -> EntityTypes.IRON_GOLEM;
            default -> throw new IllegalArgumentException("Not a single creature: " + result);
        };
    }
}
