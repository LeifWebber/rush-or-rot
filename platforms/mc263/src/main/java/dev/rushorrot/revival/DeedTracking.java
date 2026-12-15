package dev.rushorrot.revival;

import dev.rushorrot.core.round.Deed;
import dev.rushorrot.core.round.Deeds;
import dev.rushorrot.round.RoundRuntime;
import java.util.Map;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Where the platform sees the deeds of 本轮事迹 (docs/plan/复生补给解锁与商人对话.md 1.1) happen and reports them to the
 * round ({@link RoundRuntime#deed}), which keeps only a living human's in the round worlds. Nothing is ever told to the
 * player: the wandering trader's shelf is where the deeds show. The structures reached are {@link StrongholdCompass}'s.
 */
public final class DeedTracking {
    /** The items whose crafting is a deed of its own. */
    private static final Map<Item, Deed> CRAFTED = Map.of(
            Items.IRON_PICKAXE, Deed.CRAFTED_IRON_PICKAXE, Items.IRON_HELMET, Deed.CRAFTED_IRON_HELMET,
            Items.IRON_CHESTPLATE, Deed.CRAFTED_IRON_CHESTPLATE, Items.IRON_LEGGINGS, Deed.CRAFTED_IRON_LEGGINGS,
            Items.IRON_BOOTS, Deed.CRAFTED_IRON_BOOTS, Items.DIAMOND_PICKAXE, Deed.CRAFTED_DIAMOND_PICKAXE,
            Items.DIAMOND_HELMET, Deed.CRAFTED_DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Deed.CRAFTED_DIAMOND_CHESTPLATE,
            Items.DIAMOND_LEGGINGS, Deed.CRAFTED_DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS, Deed.CRAFTED_DIAMOND_BOOTS);

    private DeedTracking() {}

    /** Native award RETURN, beside the records' and the bounty's: a completed advancement that is a deed. */
    public static void advancementAwarded(ServerPlayer player, AdvancementHolder holder, boolean changed) {
        if (!changed) return;
        var deed = Deed.forAdvancement(holder.id().toString()).orElse(null);
        if (deed != null && player.getAdvancements().getOrStartProgress(holder).isDone()) record(player, deed);
    }

    /** After a block was broken by hand: obsidian, never crying obsidian, is a nether exploration. */
    public static void mined(ServerPlayer player, BlockState state) {
        if (state.is(Blocks.OBSIDIAN)) record(player, Deed.NETHER_EXPLORED);
    }

    /** After any living entity died: a blaze whose killing blow was a player's own, an arrow it shot included. */
    public static void died(LivingEntity entity, DamageSource source) {
        if (entity.getType() == EntityTypes.BLAZE && source.getEntity() instanceof ServerPlayer killer) record(killer, Deed.BLAZE_SLAIN);
    }

    /**
     * {@code ItemStack.onCraftedBy}: the player took {@code result} out of a crafting grid, a furnace, a stonecutter, a
     * smithing table or a villager's trade. Only the ten items of 1.1 count. A smithing table hands back the armour that
     * went in with a trim added, a piece the player never made, so a trimmed piece is not counted; crafting and
     * villagers' default trades never trim one.
     */
    public static void crafted(Player player, ItemStack result) {
        if (!(player instanceof ServerPlayer crafter) || result.has(DataComponents.TRIM)) return;
        var deed = CRAFTED.get(result.getItem());
        if (deed != null) record(crafter, deed);
    }

    /** An adult piglin took a gold ingot from {@code player}, handed over or thrown; a nether exploration too. */
    public static void bartered(ServerPlayer player) { record(player, Deed.PIGLIN_BARTER); }

    private static void record(ServerPlayer player, Deed deed) { RoundRuntime.deed(player, Deeds.Note.of(deed)); }
}
