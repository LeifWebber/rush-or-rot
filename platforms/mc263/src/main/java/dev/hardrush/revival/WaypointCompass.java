package dev.hardrush.revival;

import dev.hardrush.notice.ItemText;
import dev.hardrush.notice.Notices;
import dev.hardrush.world.RoundWorldBundle;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.Level;

/**
 * The waypoint compasses a revived human lands with: a vanilla lodestone compass bound to no lodestone
 * ({@code tracked = false}) whose {@link LodestoneTracker} target is the waypoint. The vanilla client points that needle
 * at the target for whoever holds it, so each is an ordinary item: thrown, picked up, handed over, stolen, stored or lost
 * with a death like anything else, never expiring. Held, the action bar adds the dimension, coordinates and distance.
 * Only the custom data tells the kinds apart; the target travels with the item, so a compass outlives restarts.
 */
public final class WaypointCompass {
    /** A height gap beyond this many blocks is spelled out, since the needle and the distance are horizontal. */
    static final int HEIGHT_GAP = 8;

    /** What a compass points back to; each kind has its own custom data key, name and description. */
    public enum Kind {
        /** 遗落之地 (docs/plan/遗落之地.md): where the owner's previous human life fell. */
        FALLEN("hardrush_fallen_compass", " 的遗落之地", " 倒下的地方"),
        /** 要塞指针 (docs/plan/要塞指针.md): the stronghold the owner found this round. */
        STRONGHOLD("hardrush_stronghold_compass", " 的要塞指针", " 找到的要塞");

        private final String key, name, lore;

        Kind(String key, String name, String lore) { this.key = key; this.name = name; this.lore = lore; }
    }

    private WaypointCompass() {}

    /** Named for its owner: anyone may end up holding it, and a player may carry several. */
    public static ItemStack stack(Kind kind, String owner, GlobalPos at) {
        var stack = new ItemStack(Items.COMPASS);
        // A lodestone compass's own name would win over ITEM_NAME, so the name is a non-italic custom name.
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(owner + kind.name).withStyle(Style.EMPTY.withItalic(false)));
        stack.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(at), false));
        var tag = new CompoundTag();
        tag.put(kind.key, new CompoundTag());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return ItemText.lore(stack, "指向 " + Notices.key(owner) + kind.lore);
    }

    public static boolean is(Kind kind, ItemStack stack) { return kind(stack).filter(kind::equals).isPresent(); }

    /** Which waypoint compass {@code stack} is; empty for any other stack. */
    public static Optional<Kind> kind(ItemStack stack) {
        if (stack.isEmpty() || !stack.is(Items.COMPASS)) return Optional.empty();
        var tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        for (var kind : Kind.values()) if (tag.contains(kind.key)) return Optional.of(kind);
        return Optional.empty();
    }

    /**
     * Where a {@code kind} compass points; empty for any other stack. The needle's own target, so a compass someone
     * rebinds to a lodestone reports the lodestone the needle now follows.
     */
    public static Optional<GlobalPos> target(Kind kind, ItemStack stack) {
        if (!is(kind, stack)) return Optional.empty();
        var tracker = stack.get(DataComponents.LODESTONE_TRACKER);
        return tracker == null ? Optional.empty() : tracker.target();
    }

    /** Whether the body already holds a {@code kind} compass pointing at {@code at}, anywhere including the off hand. */
    public static boolean holds(ServerPlayer player, Kind kind, GlobalPos at) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (target(kind, inventory.getItem(slot)).filter(at::equals).isPresent()) return true;
        }
        return false;
    }

    /** Where it points and how far, on the action bar while held; the same line for every kind. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        var at = kind(stack).flatMap(kind -> target(kind, stack));
        if (at.isEmpty()) return Optional.empty();
        var spot = at.get();
        String where = place(player.level().getServer(), spot);
        if (!spot.dimension().equals(player.level().dimension())) return Optional.of(where + " · 不在当前维度");
        double dx = spot.pos().getX() + .5 - player.getX(), dz = spot.pos().getZ() + .5 - player.getZ();
        String hint = where + " · 距离 " + Notices.key(Math.round(Math.sqrt(dx * dx + dz * dz))) + " 格";
        // The distance is horizontal like the needle, which cannot tell a deep cave or a cliff top from the spot;
        // a height gap beyond HEIGHT_GAP says which way to go.
        int dy = spot.pos().getY() - player.getBlockY();
        if (Math.abs(dy) > HEIGHT_GAP) hint += " · " + (dy < 0 ? "下方 " : "上方 ") + Notices.key(Math.abs(dy)) + " 格";
        return Optional.of(hint);
    }

    /**
     * Puts {@code compass} into the leftmost empty hotbar slot, so the player finds it without opening the backpack.
     * With the hotbar full, the rightmost item that is no waypoint compass itself makes room: it moves into the backpack
     * proper (slots 9–35, stacking first), never back into the hotbar, and what finds no room there joins
     * {@code leftovers}. The leftmost slots usually hold the main weapons of a returned backpack, so the right end gives
     * way. The compass is never lost, and never pushes another waypoint compass out of the hotbar.
     */
    public static void toHotbar(ServerPlayer player, ItemStack compass, List<ItemStack> leftovers) {
        var inventory = player.getInventory();
        int hotbar = Inventory.getSelectionSize();
        for (int slot = 0; slot < hotbar; slot++) {
            if (inventory.getItem(slot).isEmpty()) { inventory.setItem(slot, compass); return; }
        }
        int last = hotbar - 1;
        while (last >= 0 && kind(inventory.getItem(last)).isPresent()) last--;
        // A hotbar of nothing but waypoint compasses: this one is the one that goes to the backpack.
        var displaced = last < 0 ? compass : inventory.getItem(last);
        if (last >= 0) inventory.setItem(last, compass);
        int end = Inventory.INVENTORY_SIZE;
        // Inventory.add would look at the hotbar again, where the compass must stay; only the backpack takes it.
        for (int slot = hotbar; slot < end && !displaced.isEmpty(); slot++) {
            var held = inventory.getItem(slot);
            if (held.isEmpty() || !ItemStack.isSameItemSameComponents(held, displaced)) continue;
            int room = Math.min(held.getMaxStackSize(), inventory.getMaxStackSize()) - held.getCount();
            if (room <= 0) continue;
            int moved = Math.min(room, displaced.getCount());
            held.grow(moved);
            displaced.shrink(moved);
        }
        for (int slot = hotbar; slot < end && !displaced.isEmpty(); slot++) {
            if (inventory.getItem(slot).isEmpty()) { inventory.setItem(slot, displaced); displaced = ItemStack.EMPTY; }
        }
        if (!displaced.isEmpty()) leftovers.add(displaced);
    }

    /** "下界 **x y z**": the round's dimensions by their vanilla names. */
    private static String place(MinecraftServer server, GlobalPos at) {
        var level = server.getLevel(at.dimension());
        var dimension = level == null ? null : RoundWorldBundle.semanticDimension(level);
        String name = Level.NETHER.equals(dimension) ? "下界" : Level.END.equals(dimension) ? "末地"
                : Level.OVERWORLD.equals(dimension) ? "主世界" : "未知维度";
        var p = at.pos();
        return name + " " + Notices.key(p.getX() + " " + p.getY() + " " + p.getZ());
    }
}
