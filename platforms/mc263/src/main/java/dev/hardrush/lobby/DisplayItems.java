package dev.hardrush.lobby;

import java.util.List;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

/** Items shown in someone's place: a camp model's gear, a winner's look on a podium. */
public final class DisplayItems {
    /** The components that decide how an item looks when held or worn, and nothing else. */
    private static final List<DataComponentType<?>> LOOKS = List.of(
            DataComponents.ITEM_MODEL, DataComponents.CUSTOM_MODEL_DATA, DataComponents.EQUIPPABLE, DataComponents.DYED_COLOR,
            DataComponents.TRIM, DataComponents.PROFILE, DataComponents.BANNER_PATTERNS, DataComponents.BASE_COLOR);

    private DisplayItems() {}

    /**
     * A fresh stack of the same item carrying only how {@code worn} looks. Everything else (a lodestone compass's
     * target, a book's pages, a bundle's contents, durability, a name) stays with the original, and wear alone never
     * changes what is shown.
     */
    public static ItemStack displayCopy(ItemStack worn) {
        var shown = new ItemStack(worn.getItem());
        for (var type : LOOKS) copyComponent(worn, shown, type);
        // The glint says "enchanted" without telling which enchantments.
        if (worn.hasFoil()) shown.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return shown;
    }

    private static <T> void copyComponent(ItemStack from, ItemStack to, DataComponentType<T> type) {
        T value = from.get(type);
        if (value != null) to.set(type, value);
    }
}
