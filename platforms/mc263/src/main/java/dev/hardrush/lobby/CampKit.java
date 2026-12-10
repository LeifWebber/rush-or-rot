package dev.hardrush.lobby;

import dev.hardrush.core.round.MonsterCoins;
import dev.hardrush.core.round.MonsterRole;
import dev.hardrush.core.round.Participant;
import dev.hardrush.core.round.ShopOffer;
import dev.hardrush.core.round.Trophy;
import dev.hardrush.monster.MonsterVaultGear;
import dev.hardrush.notice.ItemText;
import dev.hardrush.notice.Notices;
import dev.hardrush.revival.TrophyHead;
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
 * A camp monster's coins, paid orders, unopened keys, vault gear and victims' heads, projected from the committed
 * wallet and trophies. None of these stacks is a real possession: they converge to the snapshot every tick, and
 * purchases, vault openings and deployments read the wallet rather than the inventory.
 */
public final class CampKit {
    private static final String KEY = "hardrush_camp_kit";
    private static final String COIN = "hardrush_monster_coin";
    private static final String USAGE = "hardrush_camp_kit_usage";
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
    /** Players whose newly put-on vault piece is being committed as the worn one; their arrangement stays meanwhile. */
    private static final Set<UUID> WEARING = new HashSet<>();
    /** What the projection last wore on each body: only a different piece in that slot is the player's own choice. */
    private static final Map<ServerPlayer, Map<EquipmentSlot, String>> PROJECTED_WORN = new WeakHashMap<>();
    /**
     * Bodies whose own inventory is open: from their first click in it until the client closes it. A worn vault piece
     * taken off meanwhile leaves its slot empty for the piece put on next, instead of going straight back on.
     */
    private static final Set<ServerPlayer> ARRANGING = Collections.newSetFromMap(new WeakHashMap<>());

    private CampKit() {}

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, access); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    static void hold(ServerPlayer player, boolean held) {
        if (held) HELD.add(player.getUUID()); else HELD.remove(player.getUUID());
    }

    /** Identical components on every coin stack, so one trade cost predicate matches them all. */
    public static ItemStack coin(int count) {
        var stack = new ItemStack(Items.EMERALD, count);
        var data = new CompoundTag(); data.putBoolean(COIN, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.CUSTOM_NAME, coinName());
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public static Component coinName() {
        return Component.literal("怪物币").withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GREEN));
    }

    /**
     * {@code count} bags of {@link MonsterCoins#COINS_PER_BAG} coins each: a stackable emerald drawn as the native green
     * bundle, so it stacks to 64 and has none of a bundle's own behaviour. No trade cost matches it, so the witch is
     * always paid in loose coins.
     */
    public static ItemStack coinBag(int count) {
        var stack = new ItemStack(Items.EMERALD, count);
        var data = new CompoundTag(); data.putString(KEY, COIN_BAG); data.putString(USAGE, COIN_USAGE);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("一袋怪物币").withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GREEN)));
        stack.set(DataComponents.ITEM_MODEL, Items.DYED_BUNDLE.green().components().get(DataComponents.ITEM_MODEL));
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public static boolean isCoin(ItemStack stack) {
        return stack.is(Items.EMERALD) && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(COIN);
    }

    public static boolean isCoinBag(ItemStack stack) { return stack.is(Items.EMERALD) && COIN_BAG.equals(tag(stack)); }

    /** How many coins a loose or bagged coin stack is worth; nothing for any other stack. */
    public static int coinValue(ItemStack stack) {
        return isCoin(stack) ? stack.getCount() : isCoinBag(stack) ? stack.getCount() * MonsterCoins.COINS_PER_BAG : 0;
    }

    public static boolean is(ItemStack stack) {
        return !stack.isEmpty() && (isCoin(stack)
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
        return is(held) && ("order:" + key.id()).equals(tag(held));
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
        var lines = new ArrayList<Component>(ItemText.lines(java.util.stream.Stream.concat(java.util.stream.Stream.of(usage), details.stream()).toList()));
        stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().forEach(lines::add);
        stack.set(DataComponents.LORE, new ItemLore(lines));
        return stack;
    }

    /** What a coin, a bag of them, a paid order, a piece of vault gear or a head is for, on the action bar while held. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        if (isCoin(stack)) return Optional.of(COIN_USAGE);
        if (!is(stack)) return Optional.empty();
        var usage = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getStringOr(USAGE, "");
        return usage.isEmpty() ? Optional.empty() : Optional.of(usage);
    }

    public static void tick(MinecraftServer server) {
        var access = INSTANCES.get(server);
        if (access == null) return;
        var r = access.committed().orElse(null);
        for (var player : server.getPlayerList().getPlayers()) {
            // Isolated camp bodies may skip native menu validation; the witch's menu is enforced here.
            if (player.containerMenu instanceof MonsterShop.ShopMenu shop) { if (!shop.stillValid(player)) player.closeContainer(); continue; }
            if (HELD.contains(player.getUUID())) continue;
            var p = r == null ? null : r.participants().get(player.getUUID());
            boolean shown = p != null && access.eligible(player);
            if (!shown) ARRANGING.remove(player);
            var wants = shown ? desired(player, r.rules(), p) : List.<Want>of();
            if (!shown || !wear(access, player, r, p, wants)) converge(player, wants, shown ? trophies(player, p) : List.of());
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
                && dev.hardrush.player.NativeArmorSwap.swap(player, hand)) return;
        dev.hardrush.player.NativeArmorSwap.refuse(player, hand);
    }

    /**
     * Native equipping (a right click, a drag or a shift click onto the armour slot) of another piece the role can
     * wear there makes that piece the worn one in the wallet, instead of the projection taking it off again. True while
     * a choice waits to commit: converging then would undo it.
     */
    private static boolean wear(CampAccess access, ServerPlayer player, dev.hardrush.core.round.RoundSnapshot r, Participant p,
                                List<Want> wants) {
        if (WEARING.contains(player.getUUID())) return true;
        var projected = PROJECTED_WORN.get(player);
        if (projected == null) return false;
        for (var want : wants) {
            if (want.fits == null || want.slot == want.fits || !want.key.equals(tag(player.getItemBySlot(want.fits)))) continue;
            // A newer vault piece replaces the one the projection itself put on; that one is no choice.
            if (want.key.equals(projected.get(want.fits))) continue;
            if (access.busy(p.id()) || access.session().mutationPending()) return true;
            WEARING.add(player.getUUID());
            int serial = Integer.parseInt(want.key.substring(GEAR.length()));
            access.session().requestGearWorn(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), serial, reply -> {
                WEARING.remove(player.getUUID());
                // Another write got in first: the piece stays on and the next tick asks again.
                if (!reply.success() && reply.refusal() == dev.hardrush.core.round.Refusal.BUSY) return;
                if (!reply.success()) Notices.hint(player, dev.hardrush.notice.Replies.text(reply, "没能换上这件装备"));
                refresh(player);
            });
            return true;
        }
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
     * A click the server handled. The native client says nothing when its own inventory opens, so the first click in it
     * stands for that; the menu it acted on decides.
     */
    public static void clicked(ServerPlayer player) {
        if (player.containerMenu == player.inventoryMenu) ARRANGING.add(player);
    }

    /**
     * The client closes the inventory it has been arranging: natively, so the cursor's stack goes back into the
     * backpack. The camp's lock otherwise ignores the close of a sealed body.
     */
    public static boolean closesArranged(ServerPlayer player) {
        return ARRANGING.contains(player) && player.containerMenu == player.inventoryMenu;
    }

    /** The client closed whatever it had open; a worn slot still empty is filled again on the next tick. */
    public static void closed(ServerPlayer player) { ARRANGING.remove(player); }

    /** Immediately re-project after a purchase or vault opening, even with the shop menu open. */
    public static void refresh(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        if (access == null) return;
        var r = access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p != null && access.eligible(player)) converge(player, desired(player, r.rules(), p), trophies(player, p));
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
    private static List<Want> desired(ServerPlayer player, dev.hardrush.core.config.RulesConfig rules, Participant p) {
        var wants = new ArrayList<Want>();
        if (!MonsterCoins.enabled(rules)) return wants;
        var wallet = p.wallet();
        int available = Math.max(0, wallet.coins() - CampTransfers.pending(player));
        int bags = MonsterCoins.bags(available), loose = available - bags * MonsterCoins.COINS_PER_BAG;
        String total = "共 " + Notices.key(available) + " 枚", gift = "丢出可送给其他怪物 · 落地 5 分钟无人拾取即作废";
        if (loose > 0) wants.add(new Want("coin", ItemText.lore(coin(loose), COIN_USAGE, total, gift, "本轮结束时清空")));
        if (bags > 0) wants.add(new Want(COIN_BAG, ItemText.lore(coinBag(bags), COIN_USAGE,
                "每袋 " + Notices.key(MonsterCoins.COINS_PER_BAG) + " 枚 · " + total, "付款时自动从散币里扣", gift, "本轮结束时清空")));
        for (var entry : wallet.order().entrySet()) {
            var offer = entry.getKey();
            var stack = MonsterShop.goods(offer, rules, p.monsterRole());
            stack.setCount(Math.min(stack.getMaxStackSize(), stack.getCount() * entry.getValue()));
            String key = "order:" + offer.id();
            if (offer.revival()) {
                wants.add(new Want(key, tagged(stack, key, offer.landing() ? "落地时生效"
                        : offer == dev.hardrush.core.round.ShopOffer.SHIELD ? "复生时放进副手" : "复生时放进背包",
                        List.of("已购 ×" + Notices.key(entry.getValue()) + " · 复生后可用"))));
                continue;
            }
            wants.add(new Want(key, offer.key() ? tagged(stack, key, "手持右键庭院的宝库，开出一件装备", List.of())
                    : tagged(stack, key, sellable(offer.roles(), p.monsterRole()) ? "下次出击时自动带上"
                            : "以 " + Notices.key(roles(offer.roles())) + " 出击时才会带上",
                            List.of("已购 ×" + Notices.key(entry.getValue()) + " · 出击结束时用剩的作废，返回营地则随身暂存"))));
        }
        // Each slot shows the newest wearable piece on the body, the one last put on; the rest wait in the backpack.
        for (var piece : MonsterVaultGear.arrange(player.level().registryAccess(), wallet.gear(), p.monsterRole())) {
            var fits = piece.usable() && piece.armor() ? piece.slot() : null;
            String key = GEAR + piece.source().serial();
            String verb = piece.armor() ? "穿上" : "带上";
            wants.add(new Want(key, tagged(piece.stack(), key, piece.usable() ? "下次出击时" + verb + "，只用一次"
                    : "以 " + Notices.key(roles(piece.source().roles())) + " 出击时才会" + verb, List.of()), piece.worn() ? fits : null, fits));
        }
        return wants;
    }

    private static String roles(Set<MonsterRole> roles) {
        var names = new ArrayList<String>();
        for (var role : MonsterRole.values()) if (roles.contains(role)) names.add(switch (role) {
            case ZOMBIE -> "僵尸"; case SKELETON -> "骷髅"; case CREEPER -> "苦力怕";
        });
        return String.join("或", names);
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
        var coinTemplates = new HashMap<String, ItemStack>();
        for (var want : wants) if (want.key.equals("coin") || want.key.equals(COIN_BAG)) coinTemplates.put(want.key, want.stack);
        boolean extra = false;
        for (int i = 0; i < inventory.getContainerSize(); i++) extra |= count(present, inventory.getItem(i), coinTemplates);
        for (int i = 0; i < craft.getContainerSize(); i++) extra |= count(present, craft.getItem(i), coinTemplates);
        extra |= count(present, player.containerMenu.getCarried(), coinTemplates);
        var expected = new HashMap<String, Integer>();
        boolean matches = !extra, rewore = false;
        for (var want : wants) {
            expected.put(want.key, want.stack.getCount());
            if (want.slot == null) continue;
            var on = player.getItemBySlot(want.slot);
            // A winner's honour elytra stands in for the worn chest piece, which then waits in the backpack.
            if (want.key.equals(tag(on)) || CampHonours.isElytra(on)) continue;
            // Taken off in the open inventory: the slot waits for whichever piece goes on next (see wear).
            if (on.isEmpty() && ARRANGING.contains(player)) continue;
            if (on.isEmpty() && rewear(player, want)) { rewore = true; continue; }
            matches = false;
        }
        if (rewore) Notices.hint(player, "营地里这一格总会穿着一件宝库装备 · 把另一件放上去即可更换");
        var worn = new EnumMap<EquipmentSlot, String>(EquipmentSlot.class);
        for (var want : wants) if (want.slot != null) worn.put(want.slot, want.key);
        PROJECTED_WORN.put(player, worn);
        if (matches && expected.equals(present)) {
            if (rewore) player.inventoryMenu.broadcastChanges();
            return;
        }
        // Slots the player took off in the open inventory stay empty; the ones the rebuild empties itself are filled.
        var takenOff = EnumSet.noneOf(EquipmentSlot.class);
        if (ARRANGING.contains(player)) for (var want : wants) {
            if (want.slot != null && player.getItemBySlot(want.slot).isEmpty()) takenOff.add(want.slot);
        }
        for (int i = 0; i < inventory.getContainerSize(); i++) if (isKit(inventory.getItem(i))) inventory.setItem(i, ItemStack.EMPTY);
        for (int i = 0; i < craft.getContainerSize(); i++) if (isKit(craft.getItem(i))) craft.setItem(i, ItemStack.EMPTY);
        if (isKit(player.containerMenu.getCarried())) player.containerMenu.setCarried(ItemStack.EMPTY);
        for (var want : wants) {
            if (want.slot != null && player.getItemBySlot(want.slot).isEmpty() && !takenOff.contains(want.slot)) {
                player.setItemSlot(want.slot, want.stack.copy()); continue;
            }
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
     * Puts the worn piece left in the backpack back into its empty slot, moving nothing else; false if it is not there
     * as one whole stack, which then takes a rebuild.
     */
    private static boolean rewear(ServerPlayer player, Want want) {
        var items = player.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            var stack = items.get(i);
            if (!isKit(stack) || !want.key.equals(tag(stack)) || stack.getCount() != want.stack.getCount()) continue;
            items.set(i, ItemStack.EMPTY);
            player.setItemSlot(want.slot, stack);
            return true;
        }
        return false;
    }

    /** Returns true for a projected stack that no longer belongs to the current projection format. */
    private static boolean count(Map<String, Integer> present, ItemStack stack, Map<String, ItemStack> coinTemplates) {
        if (!isKit(stack)) return false;
        String key = isCoin(stack) ? "coin" : tag(stack);
        if (key.isEmpty()) return true;
        present.merge(key, stack.getCount(), Integer::sum);
        // Every coin stack names the true balance, which a transfer may change while one of the counts stays the same.
        boolean coins = isCoin(stack) || isCoinBag(stack);
        return coins && !ItemStack.isSameItemSameComponents(stack, coinTemplates.getOrDefault(key, ItemStack.EMPTY));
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
