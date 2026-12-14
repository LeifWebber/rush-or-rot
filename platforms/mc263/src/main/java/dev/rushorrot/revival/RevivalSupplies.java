package dev.rushorrot.revival;

import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ShopOffer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/**
 * Delivers the revival supplies bought from the wandering trader (docs/plan/复生补给解锁与商人对话.md 1.3): the carried
 * goods go into the body the profile adapter builds for the revived life, armour onto it where its slot is free; the
 * 要塞指针 takes the hotbar after them ({@link StrongholdCompass#give}); the bonus chest is set down where that body lands.
 */
public final class RevivalSupplies {
    /** How far from the landing spot the chest may stand, horizontally. */
    private static final int CHEST_REACH = 2;

    private RevivalSupplies() {}

    /**
     * Fills the fresh body of {@code life}'s revived human; called once, before its first resume snapshot. The body may
     * already hold what its previous life kept, so nothing it carries is replaced: the shield takes the off hand only
     * when that is free, and whatever finds no room joins {@code leftovers}, which the caller sets down only once the
     * body stands in the wild (the body is still in camp here).
     */
    public static void fill(ServerPlayer player, Participant life, java.util.List<ItemStack> leftovers) {
        for (var entry : life.merchant().supplyOf(life.lifeSequence()).entrySet()) {
            var offer = entry.getKey();
            // Landing supplies wait for the landing; the compass for the hotbar, after the 遗落之地.
            if (offer.landing() || offer == ShopOffer.STRONGHOLD_COMPASS) continue;
            for (var stack : stacks(offer, entry.getValue())) {
                var slot = wornIn(offer, stack);
                if (slot != null && player.getItemBySlot(slot).isEmpty()) player.setItemSlot(slot, stack);
                else give(player, stack, leftovers);
            }
        }
    }

    /**
     * What {@code purchases} of a carried supply put into the body, as native stacks: one purchase's goods times the
     * purchases, split at the item's stack size, so goods that never stack (a bed) come one per purchase.
     */
    static java.util.List<ItemStack> stacks(ShopOffer offer, int purchases) {
        var one = bundle(offer);
        int total = Math.multiplyExact(one.getCount(), purchases), max = one.getMaxStackSize();
        var stacks = new java.util.ArrayList<ItemStack>();
        for (int left = total; left > 0; left -= max) stacks.add(one.copyWithCount(Math.min(max, left)));
        return stacks;
    }

    /** Where the body wears a supply when that slot is free: armour in its own slot, the shield in the off hand. */
    private static EquipmentSlot wornIn(ShopOffer offer, ItemStack stack) {
        if (offer == ShopOffer.SHIELD) return EquipmentSlot.OFFHAND;
        var equippable = stack.get(net.minecraft.core.component.DataComponents.EQUIPPABLE);
        return equippable != null && equippable.slot().isArmor() ? equippable.slot() : null;
    }

    /**
     * What one purchase of a carried supply puts into the revived body; the wandering trader's shelf shows the same
     * stack. The 要塞指针's shelf icon is a plain compass: the one delivered is built with its targets at the revival.
     */
    public static ItemStack bundle(ShopOffer offer) {
        return switch (offer) {
            case STRONGHOLD_COMPASS -> new ItemStack(Items.COMPASS);
            case OAK_LOGS -> new ItemStack(Items.OAK_LOG, 5);
            case BREAD -> new ItemStack(Items.BREAD, 8);
            case BELL -> new ItemStack(Items.BELL);
            case COAL -> new ItemStack(Items.COAL, 8);
            case IRON_BUCKET -> new ItemStack(Items.BUCKET);
            case SHIELD -> new ItemStack(Items.SHIELD);
            case IRON_SWORD -> new ItemStack(Items.IRON_SWORD);
            case IRON_AXE -> new ItemStack(Items.IRON_AXE);
            case IRON_PICKAXE -> new ItemStack(Items.IRON_PICKAXE);
            case IRON_HELMET -> new ItemStack(Items.IRON_HELMET);
            case IRON_CHESTPLATE -> new ItemStack(Items.IRON_CHESTPLATE);
            case IRON_LEGGINGS -> new ItemStack(Items.IRON_LEGGINGS);
            case IRON_BOOTS -> new ItemStack(Items.IRON_BOOTS);
            case BOW -> new ItemStack(Items.BOW);
            case ARROWS -> new ItemStack(Items.ARROW, 8);
            case DIAMOND_SWORD -> new ItemStack(Items.DIAMOND_SWORD);
            case DIAMOND_AXE -> new ItemStack(Items.DIAMOND_AXE);
            case DIAMOND_PICKAXE -> new ItemStack(Items.DIAMOND_PICKAXE);
            case DIAMOND_HELMET -> new ItemStack(Items.DIAMOND_HELMET);
            case DIAMOND_CHESTPLATE -> new ItemStack(Items.DIAMOND_CHESTPLATE);
            case DIAMOND_LEGGINGS -> new ItemStack(Items.DIAMOND_LEGGINGS);
            case DIAMOND_BOOTS -> new ItemStack(Items.DIAMOND_BOOTS);
            case OBSIDIAN -> new ItemStack(Items.OBSIDIAN, 10);
            case FIRE_CHARGE -> new ItemStack(Items.FIRE_CHARGE);
            case GOLDEN_HELMET -> new ItemStack(Items.GOLDEN_HELMET);
            case BLAZE_ROD -> new ItemStack(Items.BLAZE_ROD);
            case ENDER_PEARL -> new ItemStack(Items.ENDER_PEARL);
            case BED -> new ItemStack(Items.BED.pick(net.minecraft.world.item.DyeColor.WHITE));
            default -> throw new IllegalArgumentException("Not a carried revival supply: " + offer);
        };
    }

    /**
     * Sets down a vanilla bonus chest next to the landed player, torches around it as vanilla's feature does. Where no
     * spot within reach takes it (a cliff edge, open water), its loot goes straight into the backpack. Returns whether
     * the chest was set down.
     */
    public static boolean bonusChest(ServerPlayer player) {
        var level = player.level();
        var origin = player.blockPosition();
        BlockPos spot = null;
        search:
        for (int radius = 1; radius <= CHEST_REACH; radius++) {
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                var top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.offset(dx, 0, dz));
                if (Math.abs(top.getY() - origin.getY()) > 2 || !standable(level, top)) continue;
                spot = top; break search;
            }
        }
        if (spot == null || !level.setBlock(spot, Blocks.CHEST.defaultBlockState(), 3)) { unpack(player); return false; }
        RandomizableContainer.setBlockEntityLootTable(level, level.getRandom(), spot, BuiltInLootTables.SPAWN_BONUS_CHEST);
        var torch = Blocks.TORCH.defaultBlockState();
        for (var direction : Direction.Plane.HORIZONTAL) {
            var at = spot.relative(direction);
            // Unlike world generation, only air or a replaceable plant such as short grass gives way, never a solid or built block.
            if (level.getBlockState(at).canBeReplaced() && level.getFluidState(at).isEmpty() && torch.canSurvive(level, at)
                    && !at.equals(origin) && !at.equals(origin.above())) level.setBlock(at, torch, 3);
        }
        return true;
    }

    /** An empty, dry cell on sturdy ground that neither the player nor anything solid occupies. */
    private static boolean standable(ServerLevel level, BlockPos at) {
        var state = level.getBlockState(at);
        return (state.isAir() || state.canBeReplaced() && state.getCollisionShape(level, at).isEmpty())
                && level.getFluidState(at).isEmpty()
                && level.getBlockState(at.below()).isFaceSturdy(level, at.below(), Direction.UP)
                && level.getFluidState(at.above()).isEmpty();
    }

    private static void unpack(ServerPlayer player) {
        var level = player.level();
        var table = level.getServer().reloadableRegistries().getLootTable(BuiltInLootTables.SPAWN_BONUS_CHEST);
        var chest = new SimpleContainer(27);
        table.fill(chest, new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(player.blockPosition()))
                .withLuck(player.getLuck()).withParameter(LootContextParams.THIS_ENTITY, player)
                .create(LootContextParamSets.CHEST), level.getRandom().nextLong());
        // Unpacked after landing, so a full backpack spills at the landed body's feet, and says so.
        for (var stack : chest.removeAllItems()) dev.rushorrot.player.Spills.give(player, stack);
    }

    /** Into the backpack; what does not fit joins {@code leftovers}, set down once the body has landed. */
    private static void give(ServerPlayer player, ItemStack stack, java.util.List<ItemStack> leftovers) {
        if (stack.isEmpty()) return;
        // A partial fit still answers true and leaves the rest in the stack.
        player.getInventory().add(stack);
        if (!stack.isEmpty()) leftovers.add(stack);
    }

    /** Whether {@code life}'s supplies hold anything bought at all. */
    public static boolean any(Participant life) { return !life.merchant().supplyOf(life.lifeSequence()).isEmpty(); }

    public static int count(Participant life, ShopOffer offer) { return life.merchant().count(life.lifeSequence(), offer); }
}
