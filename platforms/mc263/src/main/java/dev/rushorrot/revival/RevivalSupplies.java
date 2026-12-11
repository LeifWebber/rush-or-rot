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
 * Delivers the revival supplies bought from the witch (docs/plan/复生补给与女巫说明.md 2): the carried goods go into the
 * body the profile adapter builds for the revived life, the bonus chest is set down where that body lands.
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
        for (var entry : life.witch().supplyOf(life.lifeSequence()).entrySet()) {
            var offer = entry.getKey();
            // Landing supplies wait for the landing.
            if (offer.landing()) continue;
            var stack = bundle(offer);
            stack.setCount(stack.getCount() * entry.getValue());
            if (offer == ShopOffer.SHIELD && player.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty())
                player.setItemSlot(EquipmentSlot.OFFHAND, stack);
            else give(player, stack, leftovers);
        }
    }

    /** What one purchase of a carried supply puts into the revived body; the witch's shelf shows the same stack. */
    public static ItemStack bundle(ShopOffer offer) {
        return switch (offer) {
            case IRON_BUCKET -> new ItemStack(Items.BUCKET);
            case OAK_LOGS -> new ItemStack(Items.OAK_LOG, 5);
            case COAL -> new ItemStack(Items.COAL, 8);
            case IRON_PICKAXE -> new ItemStack(Items.IRON_PICKAXE);
            case SHIELD -> new ItemStack(Items.SHIELD);
            case ARROWS -> new ItemStack(Items.ARROW, 8);
            case FLINT_AND_STEEL -> new ItemStack(Items.FLINT_AND_STEEL);
            case BELL -> new ItemStack(Items.BELL);
            case BREAD -> new ItemStack(Items.BREAD, 8);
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
    public static boolean any(Participant life) { return !life.witch().supplyOf(life.lifeSequence()).isEmpty(); }

    public static int count(Participant life, ShopOffer offer) { return life.witch().count(life.lifeSequence(), offer); }
}
