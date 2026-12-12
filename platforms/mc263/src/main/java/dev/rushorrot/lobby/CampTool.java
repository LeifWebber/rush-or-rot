package dev.rushorrot.lobby;

import dev.rushorrot.notice.ItemText;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * A camp entrance carried in the hotbar instead of typed: right-clicking it opens a menu, and it is never placed. It is
 * never a real possession either: the body that may carry it holds exactly one, every other body loses it on the next
 * tick, and a body entering a round is stripped of it first ({@link #stripAll}).
 *
 * <p>Every tool is listed in {@link #ALL}; the tick, the click mixin, the held-item hints and the round entry go
 * through that list, so a new tool is one more constant there.
 */
public final class CampTool {
    /** Every camp tool, each in its own hotbar slot. */
    public static final List<CampTool> ALL = List.of(
            dev.rushorrot.lobby.workshop.WorkshopTable.TABLE,
            dev.rushorrot.admin.AdminConsole.CONSOLE);

    private final String key;
    private final Item item;
    private final String name;
    private final List<String> lore;
    private final int slot;
    private final Predicate<ServerPlayer> wanted;
    private final Consumer<ServerPlayer> open;

    /**
     * @param lore the description; its first line is the usage, also shown on the action bar while held
     * @param slot the hotbar slot it is put in when free; else the first free slot
     * @param wanted who carries it, on top of being alive in camp with a verified lobby body
     * @param open what a right-click does; only called while {@code wanted} still holds
     */
    public CampTool(String key, Item item, String name, List<String> lore, int slot,
            Predicate<ServerPlayer> wanted, Consumer<ServerPlayer> open) {
        this.key = key; this.item = item; this.name = name; this.lore = List.copyOf(lore); this.slot = slot;
        this.wanted = wanted; this.open = open;
    }

    public ItemStack stack() {
        var stack = new ItemStack(item);
        var data = new CompoundTag(); data.putBoolean(key, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        ItemText.name(stack, name);
        ItemText.lore(stack, lore);
        return stack;
    }

    public boolean is(ItemStack stack) {
        return stack.is(item) && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(key);
    }

    public int slot() { return slot; }

    public String usage() { return lore.getFirst(); }

    private boolean wanted(ServerPlayer player) {
        return player.isAlive() && dev.rushorrot.player.PlayerProfiles.verifiedLobbyBody(player) && wanted.test(player);
    }

    /** Exactly one for every body that may carry it, none for any other. */
    private void tick(ServerPlayer player) {
        boolean wanted = wanted(player);
        var inventory = player.getInventory();
        int held = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) if (is(inventory.getItem(i))) held += inventory.getItem(i).getCount();
        if (is(player.containerMenu.getCarried())) held += 2; // Never leave one on the cursor.
        var menu = player.containerMenu;
        // Whatever an open chest holds is never the tool's place.
        if (menu != player.inventoryMenu && !(menu instanceof ButtonMenu))
            for (var s : menu.slots) if (s.container != inventory && is(s.getItem())) { s.set(ItemStack.EMPTY); held += 2; }
        if (held == (wanted ? 1 : 0)) return;
        strip(player);
        if (wanted) {
            if (inventory.getItem(slot).isEmpty()) inventory.setItem(slot, stack());
            else inventory.add(stack());
        }
        player.inventoryMenu.broadcastChanges();
    }

    private void strip(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) if (is(inventory.getItem(i))) inventory.setItem(i, ItemStack.EMPTY);
        if (is(player.containerMenu.getCarried())) player.containerMenu.setCarried(ItemStack.EMPTY);
    }

    private void open(ServerPlayer player) {
        player.inventoryMenu.sendAllDataToRemote();
        // A stale copy (the tick has not taken it back yet) does nothing.
        if (wanted(player)) open.accept(player);
    }

    // ---- Every tool -------------------------------------------------------------------------------------------------

    /** Server thread, every tick. */
    public static void tick(MinecraftServer server) {
        for (var player : server.getPlayerList().getPlayers()) for (var tool : ALL) tool.tick(player);
    }

    /** Takes every tool off the body; a body leaving camp for a round calls this before it goes. */
    public static void stripAll(ServerPlayer player) {
        for (var tool : ALL) tool.strip(player);
    }

    public static boolean any(ItemStack stack) {
        for (var tool : ALL) if (tool.is(stack)) return true;
        return false;
    }

    /** Whether {@code slot} is kept free for a tool, so other camp items look elsewhere first. */
    public static boolean reserves(int slot) {
        for (var tool : ALL) if (tool.slot == slot) return true;
        return false;
    }

    /** A tool's usage, on the action bar while held; also the first line of its description. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        for (var tool : ALL) if (tool.is(stack)) return Optional.of(tool.usage());
        return Optional.empty();
    }

    // ---- Network entry points (server thread) -------------------------------------------------------------------

    /** A right-click in the air with a tool. Consumed whenever a tool is in that hand. */
    public static boolean useItem(ServerPlayer player, InteractionHand hand) {
        for (var tool : ALL) if (tool.is(player.getItemInHand(hand))) { tool.open(player); return true; }
        return false;
    }

    /** A right-click on a block: a tool in the main hand owns the click, and nothing is placed. */
    public static boolean useItemOn(ServerPlayer player, ServerboundUseItemOnPacket packet) {
        var main = player.getMainHandItem();
        var tool = ALL.stream().filter(t -> t.is(main)).findFirst()
                .or(() -> ALL.stream().filter(t -> t.is(player.getItemInHand(packet.hand()))).findFirst()).orElse(null);
        if (tool == null) return false;
        var hit = packet.hitResult();
        player.connection.ackBlockChangesUpTo(packet.sequence());
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), hit.getBlockPos()));
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), hit.getBlockPos().relative(hit.getDirection())));
        if (tool.is(main) && packet.hand() != InteractionHand.MAIN_HAND) return true;
        tool.open(player);
        return true;
    }
}
