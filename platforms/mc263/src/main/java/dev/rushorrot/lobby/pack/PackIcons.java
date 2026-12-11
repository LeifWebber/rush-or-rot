package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.PackLook;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The item a lobby pack shows in the menus (its {@link PackLook#icon}). Only the item type is a pack's icon: the
 * stack's components (a potion's contents, a banner's pattern, a head's skin) are not kept, so every vanilla client
 * draws it the same.
 */
public final class PackIcons {
    /** A pack without an icon, or with one this server does not know, shows a bundle: a bag of things, packed. */
    public static final Item DEFAULT = Items.BUNDLE;

    private PackIcons() {}

    /** The item {@code look} shows. */
    public static Item item(PackLook look) { return item(look.icon()).orElse(DEFAULT); }

    /** The item {@code id} names on this server; empty for null, a malformed id, an unknown item or air. */
    public static java.util.Optional<Item> item(String id) {
        var parsed = id == null ? null : Identifier.tryParse(id);
        if (parsed == null) return java.util.Optional.empty();
        return BuiltInRegistries.ITEM.getOptional(parsed).filter(item -> item != Items.AIR);
    }

    /** The icon id {@code stack} would set: its item type's. */
    public static String id(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(); }
}
