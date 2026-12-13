package dev.rushorrot.monster;

import dev.rushorrot.core.round.ArrowReserve;
import dev.rushorrot.core.round.Sortie;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.UseCooldown;

/**
 * The reserve arrows' own item (备箭, docs/plan/骷髅专武.md §5.1): one real, bound arrow pinned to the hotbar's last
 * slot of a skeleton whose sortie bow has them, telling the stock the vanilla way. Its count is the stock and it glints
 * while there is one; an empty stock is one arrow without the glint, as a stack of none is no item at all. The next
 * arrow's progress is the vanilla cooldown overlay over it: the item carries a {@code use_cooldown} component of its own
 * group, so the cooldown put on that group shows on this item alone ({@code ItemCooldowns.getCooldownGroup}).
 *
 * <p>It is an arrow, so the owner's client draws the bow at once with it; the server's bow never shoots it
 * ({@link MonsterBow#selectedArrow}). Where it goes and how it is kept there is {@link MonsterRoles}'s inventory
 * business; this class builds it and keeps its overlay.
 */
public final class MonsterReserveArrow {
    /** Purpose of the reserve arrow ({@link MonsterItems}). */
    public static final String PURPOSE = "reserve_arrow";
    /** The hotbar's last slot, where the reserve arrow always is. */
    public static final int SLOT = 8;
    /** The reserve arrow's own cooldown group: its overlay is the next arrow's progress, never anything else's. */
    static final Identifier COOLDOWN_GROUP = Identifier.fromNamespaceAndPath("rush_or_rot", "reserve_arrow");
    /** Milliseconds a server tick takes. */
    private static final long TICK_MILLIS = 50;

    /**
     * The overlay last put on {@code owner}'s client: when the next arrow is due, in epoch milliseconds, or -1 for none.
     * The body is part of it, since a rejoined player is a new body whose client knows no cooldown.
     */
    private record Mask(ServerPlayer owner, long dueAt) {}
    private static final Map<UUID, Mask> MASKS = new HashMap<>();

    private MonsterReserveArrow() {}

    /** Whether {@code stack} is {@code owner}'s reserve arrow. */
    public static boolean is(ServerPlayer owner, ItemStack stack) {
        return stack.is(Items.ARROW) && MonsterItems.matches(owner, stack, PURPOSE);
    }

    /** The reserve arrow showing {@code reserve} as it is at {@code now}. */
    static ItemStack stack(ServerPlayer owner, Sortie.Reserve reserve, long now) {
        int arrows = reserve.at(now).arrows();
        var stack = new ItemStack(Items.ARROW, Math.clamp(arrows, 1, 64));
        ItemText.lore(ItemText.name(stack, "备箭"), lore(reserve.cap(), reserve.intervalMillis()));
        if (arrows > 0) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        // Never applied: an arrow is never used as an item (Item.use passes), so only its group matters.
        stack.set(DataComponents.USE_COOLDOWN, new UseCooldown(reserve.intervalMillis() / 1000F, Optional.of(COOLDOWN_GROUP)));
        return MonsterItems.bind(owner, stack, PURPOSE);
    }

    /** The reserve arrow's description: how to loose one, and the stock's cap and pace against the quarry now. */
    static java.util.List<String> lore(int cap, long intervalMillis) {
        return java.util.List.of("潜行时单击右键射出一支，满蓄力", "按住右键仍是正常拉弓，拉满松手不消耗",
                "最多 " + Notices.key(cap) + " 支 · 每 " + Notices.key(ItemText.number(intervalMillis / 1000.0)) + " 秒补一支",
                "数量是存量 · 发光表示有箭 · 遮罩褪尽补上一支");
    }

    /**
     * Server thread. Puts the next arrow's progress on {@code owner}'s client as the reserve arrow's cooldown overlay, as
     * it stands at {@code now}: only when an arrow starts coming, the due moment moves (its quarry changed stars) or the
     * body is a new one (the player rejoined), never every tick; a full stock takes the overlay off.
     */
    static void mask(ServerPlayer owner, Sortie.Reserve reserve, long now) {
        var reading = reserve.at(now);
        long dueAt = reading.recharging() ? now + reading.nextInMillis() : -1;
        var last = MASKS.get(owner.getUUID());
        boolean shown = last != null && last.owner() == owner;
        if (shown && (dueAt < 0 ? last.dueAt() < 0 : last.dueAt() >= 0 && Math.abs(last.dueAt() - dueAt) <= TICK_MILLIS)) return;
        MASKS.put(owner.getUUID(), new Mask(owner, dueAt));
        var cooldowns = owner.getCooldowns();
        // The vanilla server sends the client every cooldown it starts or ends (ServerItemCooldowns).
        if (dueAt >= 0) cooldowns.addCooldown(COOLDOWN_GROUP, ticks(reading));
        else if (shown && last.dueAt() >= 0) cooldowns.removeCooldown(COOLDOWN_GROUP);
    }

    /** The overlay's length: the ticks left until the next arrow, at least one. */
    private static int ticks(ArrowReserve.Reading reading) {
        return (int) Math.max(1, (reading.nextInMillis() + TICK_MILLIS - 1) / TICK_MILLIS);
    }

    /** Server thread. The body no longer carries the reserve arrow: its overlay comes off. */
    static void leave(ServerPlayer owner) {
        var last = MASKS.remove(owner.getUUID());
        if (last != null && last.owner() == owner && last.dueAt() >= 0) owner.getCooldowns().removeCooldown(COOLDOWN_GROUP);
    }

    static void clearAll() { MASKS.clear(); }
}
