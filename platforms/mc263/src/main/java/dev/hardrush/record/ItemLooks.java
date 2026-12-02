package dev.hardrush.record;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How an item looks, apart from what it does: copies that keep only the components a viewer sees, and the text a record
 * keeps them as.
 */
public final class ItemLooks {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-records");

    /** What shapes and colours an item: its model, the armour it renders as, dye, trim, a head's skin, a banner's pattern. */
    private static final List<DataComponentType<?>> APPEARANCE = List.of(
            DataComponents.ITEM_MODEL, DataComponents.CUSTOM_MODEL_DATA, DataComponents.EQUIPPABLE, DataComponents.DYED_COLOR,
            DataComponents.TRIM, DataComponents.PROFILE, DataComponents.BANNER_PATTERNS, DataComponents.BASE_COLOR);

    /** The most UTF-8 bytes of an item text, as {@link dev.hardrush.core.record.FinisherLook} accepts it. */
    private static final int MAX_TEXT_BYTES = dev.hardrush.core.record.FinisherLook.MAX_ITEM_BYTES;

    private ItemLooks() {}

    /**
     * One of {@code worn} as a model wears it: its appearance alone, so neither its enchantments, its wear nor its name
     * show; an enchanted one keeps its glint, which says "enchanted" without telling which.
     */
    public static ItemStack display(ItemStack worn) {
        var shown = new ItemStack(worn.getItem());
        for (var type : APPEARANCE) copy(worn, shown, type);
        if (worn.hasFoil()) shown.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return shown;
    }

    /** As {@link #display}, keeping the name its owner gave it too: how a winner's gear is remembered. */
    public static ItemStack named(ItemStack worn) {
        var shown = display(worn);
        copy(worn, shown, DataComponents.CUSTOM_NAME);
        return shown;
    }

    /**
     * {@code stack} as JSON, through vanilla's item codec with {@code registries}; {@code null} for an empty stack, and for
     * one that cannot be encoded or whose text would be too long to keep, which is logged.
     */
    public static String encode(ItemStack stack, HolderLookup.Provider registries) {
        if (stack.isEmpty()) return null;
        try {
            var text = ItemStack.CODEC.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), stack).getOrThrow().toString();
            if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_TEXT_BYTES) return text;
            LOGGER.warn("The look of {} is too long to keep", stack.getItem());
        } catch (RuntimeException error) {
            LOGGER.warn("The look of {} cannot be kept", stack.getItem(), error);
        }
        return null;
    }

    /** What {@link #encode} wrote; an empty stack for {@code null} or anything unreadable, never an exception. */
    public static ItemStack decode(String text, HolderLookup.Provider registries) {
        if (text == null || text.isEmpty()) return ItemStack.EMPTY;
        try {
            return ItemStack.CODEC.parse(registries.createSerializationContext(JsonOps.INSTANCE), JsonParser.parseString(text))
                    .result().orElse(ItemStack.EMPTY);
        } catch (RuntimeException unreadable) {
            return ItemStack.EMPTY;
        }
    }

    private static <T> void copy(ItemStack from, ItemStack to, DataComponentType<T> type) {
        T value = from.get(type);
        if (value != null) to.set(type, value);
    }
}
