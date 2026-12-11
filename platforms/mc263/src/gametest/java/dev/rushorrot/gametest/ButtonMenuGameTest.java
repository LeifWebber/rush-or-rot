package dev.rushorrot.gametest;

import dev.rushorrot.lobby.ButtonMenu;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Headless native chest menus and server-owned button dispatch; no graphical client is launched. */
public final class ButtonMenuGameTest {
    @GameTest
    public void nativeMenuSealsEveryInventoryTransferAndDispatchesOnlyItsServerSlot(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var access = new FixtureAccess();
        try {
            player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 17));
            test.assertTrue(access.open(player), "An admitted native player opens the vanilla chest menu");
            var menu = player.containerMenu;
            test.assertTrue(ButtonMenu.isMenu(player), "Network adapters can recognize this sealed menu");
            test.assertValueEqual(menu.slots.size(), 90, "Six rows plus the player's normal inventory slots");
            test.assertFalse(menu.getSlot(0).mayPickup(player), "Native slot extraction is independently sealed");
            test.assertFalse(menu.getSlot(81).mayPlace(new ItemStack(Items.EMERALD)), "Player inventory slots are read only inside the menu");
            for (ContainerInput input : ContainerInput.values()) {
                if (input != ContainerInput.PICKUP) menu.clicked(0, 0, input, player);
            }
            menu.clicked(0, 2, ContainerInput.PICKUP, player);
            menu.clicked(81, 0, ContainerInput.PICKUP, player);
            menu.clicked(-999, 0, ContainerInput.PICKUP, player);
            test.assertTrue(menu.quickMoveStack(player, 0).isEmpty(), "Quick move cannot extract any icon");
            test.assertValueEqual(access.actions.size(), 0, "Drag, shift, number, clone, throw and player slots invoke no action");
            test.assertValueEqual(player.getInventory().getItem(0).getCount(), 17, "All rejected transfers preserve existing inventory");
            test.assertTrue(menu.getCarried().isEmpty(), "No rejected transfer puts a menu item on the cursor");
            menu.clicked(0, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions, List.of("read:target"), "Primary pickup invokes the server's mapped action");
            test.assertTrue(menu.getCarried().isEmpty() && menu.getSlot(0).getItem().is(Items.EMERALD),
                    "Successful action keeps its icon in the GUI and off the cursor");
            menu.clicked(0, 1, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions.size(), 1, "Immediate repeated clicks on the same button are throttled");
            player.closeContainer();
            access.open(player);
            player.containerMenu.clicked(0, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions.size(), 1, "Closing and reopening cannot bypass the button throttle");
            for (int slot = 45; slot < 54; slot++)
                test.assertTrue(player.containerMenu.getSlot(slot).getItem().isEmpty(), "A single page without a footer leaves the bottom row empty");
            player.containerMenu.clicked(51, 0, ContainerInput.PICKUP, player);
            test.assertTrue(ButtonMenu.isMenu(player), "An empty bottom-row slot is no control");
            test.assertValueEqual(access.actions.size(), 1, "An empty bottom-row slot is never an application action");
        } finally {
            player.closeContainer();
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest
    public void rightClickAndPaginationUseFreshIndependentIconsAndAuthoritativeActions(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var access = new FixtureAccess();
        access.buttons.clear();
        for (int index = 0; index < 48; index++) access.buttons.add(button("Target " + index, "target-" + index));
        access.footer.add(button("Footer A", "footer-a"));
        access.footer.add(button("Footer B", "footer-b"));
        try {
            access.open(player);
            var menu = player.containerMenu;
            ItemStack firstIcon = menu.getSlot(0).getItem();
            test.assertValueEqual(menu.getSlot(46).getItem().getHoverName().getString(), "第 1 / 2 页", "More than one page shows the page number");
            test.assertValueEqual(menu.getSlot(52).getItem().getHoverName().getString(), "Footer A", "The footer ends at the bottom row's right end");
            test.assertValueEqual(menu.getSlot(53).getItem().getHoverName().getString(), "Footer B", "The footer keeps its order");
            menu.clicked(47, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(menu.getSlot(0).getItem().getHoverName().getString(), "Target 45", "Next page reaches target 46");
            test.assertValueEqual(menu.getSlot(53).getItem().getHoverName().getString(), "Footer B", "The footer stays on every page");
            menu.clicked(53, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions, List.of("read:footer-b"), "A footer button dispatches like any other");
            access.actions.clear();
            test.assertTrue(firstIcon != menu.getSlot(0).getItem(), "Pages never share mutable icon stacks");
            menu.clicked(0, 1, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions, List.of("read:target-45"), "Secondary pickup has server-owned read dispatch");
            menu.clicked(45, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(menu.getSlot(0).getItem().getHoverName().getString(), "Target 0", "Previous page restores the first actions");
            test.assertTrue(firstIcon != menu.getSlot(0).getItem(), "Returning to a page rebuilds independent stacks");
            access.buttons.set(0, button("New authoritative target", "replacement"));
            menu.clicked(0, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions.size(), 1, "An action removed before refresh cannot execute from its stale icon");
            test.assertValueEqual(menu.getSlot(0).getItem().getHoverName().getString(), "New authoritative target",
                    "Rejected stale buttons refresh from authoritative state");
        } finally {
            player.closeContainer();
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest
    public void staleRoundUnavailableAndWrongNativePlayerObjectsCannotAct(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var other = TestClient.mockPlayer(test);
        var access = new FixtureAccess();
        try {
            access.open(player);
            var menu = player.containerMenu;
            menu.clicked(0, 0, ContainerInput.PICKUP, other);
            test.assertValueEqual(access.actions.size(), 0, "A different native player object cannot invoke another player's menu");
            access.open(player);
            menu = player.containerMenu;
            access.round = UUID.randomUUID();
            menu.clicked(0, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions.size(), 0, "An old round menu cannot mutate a new round");
            test.assertFalse(ButtonMenu.isMenu(player), "A stale round closes immediately");
            access.open(player);
            menu = player.containerMenu;
            access.available = false;
            menu.clicked(0, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions.size(), 0, "Permissions and transition state are checked again at click time");
            test.assertFalse(access.open(player), "Unavailable players cannot reopen the GUI");
            access.available = true;
            access.open(player);
            menu = player.containerMenu;
            access.configured = false;
            menu.clicked(0, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(access.actions.size(), 0, "An unconfigured runtime cannot keep acting through an old menu");
        } finally {
            player.closeContainer();
            other.closeContainer();
            server.getPlayerList().remove(player);
            server.getPlayerList().remove(other);
        }
        test.succeed();
    }

    private static ButtonMenu.Button button(String label, String target) {
        return new ButtonMenu.Button(Items.EMERALD, label, "read", target);
    }

    /** Owns the throttle like a real runtime and pins the round a menu was opened for, as the menus' owners do. */
    private static final class FixtureAccess {
        final ButtonMenu.Throttle throttle = new ButtonMenu.Throttle();
        UUID round = UUID.randomUUID();
        boolean available = true;
        boolean configured = true;
        final List<ButtonMenu.Button> buttons = new ArrayList<>(List.of(button("阅读章节", "target")));
        final List<ButtonMenu.Button> footer = new ArrayList<>();
        final List<String> actions = new ArrayList<>();

        boolean open(ServerPlayer player) {
            UUID opened = round;
            return ButtonMenu.open(player, Component.literal("Fixture"), throttle, new ButtonMenu.Spec() {
                @Override public boolean valid(ServerPlayer owner) { return configured && available && opened.equals(round); }
                @Override public List<ButtonMenu.Button> buttons(ServerPlayer owner) { return List.copyOf(buttons); }
                @Override public List<ButtonMenu.Button> footer(ServerPlayer owner) { return List.copyOf(footer); }
                @Override public void act(ServerPlayer owner, ButtonMenu.Button button) {
                    if (!configured || !available || !opened.equals(round)) throw new AssertionError("Unvalidated application action");
                    actions.add(button.action() + ":" + button.value());
                }
            });
        }
    }
}
