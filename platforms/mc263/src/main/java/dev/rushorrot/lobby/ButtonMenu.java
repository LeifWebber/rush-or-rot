package dev.rushorrot.lobby;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * A vanilla six-row chest of server-owned buttons: a button list, a click callback and a validity check. Every action
 * comes from a server-side slot mapping, never from item metadata; every inventory transfer is sealed. Pages of 45;
 * the bottom row holds the page controls at its left end, only when there is more than one page, and the menu's
 * {@linkplain Spec#footer footer} at its right end. The list is rebuilt every second, and the vanilla close key closes
 * it, so neither needs a button.
 */
public final class ButtonMenu extends ChestMenu implements GuardedMenu {
    public static final int PAGE_SIZE = 45;
    /** The bottom row: previous page, page number, next page, then the footer from the right end. */
    private static final int PREVIOUS = 45, PAGE_NUMBER = 46, NEXT = 47, LAST_SLOT = 53;
    public static final int FOOTER_SIZE = LAST_SLOT - NEXT;
    public static final long BUTTON_COOLDOWN_NANOS = 250_000_000L;

    /**
     * One button; {@code lore} lines appear under the label (a disabled button says why there). {@code head}, when not
     * null, is the profile a {@link Items#PLAYER_HEAD} shows, skin included. {@code glint} gives the icon the enchanted
     * shimmer, to mark the current choice. {@code shiftAction}, when not null, is what a shift-click (sneak click) on it
     * does, with the same value; on any other button a shift-click does nothing, as before. {@code dim} shows the label
     * in grey, for an entry that is still usable but not the one to pick (an older version).
     */
    public record Button(Item item, String label, String action, String value, List<String> lore, ResolvableProfile head,
            boolean glint, String shiftAction, boolean dim) {
        public Button {
            Objects.requireNonNull(item); Objects.requireNonNull(label);
            Objects.requireNonNull(action); Objects.requireNonNull(value);
            lore = List.copyOf(lore);
        }
        public Button(Item item, String label, String action, String value, List<String> lore) { this(item, label, action, value, lore, null, false, null, false); }
        public Button(Item item, String label, String action, String value) { this(item, label, action, value, List.of()); }
        /** A player's head with their skin. */
        public static Button head(ResolvableProfile profile, String label, String action, String value, List<String> lore) {
            return new Button(Items.PLAYER_HEAD, label, action, value, lore, Objects.requireNonNull(profile), false, null, false);
        }
        /** A greyed-out button that does nothing; {@code reason} tells why. */
        public static Button disabled(String label, String reason) {
            return new Button(Items.STAINED_GLASS_PANE.pick(net.minecraft.world.item.DyeColor.GRAY), label, "info", "", List.of(reason));
        }
        /** The same button, shimmering when {@code on}. */
        public Button glowing(boolean on) { return new Button(item, label, action, value, lore, head, on, shiftAction, dim); }
        /** The same button with its label in grey when {@code on}. */
        public Button dimmed(boolean on) { return new Button(item, label, action, value, lore, head, glint, shiftAction, on); }
        /** The same button, doing {@code action} (with the same value) on a shift-click. */
        public Button onShift(String action) {
            return new Button(item, label, this.action, value, lore, head, glint, Objects.requireNonNull(action), dim);
        }
        /** What {@link Spec#act} is handed for a shift-click: this button with its shift action. */
        private Button shifted() { return new Button(item, label, shiftAction, value, lore, head, glint, null, dim); }
    }

    /** An empty slot in a button list, for laying buttons out in rows ({@link #rows}); it is never a button. */
    public static final Button GAP = new Button(Items.AIR, "", "", "");

    /** {@code rows} laid out one under another, each starting a new row of the chest; a row longer than nine wraps. */
    public static List<Button> rows(List<List<Button>> rows) {
        var out = new java.util.ArrayList<Button>();
        for (var row : rows) {
            if (row.isEmpty()) continue;
            while (out.size() % 9 != 0) out.add(GAP);
            out.addAll(row);
        }
        return out;
    }

    /** What a menu shows and does. Called on the server thread only. */
    public interface Spec {
        /** Checked on every click and tick; false closes the menu. */
        boolean valid(ServerPlayer owner);
        List<Button> buttons(ServerPlayer owner);
        void act(ServerPlayer owner, Button button);
        /**
         * Buttons kept at the bottom row's right end on every page, at most {@link #FOOTER_SIZE}, in order; clicks
         * reach {@link #act} like any other button. Most menus have none.
         */
        default List<Button> footer(ServerPlayer owner) { return List.of(); }
        /**
         * A plain click on a stack in the owner's own inventory, below the chest. Nothing moves: the menu only learns
         * which item was clicked (a copy). Returns whether the page used it; most pages do not.
         */
        default boolean pick(ServerPlayer owner, ItemStack item) { return false; }
    }

    /**
     * Repeated clicks on the same button within {@link #BUTTON_COOLDOWN_NANOS} are dropped. Keyed by UUID so closing
     * and reopening, or a replacement entity, cannot bypass it; owned by whoever owns the menus.
     */
    public static final class Throttle {
        private final Map<UUID, Map<String, Long>> clickTimes = new HashMap<>();

        boolean accept(UUID player, String key) {
            long now = System.nanoTime();
            var times = clickTimes.computeIfAbsent(player, ignored -> new HashMap<>());
            Long previous = times.get(key);
            if (previous != null && now - previous < BUTTON_COOLDOWN_NANOS) return false;
            times.entrySet().removeIf(entry -> now - entry.getValue() >= BUTTON_COOLDOWN_NANOS);
            times.put(key, now);
            return true;
        }

        /** Releases expired entries. */
        public void expire() {
            long now = System.nanoTime();
            clickTimes.values().removeIf(times -> {
                times.values().removeIf(when -> now - when >= BUTTON_COOLDOWN_NANOS);
                return times.isEmpty();
            });
        }
    }

    /** Opens a menu for {@code player} if {@code spec} is valid for it right now. */
    public static boolean open(ServerPlayer player, Component title, Throttle throttle, Spec spec) {
        var server = player.level().getServer();
        if (!server.isSameThread()) throw new IllegalStateException("Button menus require the server thread");
        if (server.getPlayerList().getPlayer(player.getUUID()) != player || !spec.valid(player)) return false;
        return player.openMenu(new SimpleMenuProvider((id, inventory, actor) ->
                actor == player ? new ButtonMenu(id, player, throttle, spec) : null, title)).isPresent();
    }

    /** Every button menu is sealed the same way; network adapters let only these through for locked players. */
    public static boolean isMenu(ServerPlayer player) { return player.containerMenu instanceof ButtonMenu; }

    private final ServerPlayer owner;
    private final net.minecraft.server.network.ServerGamePacketListenerImpl connection;
    private final UUID playerId;
    private final MinecraftServer server;
    private final Throttle throttle;
    private final Spec spec;
    private final Map<Integer, Button> actions = new HashMap<>();
    private int page;
    private int pageCount;
    private int refreshTicks;

    private ButtonMenu(int id, ServerPlayer owner, Throttle throttle, Spec spec) {
        super(MenuType.GENERIC_9x6, id, owner.getInventory(), new SimpleContainer(54), 6);
        this.owner = owner;
        this.connection = owner.connection;
        this.playerId = owner.getUUID();
        this.server = owner.level().getServer();
        this.throttle = throttle;
        this.spec = spec;
        rebuild();
    }

    @Override protected Slot addSlot(Slot slot) {
        return super.addSlot(new Slot(slot.container, slot.getContainerSlot(), slot.x, slot.y) {
            @Override public boolean mayPlace(ItemStack item) { return false; }
            @Override public boolean mayPickup(Player actor) { return false; }
        });
    }

    @Override public boolean stillValid(Player actor) {
        return actor == owner && playerId.equals(actor.getUUID()) && owner.containerMenu == this
                && owner.connection == connection && server.getPlayerList().getPlayer(playerId) == owner && spec.valid(owner);
    }

    @Override public void clicked(int slot, int button, ContainerInput input, Player actor) {
        if (!stillValid(actor)) {
            if (owner.containerMenu == this) owner.closeContainer();
            return;
        }
        // A shift-click (QUICK_MOVE) only reaches a button that has a shift action; navigation ignores it.
        boolean shift = input == ContainerInput.QUICK_MOVE;
        if (input == ContainerInput.PICKUP && button >= 0 && button <= 1 && slot >= 54 && slot < slots.size()) {
            // The owner's own inventory: the page may take the clicked item as a choice; the stack stays where it is.
            var stack = slots.get(slot).getItem();
            if (!stack.isEmpty() && throttle.accept(playerId, "ui:pick") && spec.pick(owner, stack.copy())
                    && owner.containerMenu == this && stillValid(owner)) rebuild();
            if (owner.containerMenu == this) sendAllDataToRemote();
            return;
        }
        if (input != ContainerInput.PICKUP && !shift || button < 0 || button > 1 || slot < 0 || slot >= 54) {
            sendAllDataToRemote();
            return;
        }
        Button selected = actions.get(slot);
        if (shift && (selected == null || selected.shiftAction() == null)) {
            sendAllDataToRemote();
            return;
        }
        if (selected != null) {
            var chosen = shift ? selected.shifted() : selected;
            // A state/permission change can remove a displayed action before the next periodic rebuild.
            if (!List.copyOf(spec.buttons(owner)).contains(selected) && !List.copyOf(spec.footer(owner)).contains(selected)) {
                rebuild();
            } else if (throttle.accept(playerId, chosen.action() + "\0" + chosen.value())) {
                spec.act(owner, chosen);
                if (owner.containerMenu == this && stillValid(owner)) rebuild();
            }
        } else if (slot == PREVIOUS && page > 0 && throttle.accept(playerId, "ui:previous")) {
            page--;
            rebuild();
        } else if (slot == NEXT && page + 1 < pageCount && throttle.accept(playerId, "ui:next")) {
            page++;
            rebuild();
        }
        if (owner.containerMenu == this) sendAllDataToRemote();
    }

    @Override public ItemStack quickMoveStack(Player actor, int slot) { return ItemStack.EMPTY; }
    @Override public boolean canDragTo(Slot slot) { return false; }
    @Override public boolean canTakeItemForPickAll(ItemStack item, Slot slot) { return false; }
    @Override public boolean clickMenuButton(Player actor, int button) { return false; }

    @Override public void broadcastChanges() {
        if (!stillValid(owner)) {
            if (owner.containerMenu == this) owner.closeContainer();
            return;
        }
        if (++refreshTicks >= 20) {
            refreshTicks = 0;
            rebuild();
        }
        super.broadcastChanges();
    }

    /** Rebuilds the buttons now rather than at the next second's refresh. */
    public void refresh() {
        if (owner.containerMenu == this && stillValid(owner)) {
            rebuild();
            sendAllDataToRemote();
        }
    }

    private void rebuild() {
        List<Button> buttons = List.copyOf(spec.buttons(owner));
        List<Button> footer = List.copyOf(spec.footer(owner));
        if (footer.size() > FOOTER_SIZE) throw new IllegalStateException("A footer holds at most " + FOOTER_SIZE + " buttons");
        pageCount = Math.max(1, (buttons.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        page = Math.min(page, pageCount - 1);
        actions.clear();
        getContainer().clearContent();
        int start = page * PAGE_SIZE;
        for (int index = start; index < Math.min(start + PAGE_SIZE, buttons.size()); index++) {
            place(index - start, buttons.get(index));
        }
        if (pageCount > 1) getContainer().setItem(PAGE_NUMBER, icon(Items.PAPER, "第 " + (page + 1) + " / " + pageCount + " 页", List.of()));
        if (page > 0) getContainer().setItem(PREVIOUS, icon(Items.ARROW, "上一页", List.of()));
        if (page + 1 < pageCount) getContainer().setItem(NEXT, icon(Items.ARROW, "下一页", List.of()));
        for (int index = 0; index < footer.size(); index++) place(LAST_SLOT + 1 - footer.size() + index, footer.get(index));
    }

    private void place(int slot, Button button) {
        if (button.equals(GAP)) return;
        actions.put(slot, button);
        var icon = icon(button.item(), button.label(), button.lore());
        if (button.dim()) icon.set(DataComponents.CUSTOM_NAME, Component.literal(button.label()).withStyle(ChatFormatting.GRAY));
        if (button.head() != null) icon.set(DataComponents.PROFILE, button.head());
        if (button.glint()) icon.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        getContainer().setItem(slot, icon);
    }

    private static ItemStack icon(Item item, String label, List<String> lore) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(label));
        if (!lore.isEmpty()) stack.set(DataComponents.LORE, new ItemLore(lore.stream()
                .map(line -> (Component) Component.literal(line).withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .toList()));
        return stack;
    }
}
