package dev.hardrush.lobby;

import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringUtil;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

/**
 * A vanilla anvil used as a one-line text box: the input slot holds a server-owned name tag carrying the current
 * text, the client's rename field edits it, and taking the result submits the new text. Nothing costs experience and
 * no item ever leaves or enters the menu. The result is empty while the text is blank or unchanged, which is also
 * what the vanilla client predicts, so there is nothing to submit then; closing the anvil cancels.
 */
public final class AnvilPrompt extends AnvilMenu implements GuardedMenu {
    /** What a prompt is for. Called on the server thread only. */
    public interface Spec {
        /** Checked on every click and tick; false closes the prompt. */
        boolean valid(ServerPlayer owner);
        /** The new text: stripped, not blank, different from the initial text. The prompt closes afterwards unless this opened another menu. */
        void submit(ServerPlayer owner, String text);
    }

    /** Opens a prompt for {@code player} if {@code spec} is valid for it right now. */
    public static boolean open(ServerPlayer player, Component title, String initial, String confirmHint, Spec spec) {
        var server = player.level().getServer();
        if (!server.isSameThread()) throw new IllegalStateException("Anvil prompts require the server thread");
        if (server.getPlayerList().getPlayer(player.getUUID()) != player || !spec.valid(player)) return false;
        return player.openMenu(new SimpleMenuProvider((id, inventory, actor) ->
                actor == player ? new AnvilPrompt(id, player, initial, confirmHint, spec) : null, title)).isPresent();
    }

    private final ServerPlayer owner;
    private final net.minecraft.server.network.ServerGamePacketListenerImpl connection;
    private final UUID playerId;
    private final MinecraftServer server;
    private final Spec spec;
    private final String initial;
    private final String confirmHint;
    private String text;
    private boolean submitted;

    private AnvilPrompt(int id, ServerPlayer owner, String initial, String confirmHint, Spec spec) {
        super(id, owner.getInventory(), ContainerLevelAccess.NULL);
        this.owner = owner;
        this.connection = owner.connection;
        this.playerId = owner.getUUID();
        this.server = owner.level().getServer();
        this.spec = spec;
        this.initial = initial;
        this.confirmHint = confirmHint;
        this.text = initial;
        inputSlots.setItem(INPUT_SLOT, tag(initial, List.of()));
    }

    /** The text taking the result would submit; null while there is nothing to submit. */
    private String proposed() {
        var stripped = text.strip();
        return stripped.isEmpty() || stripped.equals(initial) ? null : stripped;
    }

    /** Vanilla's rename packet lands here; the same filtering and length limit as a real anvil. */
    @Override public boolean setItemName(String name) {
        var filtered = StringUtil.filterText(name);
        if (filtered.length() > MAX_NAME_LENGTH) return false;
        text = filtered;
        createResult();
        // The client predicts an experience cost and its own result; the full resend replaces both with ours.
        sendAllDataToRemote();
        return true;
    }

    /** Never vanilla's: the cost stays 0 and the result is just the proposed text. */
    @Override public void createResult() {
        var name = proposed();
        resultSlots.setItem(0, name == null ? ItemStack.EMPTY : tag(name, List.of(confirmHint)));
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
        var name = proposed();
        if (slot == RESULT_SLOT && (input == ContainerInput.PICKUP || input == ContainerInput.QUICK_MOVE) && name != null && !submitted) {
            submitted = true;
            spec.submit(owner, name);
            if (owner.containerMenu == this) owner.closeContainer();
            return;
        }
        sendAllDataToRemote();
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
        super.broadcastChanges();
    }

    /** The name tags are the server's: nothing is handed back when the anvil closes. */
    @Override public void removed(Player actor) {
        inputSlots.clearContent();
        resultSlots.clearContent();
        super.removed(actor);
    }

    private static ItemStack tag(String name, List<String> lore) {
        var stack = new ItemStack(Items.NAME_TAG);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        if (!lore.isEmpty()) stack.set(DataComponents.LORE, new ItemLore(lore.stream()
                .map(line -> (Component) Component.literal(line).withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .toList()));
        return stack;
    }
}
