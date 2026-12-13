package dev.rushorrot.monster;

import static dev.rushorrot.notice.ItemText.number;

import dev.rushorrot.core.round.BowArm;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.HuntPressure;
import dev.rushorrot.notice.ItemText;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Owner-only presentation of the sortie bow: its name, its skills and upgrades (docs/plan/骷髅专武.md §5, §8).
 * Authoritative stacks stay vanilla, so drops, chests, observers and settlement never see it; only the owner's inventory
 * packets carry the name, description and glint. Only the sortie's own bows are dressed ({@link MonsterBow#sortieBow}):
 * a picked-up world bow keeps its own name, like a bow a native skeleton picks up. The bow glints once any direction is
 * upgraded, for its owner as for everyone else ({@link MonsterBow#observed}); the reserve arrows' stock is on their own
 * item ({@link MonsterReserveArrow}), not on the bow.
 */
public final class MonsterBowDisplay {
    /** The reserve arrows' usage: their line in the description, and the action bar while the bow is in hand. */
    static final String RESERVE_HOW_TO = "备箭：潜行时单击右键射出，存量见快捷栏第 9 格";
    static final String GATHER_HOW_TO = "采集：射中人类额外获得怪物币";
    /** The description's last line while the bow has no upgrade and the witch sells them. */
    static final String UPGRADE_HINT = "女巫那里能买专武，升级这把弓";
    private static final Map<UUID, Dressing> DRESSINGS = new ConcurrentHashMap<>();
    private MonsterBowDisplay() {}

    /**
     * glint: any direction is upgraded. reserve: the bow has the reserve arrows. lore is the whole description
     * ({@link #lore}), so a change of difficulty or the quarry's stars resends the bow.
     */
    record Look(String name, boolean glint, boolean reserve, List<String> lore) {
        Look { lore = List.copyOf(lore); }
    }
    /** The sortie binding is captured on the server thread so packet rewriting never reads role state. */
    private record Dressing(String sortie, Look look) {
        boolean dresses(ServerPlayer owner, ItemStack stack) {
            return stack.is(Items.BOW) && MonsterItems.owned(owner.getUUID(), sortie, stack);
        }
    }

    /** Null for forms without a bow skill. */
    public static String bowName(MonsterForm form) { return form.bowName; }

    static Look look(MonsterForm form, BowArms arms, boolean reserve, List<String> lore) {
        return new Look(bowName(form), arms.upgraded(), reserve, lore);
    }

    /**
     * The bow's whole description (docs/plan/骷髅专武.md §5, §8): a line for each skill it has, then the upgrades
     * ({@link #armsLines}).
     */
    static List<String> lore(BowArms arms, BowProfile profile, int stars, boolean armsForSale) {
        var lines = new ArrayList<>(skillLines(profile));
        lines.addAll(armsLines(arms, profile, stars, armsForSale));
        return List.copyOf(lines);
    }

    /** The skill lines: the reserve arrows, the held breath and gathering, each the bow has. */
    static List<String> skillLines(BowProfile profile) {
        var lines = new ArrayList<String>();
        if (profile.has(BowSkill.QUIVER)) lines.add(RESERVE_HOW_TO);
        if (profile.has(BowSkill.BREATH)) lines.add("屏息：潜行时蓄力速度 ×" + number(profile.chargeRate(true)));
        if (profile.has(BowSkill.GATHER)) lines.add(GATHER_HOW_TO);
        return List.copyOf(lines);
    }

    /**
     * The description lines about the bow's upgrades (docs/plan/骷髅专武.md §8): where to buy them while it has none,
     * if this round's witch sells them at all; otherwise each direction's level, the shares of their gains in damage and
     * in pace the quarry's current stars let it bring, and the numbers {@code profile} actually shoots with. The longest
     * charge reads as the experience bar counts it, the full draw included ({@link BowProfile#chargeMillis}), beside the
     * damage of an arrow charged that long.
     */
    static List<String> armsLines(BowArms arms, BowProfile profile, int stars, boolean armsForSale) {
        if (!arms.upgraded()) return armsForSale ? List.of(UPGRADE_HINT) : List.of();
        var lines = new ArrayList<String>();
        lines.add("冲锋 **" + arms.assault() + "** 级 · 沉稳 **" + arms.steady() + "** 级 · 重弓 **" + arms.heavy() + "** 级");
        lines.add("本次追 **★" + HuntPressure.tier(stars) + "**：伤害提升 **" + percent(HuntPressure.armsDamageShare(stars))
                + "** · 拉弓和间隔的提升 **" + percent(HuntPressure.armsPaceShare(stars)) + "**");
        lines.add("拉满 **" + number(profile.fullDrawTicks() / 20.0) + "** 秒 · 射后间隔 **" + number(profile.restTicks() / 20.0)
                + "** 秒 · 箭速 **" + number(profile.velocity()) + "** · 散布 **" + number(profile.spread())
                + "** · 伤害 **×" + number(profile.damageMultiplier()) + "**");
        if (arms.heavy() > 1) lines.add("最长蓄力 **" + number(profile.chargeMillis(profile.maxCharge()) / 1000.0)
                + "** 秒 · 蓄满伤害 **×" + number(profile.shot(profile.maxCharge()).damageMultiplier()) + "**");
        return List.copyOf(lines);
    }

    private static String percent(double share) { return Math.round(share * 100) + "%"; }

    /**
     * The owner's copy of {@code bow}: named and described, glinting once upgraded. A bow never upgraded keeps whatever
     * glint it has natively (one born enchanted), as it shows to everyone else. Its durability stays the real one.
     */
    static ItemStack dress(ItemStack bow, Look look) {
        var stack = bow.copy();
        ItemText.lore(ItemText.name(stack, look.name()), look.lore());
        if (look.glint()) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /**
     * Server thread. Dresses the owner's sortie bows as {@code profile} against a quarry of {@code stars} makes them;
     * {@code profile} is null while the body has no native model to build it from, and the bow then says nothing but its
     * name. Resends the owner's bows only when the visible name, glint or description changes.
     */
    static void update(ServerPlayer player, MonsterForm form, BowArms arms, BowProfile profile, int stars, boolean armsForSale) {
        boolean reserve = profile != null && profile.has(BowSkill.QUIVER);
        var lore = profile == null ? List.<String>of() : lore(arms, profile, stars, armsForSale);
        var next = new Dressing(MonsterRoles.binding(player), look(form, arms, reserve, lore));
        var previous = DRESSINGS.put(player.getUUID(), next);
        if (next.equals(previous)) return;
        refresh(player);
    }

    /**
     * Server thread. What the owner's dressed bow says on the action bar while held: how to loose a reserve arrow; a bow
     * without them says nothing.
     */
    public static java.util.Optional<String> heldHint(ServerPlayer owner, ItemStack stack) {
        var dressing = DRESSINGS.get(owner.getUUID());
        if (dressing == null || !dressing.dresses(owner, stack) || !dressing.look().reserve()) return java.util.Optional.empty();
        return java.util.Optional.of(RESERVE_HOW_TO);
    }

    /** Server thread. The owner's client receives the authoritative bows again. */
    static void clear(ServerPlayer player) {
        if (DRESSINGS.remove(player.getUUID()) != null) refresh(player);
    }

    static void clearAll() { DRESSINGS.clear(); }

    /** The overdraw's thresholds, in the order of their rising chimes. */
    enum OverdrawCue {
        /** The arrow knocks back like Punch I. */
        PUNCH_ONE(0.84F),
        /** It disables the shield that blocks it. */
        SHIELD_BREAK(1.0F),
        /** It knocks back like Punch II. */
        PUNCH_TWO(1.19F),
        /** The bow holds no more. */
        FULL(1.5F);

        final float pitch;
        OverdrawCue(float pitch) { this.pitch = pitch; }
    }

    /**
     * A private chime as the overdraw crosses {@code cue} (docs/plan/骷髅专武.md §4.4): the owner aims at the quarry, not
     * at the experience bar.
     */
    static void overdrawCue(ServerPlayer player, OverdrawCue cue) { cue(player, SoundEvents.NOTE_BLOCK_PLING, cue.pitch); }

    private static void cue(ServerPlayer player, net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound, float pitch) {
        player.connection.send(new ClientboundSoundPacket(sound, SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(), 0.8F, pitch, player.getRandom().nextLong()));
    }

    /** Every bow is resent: a dressed bow may have just stopped being the sortie's own. */
    private static void refresh(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) resend(player, inventory, slot);
        resend(player, inventory, Inventory.SLOT_OFFHAND);
        var carried = player.containerMenu.getCarried();
        if (carried.is(Items.BOW)) player.connection.send(new ClientboundSetCursorItemPacket(carried.copy()));
    }

    private static void resend(ServerPlayer player, Inventory inventory, int slot) {
        var stack = inventory.getItem(slot);
        if (stack.is(Items.BOW)) player.connection.send(new ClientboundSetPlayerInventoryPacket(slot, stack.copy()));
    }

    /** Never mutates the shared packet or its stacks. */
    public static Packet<?> rewrite(ServerPlayer owner, Packet<?> packet) {
        var dressing = DRESSINGS.get(owner.getUUID());
        if (dressing == null) return packet;
        var look = dressing.look();
        if (packet instanceof ClientboundBundlePacket bundle) {
            List<Packet<? super ClientGamePacketListener>> rewritten = new ArrayList<>();
            boolean changed = false;
            for (Packet<? super ClientGamePacketListener> child : bundle.subPackets()) {
                Packet<?> replacement = rewrite(owner, child);
                changed |= replacement != child;
                @SuppressWarnings("unchecked") var game = (Packet<? super ClientGamePacketListener>) replacement;
                rewritten.add(game);
            }
            return changed ? new ClientboundBundlePacket(rewritten) : packet;
        }
        if (packet instanceof ClientboundSetPlayerInventoryPacket slot && dressing.dresses(owner, slot.contents()))
            return new ClientboundSetPlayerInventoryPacket(slot.slot(), dress(slot.contents(), look));
        if (packet instanceof ClientboundSetCursorItemPacket cursor && dressing.dresses(owner, cursor.contents()))
            return new ClientboundSetCursorItemPacket(dress(cursor.contents(), look));
        if (packet instanceof ClientboundContainerSetSlotPacket slot && dressing.dresses(owner, slot.getItem())) {
            var menu = menu(owner, slot.getContainerId());
            if (menu != null && ownSlot(owner, menu, slot.getSlot()))
                return new ClientboundContainerSetSlotPacket(slot.getContainerId(), slot.getStateId(), slot.getSlot(), dress(slot.getItem(), look));
        }
        if (packet instanceof ClientboundContainerSetContentPacket content) {
            var menu = menu(owner, content.containerId());
            if (menu == null) return packet;
            boolean changed = false;
            var items = new ArrayList<ItemStack>(content.items().size());
            for (int i = 0; i < content.items().size(); i++) {
                var stack = content.items().get(i);
                boolean own = dressing.dresses(owner, stack) && ownSlot(owner, menu, i);
                items.add(own ? dress(stack, look) : stack);
                changed |= own;
            }
            var carried = content.carriedItem();
            if (dressing.dresses(owner, carried)) { carried = dress(carried, look); changed = true; }
            if (changed) return new ClientboundContainerSetContentPacket(content.containerId(), content.stateId(), items, carried);
        }
        return packet;
    }

    /** Menu slots are only resolvable on the server thread, where vanilla sends container packets. */
    private static AbstractContainerMenu menu(ServerPlayer owner, int containerId) {
        if (!owner.level().getServer().isSameThread()) return null;
        if (containerId == owner.inventoryMenu.containerId) return owner.inventoryMenu;
        return containerId == owner.containerMenu.containerId ? owner.containerMenu : null;
    }

    private static boolean ownSlot(ServerPlayer owner, AbstractContainerMenu menu, int index) {
        return index >= 0 && index < menu.slots.size() && menu.slots.get(index).container == owner.getInventory();
    }
}
