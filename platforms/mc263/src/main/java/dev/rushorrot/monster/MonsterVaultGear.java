package dev.rushorrot.monster;

import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet.GearPiece;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

/**
 * Which vault piece is worn, decided in one place: the armour the camp shows on the body is the armour a sortie lands
 * in, fresh or resumed.
 */
public final class MonsterVaultGear {
    static final String PURPOSE = "gear";

    private MonsterVaultGear() {}

    /**
     * {@code worn}: armour the monster put on in the camp, or the newest weapon, that the role can use; the others are
     * spares. Armour nobody put on is never worn for the monster.
     */
    public record Piece(GearPiece source, ItemStack stack, EquipmentSlot slot, boolean usable, boolean worn) {
        public boolean armor() { return slot.getType() == EquipmentSlot.Type.HUMANOID_ARMOR; }
    }

    /** Newest first; pieces that no longer decode are left out. At most one piece a slot is worn. */
    public static List<Piece> arrange(HolderLookup.Provider registries, List<GearPiece> gear, MonsterRole role) {
        var sorted = new ArrayList<>(gear);
        sorted.sort(Comparator.comparingInt(GearPiece::serial).reversed());
        var taken = EnumSet.noneOf(EquipmentSlot.class);
        var result = new ArrayList<Piece>();
        for (var piece : sorted) {
            var stack = MonsterGacha.decode(registries, piece.item());
            if (stack.isEmpty()) continue;
            var slot = MonsterGacha.equipmentSlot(piece.slot());
            boolean usable = piece.wearableBy(role);
            boolean chosen = slot.getType() != EquipmentSlot.Type.HUMANOID_ARMOR || piece.worn();
            result.add(new Piece(piece, stack, slot, usable, usable && chosen && taken.add(slot)));
        }
        return result;
    }

    /**
     * Puts the worn pieces on, weapons included unless {@code armorOnly}: a resumed body keeps the weapon it parked with.
     * Returns, bound, what must go to the backpack: the spares and whatever the new pieces replaced.
     */
    static List<ItemStack> wear(ServerPlayer player, List<Piece> pieces, boolean armorOnly) {
        var backpack = new ArrayList<ItemStack>();
        for (var piece : pieces) {
            var stack = MonsterItems.bind(player, piece.stack(), PURPOSE);
            if (!piece.worn() || armorOnly && !piece.armor()) { backpack.add(stack); continue; }
            var replaced = player.getItemBySlot(piece.slot());
            player.setItemSlot(piece.slot(), stack);
            if (!replaced.isEmpty()) backpack.add(replaced);
        }
        return backpack;
    }

    /**
     * Paid gear is never lost to a full backpack: it takes the place of free spawn gear, or else falls at the feet as
     * a world item. Free spawn gear that finds no room is simply gone.
     */
    static void stow(ServerPlayer player, ItemStack stack) {
        var inventory = player.getInventory();
        if (inventory.add(stack) || stack.isEmpty() || MonsterItems.matches(player, stack, MonsterRoles.SPAWN_GEAR)) return;
        for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++) {
            if (i == inventory.getSelectedSlot() || !MonsterItems.matches(player, inventory.getItem(i), MonsterRoles.SPAWN_GEAR)) continue;
            inventory.setItem(i, stack);
            return;
        }
        player.spawnAtLocation(player.level(), MonsterItems.unbind(stack));
    }
}
