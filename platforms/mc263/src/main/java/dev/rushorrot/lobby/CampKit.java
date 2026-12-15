package dev.rushorrot.lobby;

import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.Trophy;
import dev.rushorrot.monster.MonsterVaultGear;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.revival.TrophyHead;
import java.util.*;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

/**
 * A camp monster's coins, emeralds, paid orders, unopened keys, vault gear and victims' heads, projected from the
 * committed wallet and trophies. None of these stacks is a real possession: they converge to the snapshot every tick, and
 * purchases, vault openings and deployments read the wallet rather than the inventory.
 */
public final class CampKit {
    private static final String KEY = "ror_camp_kit";
    private static final String COIN = "ror_monster_coin";
    /** Marks the camp's emeralds apart from any native emerald: the only mark the wandering trader's price checks. */
    private static final String EMERALD = "ror_camp_emerald";
    /** The projection key of the emeralds, every stack of them. */
    private static final String EMERALDS = "emerald";
    /** Native stacks of emeralds shown at most; the description tells the whole balance. */
    static final int MAX_EMERALD_STACKS = 8;
    /** Emerald stacks shown even in a crowded backpack: enough to pay any one trade. */
    private static final int MIN_EMERALD_STACKS = 2;
    private static final String EMERALD_USAGE = "在营地右键流浪商人，换复生补给";
    private static final String USAGE = "ror_camp_kit_usage";
    /** The pieces a goods stack that shows fewer items than it stands for carries in itself ({@link LockerStacks#mark}). */
    private static final String PIECES = "ror_camp_kit_pieces";
    /** Key prefix of a paid order's projection, followed by its offer's id: the same in the backpack and the locker. */
    private static final String ORDER = "order:";
    /** Key prefix of a vault piece's projection, followed by its wallet serial. */
    private static final String GEAR = "gear:";
    /** Key prefix of a head: followed by its id in a projection, by its transfer token on the ground. */
    private static final String TROPHY = "trophy:";
    /**
     * Backpack slots the heads never take: the revival totem and the history books come in on their own, and must
     * find room in a backpack the heads would otherwise fill.
     */
    static final int RESERVED_SLOTS = 2;
    private static final String COIN_USAGE = "在庭院右键女巫，购买出击增强";
    /** The projection key of the coin bags, whose loose rest is the {@code "coin"} key. */
    private static final String COIN_BAG = "coin_bag";
    private static final Map<MinecraftServer, CampAccess> INSTANCES = new IdentityHashMap<>();
    /** Players watching a vault animation; their new gear appears when it flies into the backpack. */
    private static final Set<UUID> HELD = new HashSet<>();
    /** Players whose vault piece just put on or taken off is being committed; their arrangement stays meanwhile. */
    private static final Set<UUID> WEARING = new HashSet<>();
    /**
     * What the projection last wore on each body in the camp: only a different piece in that slot, or none, is the
     * player's own choice. Forgotten whenever the body leaves the camp's projection.
     */
    private static final Map<ServerPlayer, Map<EquipmentSlot, String>> PROJECTED_WORN = new WeakHashMap<>();

    private CampKit() {}

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, access); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    static void hold(ServerPlayer player, boolean held) {
        if (held) HELD.add(player.getUUID()); else HELD.remove(player.getUUID());
    }

    /** Identical components on every coin stack, so one trade cost predicate matches them all. */
    public static ItemStack coin(int count) {
        var stack = new ItemStack(Items.AMETHYST_SHARD, count);
        var data = new CompoundTag(); data.putBoolean(COIN, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.CUSTOM_NAME, coinName());
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /**
     * {@code count} camp emeralds: a native emerald under its own name, set apart only by its mark, so one trade cost
     * predicate matches every stack of them and nothing from outside the camp.
     */
    public static ItemStack emerald(int count) {
        var stack = new ItemStack(Items.EMERALD, count);
        var data = new CompoundTag(); data.putBoolean(EMERALD, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        return stack;
    }

    /** A camp emerald; a native emerald without the camp's mark is none. */
    public static boolean isEmerald(ItemStack stack) {
        return stack.is(Items.EMERALD) && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(EMERALD);
    }

    public static Component coinName() {
        return Component.literal("怪物币").withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.LIGHT_PURPLE));
    }

    /**
     * {@code count} bags of {@link MonsterCoins#COINS_PER_BAG} coins each: a stackable amethyst shard drawn as the native purple
     * bundle, so it stacks to 64 and has none of a bundle's own behaviour. No trade cost matches it, so the witch is
     * always paid in loose coins.
     */
    public static ItemStack coinBag(int count) {
        var stack = new ItemStack(Items.AMETHYST_SHARD, count);
        var data = new CompoundTag(); data.putString(KEY, COIN_BAG); data.putString(USAGE, COIN_USAGE);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("一袋怪物币").withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.LIGHT_PURPLE)));
        stack.set(DataComponents.ITEM_MODEL, Items.DYED_BUNDLE.purple().components().get(DataComponents.ITEM_MODEL));
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public static boolean isCoin(ItemStack stack) {
        return stack.is(Items.AMETHYST_SHARD) && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(COIN);
    }

    public static boolean isCoinBag(ItemStack stack) { return stack.is(Items.AMETHYST_SHARD) && COIN_BAG.equals(tag(stack)); }

    /** How many coins a loose or bagged coin stack is worth; nothing for any other stack. */
    public static int coinValue(ItemStack stack) {
        return isCoin(stack) ? stack.getCount() : isCoinBag(stack) ? stack.getCount() * MonsterCoins.COINS_PER_BAG : 0;
    }

    public static boolean is(ItemStack stack) {
        return !stack.isEmpty() && (isCoin(stack) || isEmerald(stack)
                || stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(KEY));
    }

    /** A head of the camp, projected or on the ground. */
    static boolean isTrophy(ItemStack stack) { return stack.is(Items.PLAYER_HEAD) && tag(stack).startsWith(TROPHY); }

    /** The id a projected head claims to stand for; only the committed trophies say whether its holder has that head. */
    static Optional<UUID> trophyId(ItemStack stack) {
        if (!isTrophy(stack)) return Optional.empty();
        try { return Optional.of(UUID.fromString(tag(stack).substring(TROPHY.length()))); }
        catch (IllegalArgumentException unreadable) { return Optional.empty(); }
    }

    static CompoundTag trophyData(UUID id) {
        var data = new CompoundTag();
        data.putString(KEY, TROPHY + id);
        return data;
    }

    private static ItemStack trophy(ServerPlayer player, Trophy trophy) {
        var data = trophyData(trophy.id());
        data.putString(USAGE, TrophyHead.CAMP_USAGE);
        return TrophyHead.camp(trophy, player.registryAccess(), data);
    }

    /** The projected key a player must hold to open a vault of this tier. */
    public static boolean holdsKey(ServerPlayer player, ShopOffer key) {
        var held = player.getMainHandItem();
        return is(held) && goodsKey(key).equals(tag(held));
    }

    private static String tag(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getStringOr(KEY, "");
    }

    private static boolean sellable(Set<MonsterRole> roles, MonsterRole role) { return role != null && roles.contains(role); }

    /**
     * The projection's usage leads the description, ahead of what the witch's goods say; the same line is kept in the
     * tag so the held-item hint reads exactly what the description says.
     */
    private static ItemStack tagged(ItemStack stack, String key, String usage, List<String> details) {
        var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        data.putString(KEY, key);
        data.putString(USAGE, usage);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        // An empty usage leaves no blank first line.
        var lines = new ArrayList<Component>(ItemText.lines(java.util.stream.Stream.concat(
                usage.isEmpty() ? java.util.stream.Stream.<String>empty() : java.util.stream.Stream.of(usage), details.stream()).toList()));
        stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().forEach(lines::add);
        stack.set(DataComponents.LORE, new ItemLore(lines));
        return stack;
    }

    /** What a coin, a bag of them, an emerald, a paid order, a piece of vault gear or a head is for, on the action bar while held. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        if (isCoin(stack)) return Optional.of(COIN_USAGE);
        if (isEmerald(stack)) return Optional.of(EMERALD_USAGE);
        if (!is(stack)) return Optional.empty();
        var usage = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getStringOr(USAGE, "");
        return usage.isEmpty() ? Optional.empty() : Optional.of(usage);
    }

    public static void tick(MinecraftServer server) {
        var access = INSTANCES.get(server);
        if (access == null) return;
        var r = access.committed().orElse(null);
        for (var player : server.getPlayerList().getPlayers()) {
            // Isolated camp bodies may skip native menu validation; the merchants' menus and the locker are enforced here.
            if (CampTrades.isOpen(player)) { if (!player.containerMenu.stillValid(player)) player.closeContainer(); continue; }
            if (player.containerMenu instanceof MonsterLocker.Menu locker && !locker.stillValid(player)) player.closeContainer();
            if (HELD.contains(player.getUUID())) continue;
            var p = r == null ? null : r.participants().get(player.getUUID());
            boolean shown = p != null && access.eligible(player);
            if (!shown) { PROJECTED_WORN.remove(player); MonsterLocker.forget(player); }
            // A piece moved between the locker and the body waits for its record: converging would move it back.
            if (shown && MonsterLocker.holds(player, r, p)) continue;
            var wants = shown ? desired(player, r.rules(), p) : List.<Want>of();
            if (!shown || !wear(access, player, r, p, wants)) {
                converge(player, wants, shown ? trophies(player, p) : List.of());
                if (shown) MonsterLocker.converge(player, r.rules(), p);
            }
        }
    }

    /**
     * The server refused a sealed or protected body's item use. A camp monster's vault piece still goes on natively, in
     * place of the one worn, and the choice is recorded on the next tick like any other way of putting it on; any other
     * armour swap the client predicted is undone.
     */
    public static void refusedUse(ServerPlayer player, net.minecraft.world.InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        var access = INSTANCES.get(player.level().getServer());
        if (access != null && is(stack) && tag(stack).startsWith(GEAR) && access.eligible(player)
                && dev.rushorrot.player.NativeArmorSwap.swap(player, hand)) return;
        dev.rushorrot.player.NativeArmorSwap.refuse(player, hand);
    }

    /**
     * Native equipping (a right click, a drag or a shift click onto the armour slot) of another piece the role can
     * wear there makes that piece the worn one in the wallet, instead of the projection taking it off again; taking the
     * worn piece off into the backpack or onto the cursor leaves that slot bare. True while a choice waits to commit:
     * converging then would undo it.
     */
    private static boolean wear(CampAccess access, ServerPlayer player, dev.rushorrot.core.round.RoundSnapshot r, Participant p,
                                List<Want> wants) {
        if (WEARING.contains(player.getUUID())) return true;
        var projected = PROJECTED_WORN.get(player);
        if (projected == null) return false;
        for (var want : wants) {
            if (want.fits == null) continue;
            var on = player.getItemBySlot(want.fits);
            // A newer vault piece replaces the one the projection itself put on; that one is no choice.
            boolean putOn = want.slot == null && want.key.equals(tag(on)) && !want.key.equals(projected.get(want.fits));
            boolean takenOff = want.slot != null && takenOff(player, want, projected);
            if (!putOn && !takenOff) continue;
            if (access.busy(p.id()) || access.session().mutationPending()) return true;
            WEARING.add(player.getUUID());
            int serial = Integer.parseInt(want.key.substring(GEAR.length()));
            access.session().requestGearMove(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), serial,
                    putOn ? dev.rushorrot.core.round.MonsterWallet.GearMove.WEAR : dev.rushorrot.core.round.MonsterWallet.GearMove.UNWEAR, reply -> {
                WEARING.remove(player.getUUID());
                // Another write got in first: the arrangement stays and the next tick asks again.
                if (!reply.success() && reply.refusal() == dev.rushorrot.core.round.Refusal.BUSY) return;
                if (!reply.success()) Notices.hint(player, dev.rushorrot.notice.Replies.text(reply, putOn ? "没能换上这件装备" : "没能脱下这件装备"));
                refresh(player);
            });
            return true;
        }
        return false;
    }

    /**
     * The worn piece the projection put on is gone from its slot and the player holds it elsewhere: taken off. The
     * winners' honour elytra takes the chest slot on its own and keeps the worn chest piece in the backpack, so a bare
     * chest there is only the elytra on its way back.
     */
    private static boolean takenOff(ServerPlayer player, Want want, Map<EquipmentSlot, String> projected) {
        if (!player.getItemBySlot(want.slot).isEmpty() || !want.key.equals(projected.get(want.slot))) return false;
        if (want.slot == EquipmentSlot.CHEST && CampHonours.wearsElytra(player)) return false;
        if (want.key.equals(tag(player.containerMenu.getCarried()))) return true;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) if (want.key.equals(tag(inventory.getItem(i)))) return true;
        return false;
    }

    /**
     * Whether the piece in {@code slot} is a vault piece the player has put on there and the wallet has not recorded as
     * worn yet. The winners' honour elytra waits for the record before it takes the chest slot back (CampHonours).
     */
    static boolean choosing(ServerPlayer player, EquipmentSlot slot) {
        var key = tag(player.getItemBySlot(slot));
        if (!key.startsWith(GEAR)) return false;
        var projected = PROJECTED_WORN.get(player);
        return WEARING.contains(player.getUUID()) || projected == null || !key.equals(projected.get(slot));
    }

    /**
     * A camp monster arranges its own inventory despite the camp's inventory lock: the armour, backpack, hotbar and
     * off-hand slots, so it can put on the vault piece it wants the way it would anywhere else. Everything there is
     * projected or tracked on its own and converges back to the record, so no arrangement keeps anything it should not.
     * Never the crafting grid, whose recipes (repairs among them) would turn projections into real items, and never a
     * throw: that is {@link CampTransfers}' to judge.
     */
    public static boolean arranges(ServerPlayer player, ServerboundContainerClickPacket packet) {
        var access = INSTANCES.get(player.level().getServer());
        var menu = player.inventoryMenu;
        if (access == null || player.containerMenu != menu || packet.containerId() != menu.containerId
                || HELD.contains(player.getUUID()) || !access.eligible(player)) return false;
        var input = packet.containerInput();
        if (input == ContainerInput.THROW || input == ContainerInput.CLONE) return false;
        int slot = packet.slotNum();
        // A drag starts and ends with control packets outside any slot; each slot it covers comes on its own.
        if (input == ContainerInput.QUICK_CRAFT && slot < 0) return true;
        return slot >= InventoryMenu.ARMOR_SLOT_START && slot <= InventoryMenu.SHIELD_SLOT;
    }

    /**
     * A camp monster closes the inventory it may arrange natively, so a stack still on the cursor goes back into the
     * backpack; the camp's lock otherwise ignores the close of a sealed body.
     */
    public static boolean closesInventory(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        return access != null && player.containerMenu == player.inventoryMenu && access.eligible(player);
    }

    /**
     * Immediately re-project after a purchase or vault opening, even with the shop menu open; a piece still on its way
     * between the locker and the body is left where the player put it.
     */
    public static void refresh(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        if (access == null) return;
        var r = access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p != null && access.eligible(player) && !MonsterLocker.pending(player, p)) resync(player, r, p);
    }

    /** Re-projects both the body and an open locker, whatever the player moved: a refused locker move is undone. */
    static void resync(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        if (access == null) return;
        var r = access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p != null && access.eligible(player)) resync(player, r, p);
    }

    private static void resync(ServerPlayer player, dev.rushorrot.core.round.RoundSnapshot r, Participant p) {
        converge(player, desired(player, r.rules(), p), trophies(player, p));
        MonsterLocker.converge(player, r.rules(), p);
    }

    /** A projected vault piece, in the backpack, on the body or in the locker. */
    public static boolean isGear(ItemStack stack) { return is(stack) && tag(stack).startsWith(GEAR); }

    /** The projection key of a vault piece ({@link #isGear}), the same wherever it is shown; empty for anything else. */
    static String gearKey(ItemStack stack) { return isGear(stack) ? tag(stack) : ""; }

    static String gearKey(int serial) { return GEAR + serial; }

    /**
     * The 36 backpack and hotbar slots a piece of gear could still take: empty ones, and those of heads, which give way
     * to the kit ({@link #convergeKit}).
     */
    static int backpackRoom(ServerPlayer player) {
        int room = 0;
        for (var stack : player.getInventory().getNonEquipmentItems()) if (stack.isEmpty() || isTrophy(stack)) room++;
        return room;
    }

    /**
     * The locker's side of the projection: each stored piece by its key, newest first, then each kind of stored goods
     * in one stack, all described exactly as they are in the backpack.
     */
    static Map<String, ItemStack> stored(ServerPlayer player, dev.rushorrot.core.config.RulesConfig rules, Participant p) {
        var stored = new LinkedHashMap<String, ItemStack>();
        for (var want : gear(player, p, true)) stored.put(want.key, want.stack);
        for (var entry : p.wallet().stored().entrySet()) {
            stored.put(goodsKey(entry.getKey()), goods(entry.getKey(), entry.getValue(), rules, p.monsterRole()));
        }
        return stored;
    }

    /** The projection key of a kind of goods, the same in the backpack and the locker. */
    static String goodsKey(ShopOffer offer) { return ORDER + offer.id(); }

    /** The goods the locker takes ({@link ShopOffer#storable}) a projected stack shows; empty for anything else. */
    static Optional<ShopOffer> lockerGoods(ItemStack stack) {
        if (!is(stack)) return Optional.empty();
        String key = tag(stack);
        if (!key.startsWith(ORDER)) return Optional.empty();
        try {
            var offer = ShopOffer.fromId(key.substring(ORDER.length()));
            return offer.storable() ? Optional.of(offer) : Optional.empty();
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    /** The projection key of what the locker takes ({@link #lockerTakes}), the same wherever it is shown; empty for anything else. */
    static String lockerKey(ItemStack stack) { return lockerTakes(stack) ? tag(stack) : ""; }

    /** What the locker's slots take: projected vault pieces, sortie goods and keys. */
    static boolean lockerTakes(ItemStack stack) { return isGear(stack) || lockerGoods(stack).isPresent(); }

    /** How {@code offer} shows as native items for {@code role}, the same wherever it is. */
    static LockerStacks stacks(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role) {
        var stack = MonsterShop.goods(offer, rules, role);
        return new LockerStacks(stack.getCount(), stack.getMaxStackSize());
    }

    /**
     * How many pieces of {@code offer} ({@link #lockerGoods} of {@code stack}) the stack stands for, as shown for
     * {@code role}: what its count tells, or what a stack showing fewer items carries in itself; or why it is no whole
     * number of pieces (part of a bundle, part of a whole stack).
     */
    static LockerStacks.Counted pieces(ItemStack stack, ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role) {
        int marked = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getIntOr(PIECES, 0);
        return stacks(offer, rules, role).count(stack.getCount(), marked);
    }

    /**
     * {@code count} of the sortie goods or keys {@code offer}, as the backpack and the locker both show them: the text
     * never depends on where they are, so stacks of one kind merge natively wherever the player puts them. A stack that
     * shows fewer items than it stands for ({@link LockerStacks#whole}) tells how many in its description, and carries
     * them in itself ({@link #pieces}).
     */
    static ItemStack goods(ShopOffer offer, int count, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role) {
        var stack = MonsterShop.goods(offer, rules, role);
        var shown = new LockerStacks(stack.getCount(), stack.getMaxStackSize());
        stack.setCount(shown.items(count));
        if (shown.mark(count) > 0) {
            var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            data.putInt(PIECES, shown.mark(count));
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        }
        String key = goodsKey(offer);
        if (offer.key()) {
            return tagged(stack, key, sellable(offer.roles(), role) ? "手持右键庭院的宝库，开出一件装备"
                    : "以 " + Notices.key(roles(offer.roles())) + " 出击时才能开宝库", List.of());
        }
        String held = shown.whole(count) ? "已购 ×" + Notices.key(count) + " · " : "";
        return tagged(stack, key, sellable(offer.roles(), role) ? "下次出击时自动带上"
                        : "以 " + Notices.key(roles(offer.roles())) + " 出击时才会带上",
                List.of(held + "出击结束时用剩的作废，返回营地则随身暂存", "不想带的可以存进寄存柜"));
    }

    /**
     * @param slot where the projection wears the stack, or null for the backpack
     * @param fits the armour slot the current role may wear this vault piece in, or null
     */
    private record Want(String key, ItemStack stack, EquipmentSlot slot, EquipmentSlot fits) {
        Want(String key, ItemStack stack) { this(key, stack, null, null); }
    }

    /** The heads shown, in every round, with or without monster coins; one being thrown has already left the backpack. */
    private static List<Trophy> trophies(ServerPlayer player, Participant p) {
        var thrown = CampTransfers.pendingTrophies(player);
        return p.trophies().held().stream().filter(trophy -> !thrown.contains(trophy.id())).toList();
    }

    /** The coins and everything bought with them; nothing in a round without them. */
    private static List<Want> desired(ServerPlayer player, dev.rushorrot.core.config.RulesConfig rules, Participant p) {
        var wants = new ArrayList<Want>();
        var wallet = p.wallet();
        int available = Math.max(0, wallet.coins() - CampTransfers.pending(player));
        int bags = MonsterCoins.bags(available), loose = available - bags * MonsterCoins.COINS_PER_BAG;
        String total = "共 " + Notices.key(available) + " 枚", gift = "丢出可送给其他怪物 · 落地 5 分钟无人拾取即作废";
        if (loose > 0) wants.add(new Want("coin", ItemText.lore(coin(loose), COIN_USAGE, total, gift, "本轮结束时清空")));
        if (bags > 0) wants.add(new Want(COIN_BAG, ItemText.lore(coinBag(bags), COIN_USAGE,
                "每袋 " + Notices.key(MonsterCoins.COINS_PER_BAG) + " 枚 · " + total, "付款时自动从散币里扣", gift, "本轮结束时清空")));
        // What waits in the locker is shown there instead ({@link #stored}).
        for (var entry : wallet.order().entrySet()) {
            var offer = entry.getKey();
            String key = ORDER + offer.id();
            if (offer.revival()) {
                var stack = MonsterShop.goods(offer, rules, p.monsterRole(), p.deeds());
                stack.setCount(Math.min(stack.getMaxStackSize(), stack.getCount() * entry.getValue()));
                // Only a landing supply says how it is delivered; the others no longer do.
                wants.add(new Want(key, tagged(stack, key, offer.landing() ? "落地时生效" : "",
                        List.of("已购 ×" + Notices.key(entry.getValue()) + " · 复生后可用"))));
                continue;
            }
            wants.add(new Want(key, goods(offer, entry.getValue(), rules, p.monsterRole())));
        }
        // Each slot shows the piece the monster put on, if any; the rest wait in the backpack, the stored ones in the locker.
        wants.addAll(gear(player, p, false));
        // Right after the coins, so a crowded backpack still shows enough to pay the trader.
        int coinStacks = (loose > 0 ? 1 : 0) + (bags > 0 ? 1 : 0);
        if (wallet.emeralds() > 0) wants.add(coinStacks, new Want(EMERALDS, emeralds(wallet.emeralds(), wants)));
        return wants;
    }

    /**
     * The emeralds as native stacks of 64, at most {@link #MAX_EMERALD_STACKS} of them and fewer where the rest of the
     * kit leaves no room, but never fewer than {@link #MIN_EMERALD_STACKS}; every stack tells the whole balance.
     */
    private static ItemStack emeralds(int balance, List<Want> others) {
        int stack = Items.EMERALD.getDefaultMaxStackSize();
        int taken = RESERVED_SLOTS;
        for (var want : others) if (want.slot == null) taken += (want.stack.getCount() + want.stack.getMaxStackSize() - 1) / want.stack.getMaxStackSize();
        int room = Math.max(MIN_EMERALD_STACKS, Math.min(MAX_EMERALD_STACKS, Inventory.INVENTORY_SIZE - taken));
        int shown = (int) Math.min(balance, (long) room * stack);
        return ItemText.lore(emerald(shown), EMERALD_USAGE, "共 " + Notices.key(balance) + " 颗",
                "不能丢弃或转赠 · 复生时清空 · 带不进挑战世界");
    }

    /** The vault pieces of the camp, the stored ones or the rest. */
    private static List<Want> gear(ServerPlayer player, Participant p, boolean stored) {
        var wants = new ArrayList<Want>();
        for (var piece : MonsterVaultGear.arrange(player.level().registryAccess(), p.wallet().gear(), p.monsterRole())) {
            if (piece.source().stored() != stored) continue;
            var fits = piece.usable() && piece.armor() ? piece.slot() : null;
            String key = GEAR + piece.source().serial();
            // The text never depends on where the piece is: the projection keeps a stack by its key and count alone.
            String usage = !piece.usable() ? "以 " + Notices.key(roles(piece.source().roles())) + " 出击时才会带上"
                    : !piece.armor() ? "下次出击时带上，只用一次" : "营地里穿上，下次出击就穿着它";
            var details = new ArrayList<String>();
            if (fits != null) details.add("脱下就不穿，也会带进背包 · 只用一次");
            details.add("不想带的可以存进寄存柜");
            wants.add(new Want(key, tagged(piece.stack(), key, usage, details), piece.worn() ? fits : null, fits));
        }
        return wants;
    }

    private static String roles(Set<MonsterRole> roles) {
        return dev.rushorrot.monster.MonsterForm.labels(roles::contains, "或");
    }

    private static void converge(ServerPlayer player, List<Want> wants, List<Trophy> trophies) {
        convergeKit(player, wants);
        convergeTrophies(player, trophies);
    }

    /**
     * Rebuilds only when the projected keys, counts or worn slots differ; personal sorting survives. Heads are no part
     * of it, except that they give way where the rebuilt kit finds no room.
     */
    private static void convergeKit(ServerPlayer player, List<Want> wants) {
        var inventory = player.getInventory();
        var craft = player.inventoryMenu.getCraftSlots();
        var present = new HashMap<String, Integer>();
        var templates = new HashMap<String, ItemStack>();
        for (var want : wants) if (described(want.key)) templates.put(want.key, want.stack);
        boolean extra = false;
        for (int i = 0; i < inventory.getContainerSize(); i++) extra |= count(present, inventory.getItem(i), templates);
        for (int i = 0; i < craft.getContainerSize(); i++) extra |= count(present, craft.getItem(i), templates);
        extra |= count(present, player.containerMenu.getCarried(), templates);
        var expected = new HashMap<String, Integer>();
        boolean matches = !extra;
        for (var want : wants) {
            expected.put(want.key, want.stack.getCount());
            // A winner's honour elytra stands in for the worn chest piece, which then waits in the backpack.
            if (want.slot != null && !want.key.equals(tag(player.getItemBySlot(want.slot)))
                    && !CampHonours.isElytra(player.getItemBySlot(want.slot))) matches = false;
        }
        var worn = new EnumMap<EquipmentSlot, String>(EquipmentSlot.class);
        for (var want : wants) if (want.slot != null) worn.put(want.slot, want.key);
        PROJECTED_WORN.put(player, worn);
        if (matches && expected.equals(present)) return;
        for (int i = 0; i < inventory.getContainerSize(); i++) if (isKit(inventory.getItem(i))) inventory.setItem(i, ItemStack.EMPTY);
        for (int i = 0; i < craft.getContainerSize(); i++) if (isKit(craft.getItem(i))) craft.setItem(i, ItemStack.EMPTY);
        if (isKit(player.containerMenu.getCarried())) player.containerMenu.setCarried(ItemStack.EMPTY);
        for (var want : wants) {
            if (want.slot != null && player.getItemBySlot(want.slot).isEmpty()) { player.setItemSlot(want.slot, want.stack.copy()); continue; }
            var stack = want.stack.copy();
            while (!stack.isEmpty()) {
                var part = stack.split(Math.min(stack.getCount(), stack.getMaxStackSize()));
                inventory.add(part);
                while (!part.isEmpty() && evictTrophy(inventory)) inventory.add(part);
                if (!part.isEmpty()) break;
            }
        }
        player.inventoryMenu.broadcastChanges();
    }

    /**
     * Whether a projection's description tells something its count does not, so a stack of the right count may still be
     * out of date: every coin or emerald stack names the whole balance, a bottle shown once tells how many it stands
     * for, and goods brought from the locker or a key described for another role must read as the record does now.
     */
    private static boolean described(String key) {
        return key.equals("coin") || key.equals(COIN_BAG) || key.equals(EMERALDS) || key.startsWith(ORDER);
    }

    /** Returns true for a projected stack that no longer belongs to the current projection format. */
    private static boolean count(Map<String, Integer> present, ItemStack stack, Map<String, ItemStack> templates) {
        if (!isKit(stack)) return false;
        String key = isCoin(stack) ? "coin" : isEmerald(stack) ? EMERALDS : tag(stack);
        if (key.isEmpty()) return true;
        present.merge(key, stack.getCount(), Integer::sum);
        return described(key) && !ItemStack.isSameItemSameComponents(stack, templates.getOrDefault(key, ItemStack.EMPTY));
    }

    private static boolean isKit(ItemStack stack) { return is(stack) && !isTrophy(stack); }

    /**
     * Heads come and go one by one, each in whatever slot it has, so they move nothing else. As many are shown as fit
     * beside {@link #RESERVED_SLOTS} free slots: one is taken back only when fewer are left free, and one is added only
     * when more are, so a full backpack stays as it is from tick to tick and a freed slot is filled again. The rest are
     * only in the record; a revival brings them all.
     */
    private static void convergeTrophies(ServerPlayer player, List<Trophy> trophies) {
        var inventory = player.getInventory();
        var craft = player.inventoryMenu.getCraftSlots();
        int backpack = inventory.getNonEquipmentItems().size();
        var missing = new LinkedHashMap<UUID, Trophy>();
        for (var trophy : trophies) missing.put(trophy.id(), trophy);
        boolean changed = false;
        // A head of no record, a second copy of one or a worn one is no projection.
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            boolean carries = i < backpack || i == Inventory.SLOT_OFFHAND;
            if (isTrophy(stack) && !(carries && claim(missing, stack))) { inventory.setItem(i, ItemStack.EMPTY); changed = true; }
        }
        for (int i = 0; i < craft.getContainerSize(); i++) {
            if (isTrophy(craft.getItem(i)) && !claim(missing, craft.getItem(i))) { craft.setItem(i, ItemStack.EMPTY); changed = true; }
        }
        var carried = player.containerMenu.getCarried();
        if (isTrophy(carried) && !claim(missing, carried)) { player.containerMenu.setCarried(ItemStack.EMPTY); changed = true; }
        int free = (int) inventory.getNonEquipmentItems().stream().filter(ItemStack::isEmpty).count();
        for (; free < RESERVED_SLOTS && evictTrophy(inventory); free++) changed = true;
        // The slot a stack on the cursor came from is only free until it is put down.
        if (player.containerMenu.getCarried().isEmpty()) for (var trophy : missing.values()) {
            if (free <= RESERVED_SLOTS) break;
            inventory.setItem(inventory.getFreeSlot(), trophy(player, trophy));
            free--; changed = true;
        }
        if (changed) player.inventoryMenu.broadcastChanges();
    }

    /** Whether {@code stack} is the projection of a head not seen yet; it is seen from here on. */
    private static boolean claim(Map<UUID, Trophy> missing, ItemStack stack) {
        return stack.getCount() == 1 && trophyId(stack).map(missing::remove).isPresent();
    }

    /** Takes the last head out of the backpack; false without one. */
    private static boolean evictTrophy(Inventory inventory) {
        for (int i = inventory.getNonEquipmentItems().size() - 1; i >= 0; i--) {
            if (isTrophy(inventory.getItem(i))) { inventory.setItem(i, ItemStack.EMPTY); return true; }
        }
        return false;
    }
}
