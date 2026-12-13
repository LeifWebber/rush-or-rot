package dev.rushorrot.gametest;

import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.lobby.CampKit;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.MonsterLocker;
import dev.rushorrot.world.LobbyWorld;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import dev.rushorrot.monster.MonsterGacha;
import dev.rushorrot.monster.MonsterItems;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.round.RoundSession;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.gametest.framework.GameTestSequence;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Two vault helmets, neither put on for the camp monster: it chooses natively, by a right click or in its inventory,
 * takes the helmet off again or wears none, and its sortie wears what it last chose.
 */
final class CampGearFixtures {
    private CampGearFixtures() {}

    /** Before the first deployment of the zombie camp monster {@code m}, with every earlier write settled. */
    static void wearOlderHelmetInCamp(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        draw(sequence, f, m, MonsterWallet.GearSlot.HEAD, Items.IRON_HELMET);
        draw(sequence, f, m, MonsterWallet.GearSlot.HEAD, Items.GOLDEN_HELMET);
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && find(player, Items.IRON_HELMET) >= 0
                    && find(player, Items.GOLDEN_HELMET) >= 0, "Drawn helmets wait in the backpack, neither put on for the monster");
            hold(player, stack -> stack.is(Items.IRON_HELMET));
            int packets = m.client.packets().size();
            player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
            f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET) && player.getMainHandItem().isEmpty(),
                    "A right click puts the iron helmet on natively: head=" + player.getItemBySlot(EquipmentSlot.HEAD)
                            + ", hand=" + player.getMainHandItem() + ", protected=" + dev.rushorrot.protection.ProtectionRuntime.protectedEntity(player)
                            + ", sealed=" + dev.rushorrot.player.PlayerProfiles.sealed(player) + ", mode=" + player.gameMode.getGameModeForPlayer());
            f.test.assertTrue(resynced(m, packets), "The swap is sent back to the client");
            CampKit.tick(f.server);
            f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET), "The projection does not take the chosen helmet off");
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending() && wornHelmet(f, m).is(Items.IRON_HELMET),
                "The chosen helmet is committed as the worn one"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET), "The committed choice stays on");
                    // Ordinary items stay sealed in the camp, and the client's own prediction of their swap is undone.
                    hold(player, stack -> stack.is(Items.GOLDEN_HELMET));
                    var stick = player.getMainHandItem();
                    player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.CHAINMAIL_HELMET));
                    int packets = m.client.packets().size();
                    player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET) && resynced(m, packets),
                            "A world helmet is not worn in the camp, and the client is corrected");
                    player.setItemInHand(InteractionHand.MAIN_HAND, stick);
                });
        chooseInInventory(sequence, f, m);
    }

    /**
     * The same choice made in the open inventory, as a player arranges it: the worn helmet taken off onto the cursor
     * leaves the head bare, and stays off once put away; clicks or shift clicks put a helmet on. Ends with the iron
     * helmet worn again.
     */
    private static void chooseInInventory(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        sequence.thenExecute(() -> {
            var player = m.current();
            click(player, HEAD_SLOT, ContainerInput.PICKUP);
            CampKit.tick(f.server);
            f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && player.containerMenu.getCarried().is(Items.IRON_HELMET),
                    "The worn helmet comes off onto the cursor: head=" + player.getItemBySlot(EquipmentSlot.HEAD)
                            + ", cursor=" + player.containerMenu.getCarried() + ", sealed=" + dev.rushorrot.player.PlayerProfiles.sealed(player));
            // The crafting grid stays locked: its recipes would make real items of projections.
            click(player, CRAFT_SLOT, ContainerInput.PICKUP);
            f.test.assertTrue(player.inventoryMenu.getSlot(CRAFT_SLOT).getItem().isEmpty() && player.containerMenu.getCarried().is(Items.IRON_HELMET),
                    "Nothing goes into the crafting grid in the camp");
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending() && wornHelmet(f, m).isEmpty(), "Taking the helmet off is committed"))
                .thenExecute(() -> {
                    var player = m.current();
                    // Closed with the helmet still on the cursor: natively, it goes back into the backpack.
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(player.inventoryMenu.containerId));
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && player.containerMenu.getCarried().isEmpty()
                            && find(player, Items.IRON_HELMET) >= 0, "The head stays bare and the helmet waits in the backpack");

                    click(player, menuSlot(find(player, Items.GOLDEN_HELMET)), ContainerInput.PICKUP);
                    click(player, HEAD_SLOT, ContainerInput.PICKUP);
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET) && player.containerMenu.getCarried().isEmpty(),
                            "Clicks put the golden helmet on");
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && wornHelmet(f, m).is(Items.GOLDEN_HELMET),
                        "The helmet put on by clicks is committed as the worn one"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET), "The clicked choice stays on");
                    click(player, HEAD_SLOT, ContainerInput.QUICK_MOVE);
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty(), "A shift click takes the worn helmet off");
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && wornHelmet(f, m).isEmpty(), "The shift click's take-off is committed"))
                .thenExecute(() -> {
                    var player = m.current();
                    click(player, menuSlot(find(player, Items.IRON_HELMET)), ContainerInput.QUICK_MOVE);
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET), "A shift click puts the other one on");
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && wornHelmet(f, m).is(Items.IRON_HELMET),
                        "The helmet put on by a shift click is committed as the worn one"))
                .thenExecute(() -> {
                    var player = m.current();
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(player.inventoryMenu.containerId));
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET)
                            && find(player, Items.GOLDEN_HELMET) >= 0, "Closing keeps the choice");
                });
    }

    private static final String ONLY_MONSTERS = "寄存柜只对营地里待命的怪物开放", ONLY_STORABLE = "寄存柜只收宝库装备、出击物资和钥匙";
    private static final int LOCKER_SLOTS = MonsterWallet.LOCKER_SLOTS;

    /**
     * Someone the locker is not for (a waiting human, a monster without a role) right-clicks it: only an action-bar
     * answer, no screen, and the real ender chest is neither opened nor touched. An empty one gets a marker first, so
     * the last claim is no tautology.
     */
    static void refuseLocker(LobbyRuntimeGameTest.Fixture f, ServerPlayer player, String who) {
        var real = player.getEnderChestInventory();
        int marker = -1;
        if (real.isEmpty()) { marker = real.getContainerSize() - 1; real.setItem(marker, new ItemStack(Items.NAME_TAG)); }
        var before = new java.util.ArrayList<ItemStack>();
        for (int i = 0; i < real.getContainerSize(); i++) before.add(real.getItem(i).copy());
        try {
            use(player, LobbyFunction.LOCKER);
            f.test.assertTrue(player.containerMenu == player.inventoryMenu, "The locker opens no screen for " + who + ": " + player.containerMenu);
            f.test.assertValueEqual(notice(player), ONLY_MONSTERS, "The locker tells " + who + " whom it is for");
            for (int i = 0; i < real.getContainerSize(); i++)
                f.test.assertTrue(ItemStack.matches(real.getItem(i), before.get(i)), "The real ender chest is untouched for " + who + " at " + i);
        } finally {
            if (marker >= 0) real.setItem(marker, ItemStack.EMPTY);
            clearNotice(player);
        }
    }

    /**
     * The zombie camp monster {@code m}, wearing the iron helmet and carrying the golden one, buys two trial keys. With
     * the backpack full the vault refuses and keeps both keys. Two boots drawn from them go into the locker: one by a
     * shift click and a close in the same tick, still recorded; the other by a number key. A number key and clicks
     * cannot put the camp's emeralds in. One pair comes out by clicks; the other is closed in on the cursor and lands in the
     * backpack, not on the ground. Both go back in. Then, with sixteen pieces out of the locker, the vault refuses again.
     * Ends with the locker closed, both boots and the sixteen-piece batch stored.
     */
    static void lockerInCamp(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        buyKey(sequence, f, m);
        buyKey(sequence, f, m);
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            f.test.assertValueEqual(m.participant().wallet().ordered(ShopOffer.TRIAL_KEY), 2, "Two keys wait in the wallet");
            int gear = m.participant().wallet().gear().size();
            hold(player, stack -> CampKit.is(stack) && stack.is(Items.TRIAL_KEY));
            var filled = new java.util.ArrayList<Integer>();
            for (int i = 0; i < 36; i++) if (player.getInventory().getItem(i).isEmpty()) {
                player.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE)); filled.add(i);
            }
            try {
                use(player, LobbyFunction.VAULT);
                f.test.assertFalse(f.session.mutationPending(), "A full backpack opens no vault");
                f.test.assertValueEqual(m.participant().wallet().ordered(ShopOffer.TRIAL_KEY), 2, "The key is not spent");
                f.test.assertValueEqual(m.participant().wallet().gear().size(), gear, "Nothing is drawn");
                f.test.assertTrue(notice(player).contains("背包满了"), "The vault says the backpack is full: " + notice(player));
            } finally {
                for (int i : filled) player.getInventory().setItem(i, ItemStack.EMPTY);
                clearNotice(player);
            }
        });
        openKey(sequence, f, m, Items.IRON_BOOTS);
        openKey(sequence, f, m, Items.CHAINMAIL_BOOTS);
        var lid = new AtomicReference<net.minecraft.core.BlockPos>();
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            int iron = find(player, Items.IRON_BOOTS), chain = find(player, Items.CHAINMAIL_BOOTS);
            f.test.assertTrue(iron >= 0 && chain >= 0, "Both boots wait in the backpack");
            var lore = player.getInventory().getItem(iron).getOrDefault(net.minecraft.core.component.DataComponents.LORE,
                    net.minecraft.world.item.component.ItemLore.EMPTY).lines().stream().map(Component::getString).toList();
            f.test.assertTrue(lore.contains("不想带的可以存进寄存柜"), "A vault piece points to the locker: " + lore);
            m.client.clearPackets();
            lid.set(use(player, LobbyFunction.LOCKER));
            var menu = locker(f, player);
            var chest = (net.minecraft.world.level.block.entity.EnderChestBlockEntity) player.level().getBlockEntity(lid.get());
            f.test.assertTrue(player.getEnderChestInventory().getItem(0).getCount() == 6
                    && !player.getEnderChestInventory().isActiveChest(chest), "The real ender chest stays shut and untouched");
            for (int i = 0; i < LOCKER_SLOTS; i++) f.test.assertTrue(menu.lockerItem(i).isEmpty(), "Nothing is stored yet");
            click(player, lockerMenuSlot(iron), ContainerInput.QUICK_MOVE);
            f.test.assertTrue(inLocker(menu, Items.IRON_BOOTS) >= 0 && find(player, Items.IRON_BOOTS) < 0, "A shift click moves the boots into the locker");
            // Closed in the same tick, before anything was committed: the move is still recorded.
            player.connection.handleContainerClose(new ServerboundContainerClosePacket(menu.containerId));
            f.test.assertTrue(player.containerMenu == player.inventoryMenu, "The locker closes natively");
            CampKit.tick(f.server);
            f.test.assertTrue(find(player, Items.IRON_BOOTS) < 0, "The boots on their way into the locker are not projected back");
            use(player, LobbyFunction.LOCKER);
            f.test.assertTrue(player.containerMenu == player.inventoryMenu, "The locker does not reopen before its moves are recorded");
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending() && state(f, m, Items.IRON_BOOTS) == MonsterWallet.GearState.STORED,
                        "The shift click closed at once is still committed as stored"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    f.test.assertTrue(find(player, Items.IRON_BOOTS) < 0 && find(player, Items.CHAINMAIL_BOOTS) >= 0, "Only the chainmail boots are in the backpack");
                    use(player, LobbyFunction.LOCKER);
                    var menu = locker(f, player);
                    f.test.assertTrue(inLocker(menu, Items.IRON_BOOTS) >= 0, "Reopened, the locker shows the iron boots");
                    f.test.assertTrue(m.client.packets(ClientboundBlockEventPacket.class).stream().anyMatch(packet ->
                            packet.getPos().equals(lid.get()) && packet.getB0() == 1 && packet.getB1() > 0), "The ender chest's lid opens natively");
                    // A number key swaps the hotbar's piece into an empty locker slot.
                    toHotbar(player, find(player, Items.CHAINMAIL_BOOTS), 8);
                    int empty = emptyLocker(menu);
                    swap(player, empty, 8);
                    f.test.assertTrue(menu.lockerItem(empty).is(Items.CHAINMAIL_BOOTS) && player.getInventory().getItem(8).isEmpty(),
                            "A number key puts the chainmail boots in");
                    CampKit.tick(f.server);
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && state(f, m, Items.CHAINMAIL_BOOTS) == MonsterWallet.GearState.STORED,
                        "The number key's store is committed"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    var menu = locker(f, player);
                    f.test.assertTrue(inLocker(menu, Items.IRON_BOOTS) >= 0 && inLocker(menu, Items.CHAINMAIL_BOOTS) >= 0
                            && find(player, Items.IRON_BOOTS) < 0 && find(player, Items.CHAINMAIL_BOOTS) < 0, "The locker shows the stored boots, the backpack does not");
                    // The camp's emeralds are neither vault gear, sortie goods nor keys: neither a number key, a shift click
                    // nor a click puts them in.
                    toHotbar(player, kit(player, Items.EMERALD), 7);
                    var emeralds = player.getInventory().getItem(7).copy();
                    int empty = emptyLocker(menu);
                    swap(player, empty, 7);
                    f.test.assertTrue(menu.lockerItem(empty).isEmpty() && ItemStack.matches(player.getInventory().getItem(7), emeralds),
                            "A number key cannot put the emeralds in");
                    click(player, lockerMenuSlot(7), ContainerInput.QUICK_MOVE);
                    f.test.assertTrue(ItemStack.matches(player.getInventory().getItem(7), emeralds) && inLocker(menu, Items.EMERALD) < 0,
                            "A shift click leaves the emeralds in the backpack");
                    click(player, lockerMenuSlot(7), ContainerInput.PICKUP);
                    click(player, empty, ContainerInput.PICKUP);
                    f.test.assertTrue(menu.lockerItem(empty).isEmpty() && ItemStack.matches(menu.getCarried(), emeralds), "A click cannot put the emeralds in");
                    click(player, lockerMenuSlot(7), ContainerInput.PICKUP);
                    f.test.assertTrue(ItemStack.matches(player.getInventory().getItem(7), emeralds) && menu.getCarried().isEmpty(),
                            "The emeralds are back where they were, neither lost nor copied");
                    // Taken out by clicks: onto the cursor, then into a free backpack slot.
                    int free = freeBackpack(player);
                    click(player, inLocker(menu, Items.CHAINMAIL_BOOTS), ContainerInput.PICKUP);
                    click(player, lockerMenuSlot(free), ContainerInput.PICKUP);
                    f.test.assertTrue(player.getInventory().getItem(free).is(Items.CHAINMAIL_BOOTS) && inLocker(menu, Items.CHAINMAIL_BOOTS) < 0,
                            "Clicks take the chainmail boots out");
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && state(f, m, Items.CHAINMAIL_BOOTS) == MonsterWallet.GearState.CARRIED,
                        "Taking the boots out is committed"))
                .thenExecute(() -> {
                    var player = m.current();
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(player.containerMenu.containerId));
                    f.test.assertTrue(player.containerMenu == player.inventoryMenu, "The locker closes natively");
                    f.test.assertValueEqual(notice(player), ONLY_STORABLE, "Once closed, the locker says what it takes");
                    clearNotice(player);
                    CampKit.tick(f.server);
                    f.test.assertTrue(find(player, Items.CHAINMAIL_BOOTS) >= 0 && find(player, Items.IRON_BOOTS) < 0,
                            "The backpack holds what was taken out, not what is stored");
                    use(player, LobbyFunction.LOCKER);
                    var menu = locker(f, player);
                    f.test.assertTrue(inLocker(menu, Items.IRON_BOOTS) >= 0 && inLocker(menu, Items.CHAINMAIL_BOOTS) < 0, "Reopened, the locker still holds the iron boots");
                    // Closed with the iron boots on the cursor: back into the backpack, never on the ground.
                    click(player, inLocker(menu, Items.IRON_BOOTS), ContainerInput.PICKUP);
                    f.test.assertTrue(menu.getCarried().is(Items.IRON_BOOTS), "The iron boots are on the cursor");
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(menu.containerId));
                    f.test.assertTrue(player.containerMenu.getCarried().isEmpty() && find(player, Items.IRON_BOOTS) >= 0,
                            "Closing puts the boots from the cursor into the backpack");
                    f.test.assertTrue(player.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            player.getBoundingBox().inflate(8), item -> item.getItem().is(Items.IRON_BOOTS)).isEmpty(), "Nothing falls to the ground");
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && state(f, m, Items.IRON_BOOTS) == MonsterWallet.GearState.CARRIED,
                        "The boots closed in on the cursor are committed as taken out"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    f.test.assertValueEqual(count(player, Items.IRON_BOOTS), 1, "The backpack shows the iron boots exactly once");
                    f.test.assertValueEqual(count(player, Items.CHAINMAIL_BOOTS), 1, "The backpack shows the chainmail boots exactly once");
                    use(player, LobbyFunction.LOCKER);
                    locker(f, player);
                    click(player, lockerMenuSlot(find(player, Items.IRON_BOOTS)), ContainerInput.QUICK_MOVE);
                    click(player, lockerMenuSlot(find(player, Items.CHAINMAIL_BOOTS)), ContainerInput.QUICK_MOVE);
                    CampKit.tick(f.server);
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && state(f, m, Items.IRON_BOOTS) == MonsterWallet.GearState.STORED
                        && state(f, m, Items.CHAINMAIL_BOOTS) == MonsterWallet.GearState.STORED, "Both boots are stored again"))
                .thenExecute(() -> {
                    var player = m.current();
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(player.containerMenu.containerId));
                    CampKit.tick(f.server);
                    f.test.assertTrue(player.containerMenu == player.inventoryMenu && find(player, Items.IRON_BOOTS) < 0
                            && find(player, Items.CHAINMAIL_BOOTS) < 0 && player.getEnderChestInventory().getItem(0).getCount() == 6,
                            "Closed, both boots stay stored, and the real ender chest is as it was");
                    clearNotice(player);
                });
        carriedCap(sequence, f, m);
    }

    /**
     * Sixteen pieces out of the locker (the two helmets and fourteen leather boots) and a key left: the vault refuses
     * and keeps the key. The boots are then stored in one go, the screen closed at once.
     */
    private static void carriedCap(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        int batch = MonsterWallet.MAX_CARRIED_GEAR - 2;
        step(sequence, f, "Grant coins for the keys", reply -> f.session.admin().adminCoins(f.round().roundId(), m.profile.id(),
                m.participant().lifeSequence(), m.participant().wallet().coins(),
                (batch + 1) * m.participant().wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), "gametest", "试炼钥匙", reply));
        for (int i = 0; i <= batch; i++) step(sequence, f, "Buy a trial key", reply -> f.session.requestShopPurchase(f.round().roundId(),
                m.profile.id(), m.participant().lifeSequence(), m.participant().monsterDeploymentSequence(), ShopOffer.TRIAL_KEY,
                m.participant().wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), reply));
        for (int i = 0; i < batch; i++) openKey(sequence, f, m, Items.LEATHER_BOOTS);
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            f.test.assertValueEqual(m.participant().wallet().carriedGear(), MonsterWallet.MAX_CARRIED_GEAR, "Sixteen pieces are out of the locker");
            int gear = m.participant().wallet().gear().size();
            hold(player, stack -> CampKit.is(stack) && stack.is(Items.TRIAL_KEY));
            use(player, LobbyFunction.VAULT);
            f.test.assertFalse(f.session.mutationPending(), "Sixteen carried pieces open no vault");
            f.test.assertValueEqual(m.participant().wallet().ordered(ShopOffer.TRIAL_KEY), 1, "The key is not spent");
            f.test.assertValueEqual(m.participant().wallet().gear().size(), gear, "Nothing is drawn");
            f.test.assertTrue(notice(player).contains("随身装备满"), "The vault says sixteen are carried: " + notice(player));
            clearNotice(player);
            use(player, LobbyFunction.LOCKER);
            var menu = locker(f, player);
            for (int i = 0; i < 36; i++) if (player.getInventory().getItem(i).is(Items.LEATHER_BOOTS)) click(player, lockerMenuSlot(i), ContainerInput.QUICK_MOVE);
            f.test.assertValueEqual(count(player, Items.LEATHER_BOOTS), 0, "Every pair of leather boots went into the locker");
            player.connection.handleContainerClose(new ServerboundContainerClosePacket(menu.containerId));
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending() && m.participant().wallet().carriedGear() == 2,
                "The whole batch closed in at once is stored, one piece at a time"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    f.test.assertValueEqual(count(player, Items.LEATHER_BOOTS), 0, "The stored batch is not projected back");
                    f.test.assertTrue(player.containerMenu == player.inventoryMenu, "The locker is closed");
                    clearNotice(player);
                });
    }

    /** Right after the first deployment: what was stored stayed in the camp. */
    static void assertSortieLeavesStored(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        var player = m.player;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            f.test.assertFalse((stack.is(Items.IRON_BOOTS) || stack.is(Items.CHAINMAIL_BOOTS) || stack.is(Items.LEATHER_BOOTS))
                            && MonsterItems.matches(player, stack, "gear"),
                    "A stored piece does not ride the sortie: " + stack);
        }
        for (var item : java.util.List.of(Items.IRON_BOOTS, Items.CHAINMAIL_BOOTS))
            f.test.assertValueEqual(state(f, m, item), MonsterWallet.GearState.STORED, "Still stored in the camp: " + item);
        f.test.assertValueEqual(m.participant().wallet().stored(ShopOffer.TRIAL_KEY), f.storedKeys, "The stored keys stay in the camp");
    }

    /** Back in the camp after a death: the stored boots are still in the locker. */
    static void assertLockerKeptAfterDefeat(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        var player = m.player;
        for (var item : java.util.List.of(Items.IRON_BOOTS, Items.CHAINMAIL_BOOTS))
            f.test.assertValueEqual(state(f, m, item), MonsterWallet.GearState.STORED, "The death did not take a stored piece: " + item);
        CampKit.tick(f.server);
        use(player, LobbyFunction.LOCKER);
        var menu = locker(f, player);
        f.test.assertTrue(inLocker(menu, Items.IRON_BOOTS) >= 0 && inLocker(menu, Items.CHAINMAIL_BOOTS) >= 0, "The locker still shows both boots");
        f.test.assertValueEqual(m.participant().wallet().stored(ShopOffer.TRIAL_KEY), f.storedKeys, "The death did not take the stored keys");
        int keys = inLocker(menu, Items.TRIAL_KEY);
        f.test.assertTrue(keys >= 0 && menu.lockerItem(keys).getCount() == f.storedKeys, "The locker still shows the stored keys");
        player.connection.handleContainerClose(new ServerboundContainerClosePacket(menu.containerId));
        CampKit.tick(f.server);
        f.test.assertTrue(player.containerMenu == player.inventoryMenu, "The locker closes");
        clearNotice(player);
    }

    /** Pays for one trial key. */
    private static void buyKey(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        step(sequence, f, "Grant coins for a trial key", reply -> f.session.admin().adminCoins(f.round().roundId(), m.profile.id(),
                m.participant().lifeSequence(), m.participant().wallet().coins(),
                m.participant().wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), "gametest", "试炼钥匙", reply));
        step(sequence, f, "Buy a trial key", reply -> f.session.requestShopPurchase(f.round().roundId(),
                m.profile.id(), m.participant().lifeSequence(), m.participant().monsterDeploymentSequence(), ShopOffer.TRIAL_KEY,
                m.participant().wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), reply));
    }

    /** Opens a key already bought into exactly {@code item}, a pair of boots. */
    private static void openKey(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m, Item item) {
        step(sequence, f, "Open a vault", reply -> f.session.requestVaultOpen(f.round().roundId(), m.profile.id(),
                m.participant().lifeSequence(), m.participant().monsterDeploymentSequence(), ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.FEET,
                Set.of(MonsterRole.ZOMBIE), MonsterGacha.encode(f.server.registryAccess(), new ItemStack(item)), reply));
    }

    /** The recorded state of the vault piece that is {@code item}. */
    private static MonsterWallet.GearState state(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m, Item item) {
        return m.participant().wallet().gear().stream().filter(piece -> MonsterGacha.decode(f.server.registryAccess(), piece.item()).is(item))
                .findFirst().map(MonsterWallet.GearPiece::state).orElse(null);
    }

    /** Right-clicks the function's first block with the native packet, from a free spot within reach; returns the block. */
    private static net.minecraft.core.BlockPos use(ServerPlayer player, LobbyFunction function) {
        var server = player.level().getServer();
        var pos = LobbyPlanFixtures.block(server, function);
        HuntInputFixtures.move(player, stand(LobbyWorld.open(server).holdingLevel(), pos));
        player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false), 100));
        return pos;
    }

    /** A spot two blocks from the facility with room to stand: stand-ins go wherever there is room, beside the central landing or the vaults. */
    private static Vec3 stand(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos facility) {
        for (var side : java.util.List.of(Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST)) {
            var feet = facility.relative(side, 2);
            for (int dy : new int[] {0, 1, -1}) {
                var at = feet.above(dy);
                if (level.getBlockState(at).isAir() && level.getBlockState(at.above()).isAir()
                        && !level.getBlockState(at.below()).isAir()) return Vec3.atBottomCenterOf(at);
            }
        }
        return LobbyPlanFixtures.before(facility);
    }

    private static MonsterLocker.Menu locker(LobbyRuntimeGameTest.Fixture f, ServerPlayer player) {
        if (!(player.containerMenu instanceof MonsterLocker.Menu menu))
            throw new AssertionError("The locker opens its own chest, not " + player.containerMenu);
        return menu;
    }

    /** Moves backpack index {@code from} to hotbar slot {@code to}, swapping whatever is there: sorting, not a move. */
    private static void toHotbar(ServerPlayer player, int from, int to) {
        if (from < 0) throw new IllegalStateException("Nothing to move");
        if (from == to) return;
        var inventory = player.getInventory();
        var there = inventory.getItem(to);
        inventory.setItem(to, inventory.getItem(from)); inventory.setItem(from, there);
    }

    /** The native number-key swap of the open screen's {@code slot} with hotbar slot {@code hotbar}. */
    private static void swap(ServerPlayer player, int slot, int hotbar) {
        var menu = player.containerMenu;
        player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot,
                (byte) hotbar, ContainerInput.SWAP, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
    }

    private static int freeBackpack(ServerPlayer player) {
        for (int i = 9; i < 36; i++) if (player.getInventory().getItem(i).isEmpty()) return i;
        throw new IllegalStateException("The backpack is full");
    }

    /** How many of {@code item} the backpack and hotbar hold. */
    private static int count(ServerPlayer player, Item item) {
        int count = 0;
        for (int i = 0; i < 36; i++) if (player.getInventory().getItem(i).is(item)) count += player.getInventory().getItem(i).getCount();
        return count;
    }

    /** The locker slot holding {@code item}, or -1. */
    private static int inLocker(MonsterLocker.Menu menu, Item item) {
        for (int i = 0; i < LOCKER_SLOTS; i++) if (menu.lockerItem(i).is(item)) return i;
        return -1;
    }

    private static int emptyLocker(MonsterLocker.Menu menu) {
        for (int i = 0; i < LOCKER_SLOTS; i++) if (menu.lockerItem(i).isEmpty()) return i;
        throw new IllegalStateException("The locker is full");
    }

    /** The locker screen's slot showing backpack index {@code index}: the backpack rows, then the hotbar. */
    private static int lockerMenuSlot(int index) {
        if (index < 0) throw new IllegalStateException("No such backpack slot");
        return index < 9 ? LOCKER_SLOTS + 27 + index : LOCKER_SLOTS + index - 9;
    }

    /** The backpack slot of the camp projection that is {@code item}. */
    private static int kit(ServerPlayer player, Item item) {
        for (int i = 0; i < 36; i++) if (player.getInventory().getItem(i).is(item) && CampKit.is(player.getInventory().getItem(i))) return i;
        throw new IllegalStateException("No projected " + item);
    }

    /** The one-shot answer the player was given, once nothing covers the action bar. */
    private static String notice(ServerPlayer player) {
        var hints = LobbyInteractions.get(player.level().getServer()).orElseThrow().hints(player);
        long now = System.nanoTime() / 1_000_000;
        hints.current(now);
        return hints.offered("notice", now).orElse("");
    }

    private static void clearNotice(ServerPlayer player) {
        LobbyInteractions.get(player.level().getServer()).orElseThrow().hints(player).clear("notice");
    }

    private static final int CRAFT_SLOT = 1, HEAD_SLOT = 5;

    /** A native click on the open screen: the inventory, or the locker. */
    private static void click(ServerPlayer player, int slot, ContainerInput input) {
        var menu = player.containerMenu;
        player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot, (byte) 0,
                input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
    }

    /** The inventory menu's slot showing backpack index {@code index}: the hotbar comes last in the menu. */
    private static int menuSlot(int index) {
        if (index < 0) throw new IllegalStateException("No such backpack slot");
        return index < 9 ? 36 + index : index;
    }

    private static int find(ServerPlayer player, Item item) {
        for (int i = 0; i < 36; i++) if (player.getInventory().getItem(i).is(item)) return i;
        return -1;
    }

    /** Right after the first deployment: the sortie wears the camp's choice and can still swap natively. */
    static void assertSortieWearsChoice(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        var player = m.player;
        var head = player.getItemBySlot(EquipmentSlot.HEAD);
        f.test.assertTrue(head.is(Items.IRON_HELMET) && MonsterItems.matches(player, head, "gear"), "The sortie wears the helmet chosen in the camp");
        hold(player, stack -> stack.is(Items.GOLDEN_HELMET) && MonsterItems.matches(player, stack, "gear"));
        int packets = m.client.packets().size();
        player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
        f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET) && player.getMainHandItem().is(Items.IRON_HELMET)
                && MonsterItems.matches(player, player.getMainHandItem(), "gear"), "A monster swaps its spare helmet on natively, keeping both");
        f.test.assertTrue(MonsterRoles.nativeModel(player).getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET),
                "The native model wears the swapped helmet");
        f.test.assertTrue(resynced(m, packets), "The swap is sent back to the client");
        MonsterRoles.repairLoadout(player);
        f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET), "The loadout keeps the monster's own choice");
    }

    /**
     * While the sortie that wears the golden helmet is paused: a new helmet and a chestplate, neither put on for the
     * monster; it puts the helmet on and leaves the chestplate off.
     */
    static void drawArmorDuringPause(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        draw(sequence, f, m, MonsterWallet.GearSlot.HEAD, Items.DIAMOND_HELMET);
        draw(sequence, f, m, MonsterWallet.GearSlot.CHEST, Items.DIAMOND_CHESTPLATE);
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && player.getItemBySlot(EquipmentSlot.CHEST).isEmpty(),
                    "What was drawn during the pause waits in the backpack");
            hold(player, stack -> stack.is(Items.DIAMOND_HELMET));
            player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
            CampKit.tick(f.server);
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending() && wornHelmet(f, m).is(Items.DIAMOND_HELMET),
                "The new helmet is committed as the worn one"));
    }

    static void assertResumeWearsChoice(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        var player = m.player;
        var head = player.getItemBySlot(EquipmentSlot.HEAD);
        f.test.assertTrue(head.is(Items.DIAMOND_HELMET) && MonsterItems.matches(player, head, "gear"), "The resumed sortie wears the camp's helmet: " + head);
        f.test.assertTrue(!player.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE),
                "The chestplate nobody put on is not worn for the monster");
        for (var item : java.util.List.of(Items.GOLDEN_HELMET, Items.DIAMOND_CHESTPLATE)) {
            boolean kept = java.util.stream.IntStream.range(0, 36).mapToObj(player.getInventory()::getItem)
                    .anyMatch(stack -> stack.is(item) && MonsterItems.matches(player, stack, "gear"));
            f.test.assertTrue(kept, "Waits in the backpack: " + item);
        }
    }

    /** Pays for one trial key and opens it into exactly {@code item}. */
    private static void draw(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m,
                             MonsterWallet.GearSlot slot, Item item) {
        step(sequence, f, "Grant coins for a trial key", reply -> f.session.admin().adminCoins(f.round().roundId(), m.profile.id(),
                m.participant().lifeSequence(), m.participant().wallet().coins(),
                m.participant().wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), "gametest", "试炼钥匙", reply));
        step(sequence, f, "Buy a trial key", reply -> f.session.requestShopPurchase(f.round().roundId(),
                m.profile.id(), m.participant().lifeSequence(), m.participant().monsterDeploymentSequence(), ShopOffer.TRIAL_KEY,
                m.participant().wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), reply));
        step(sequence, f, "Open a vault", reply -> f.session.requestVaultOpen(f.round().roundId(), m.profile.id(),
                m.participant().lifeSequence(), m.participant().monsterDeploymentSequence(), ShopOffer.TRIAL_KEY, slot,
                Set.of(MonsterRole.ZOMBIE), MonsterGacha.encode(f.server.registryAccess(), new ItemStack(item)), reply));
    }

    /** The helmet the wallet records as worn, or empty for a bare head. */
    private static ItemStack wornHelmet(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        return m.participant().wallet().gear().stream().filter(piece -> piece.slot() == MonsterWallet.GearSlot.HEAD && piece.worn())
                .findFirst().map(piece -> MonsterGacha.decode(f.server.registryAccess(), piece.item())).orElse(ItemStack.EMPTY);
    }

    private static boolean resynced(LobbyRuntimeGameTest.Fixture.Peer m, int from) {
        return m.client.packets().subList(from, m.client.packets().size()).stream().anyMatch(ClientboundContainerSetContentPacket.class::isInstance);
    }

    /** Moves the matching stack onto the hotbar if needed and selects it with the native packet. */
    private static void hold(ServerPlayer player, Predicate<ItemStack> match) {
        var inventory = player.getInventory();
        int slot = -1;
        for (int i = 0; i < 36 && slot < 0; i++) if (match.test(inventory.getItem(i))) slot = i;
        if (slot < 0) throw new IllegalStateException("Nothing to hold");
        if (slot >= 9) {
            int free = 8;
            var moved = inventory.getItem(free);
            inventory.setItem(free, inventory.getItem(slot)); inventory.setItem(slot, moved);
            slot = free;
        }
        player.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(slot));
        if (inventory.getSelectedSlot() != slot) throw new IllegalStateException("Hotbar selection was refused");
    }

    private static void step(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, String what,
                             Consumer<Consumer<RoundSession.Reply>> request) {
        var done = new AtomicReference<RoundSession.Reply>();
        sequence.thenWaitUntil(() -> f.await(CampTransferFixtures.actionsReady(f.session), "Settled before: " + what))
                .thenExecute(() -> request.accept(done::set))
                .thenWaitUntil(() -> f.await(done.get() != null && !f.session.mutationPending(), "Answered: " + what))
                .thenExecute(() -> f.test.assertTrue(done.get().success(), what + ": " + done.get().message()));
    }

    /**
     * After {@link #realItemsStayPutInLocker}: the bought adult egg and the unopened trial keys go into the locker by
     * shift clicks and leave the backpack. A camp coin is turned down, neither lost nor copied. With every key in the
     * locker the vault says where they are and draws nothing. The egg comes out again by clicks, so the first sortie
     * carries it; the keys stay stored through the sortie and the death after it.
     */
    static void lockerGoodsInCamp(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        step(sequence, f, "Grant coins to turn down", reply -> f.session.admin().adminCoins(f.round().roundId(), m.profile.id(),
                m.participant().lifeSequence(), m.participant().wallet().coins(), 5, "gametest", "寄存柜拒收", reply));
        var keys = new java.util.concurrent.atomic.AtomicInteger();
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            var wallet = m.participant().wallet();
            f.test.assertValueEqual(wallet.ordered(ShopOffer.ADULT_EGG), 1, "The bought egg waits in the backpack");
            keys.set(wallet.ordered(ShopOffer.TRIAL_KEY));
            f.test.assertTrue(keys.get() > 0 && wallet.stored(ShopOffer.TRIAL_KEY) == 0, "An unopened key waits in the backpack");
            var eggLore = player.getInventory().getItem(kit(player, Items.ZOMBIE_SPAWN_EGG)).getOrDefault(
                    net.minecraft.core.component.DataComponents.LORE, net.minecraft.world.item.component.ItemLore.EMPTY)
                    .lines().stream().map(Component::getString).toList();
            f.test.assertTrue(eggLore.contains("不想带的可以存进寄存柜"), "Sortie goods point to the locker: " + eggLore);
            use(player, LobbyFunction.LOCKER);
            var menu = locker(f, player);
            click(player, lockerMenuSlot(kit(player, Items.ZOMBIE_SPAWN_EGG)), ContainerInput.QUICK_MOVE);
            click(player, lockerMenuSlot(kit(player, Items.TRIAL_KEY)), ContainerInput.QUICK_MOVE);
            f.test.assertTrue(inLocker(menu, Items.ZOMBIE_SPAWN_EGG) >= 0 && inLocker(menu, Items.TRIAL_KEY) >= 0
                    && count(player, Items.ZOMBIE_SPAWN_EGG) == 0 && count(player, Items.TRIAL_KEY) == 0, "Shift clicks move the egg and the keys in");
            CampKit.tick(f.server);
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending() && m.participant().wallet().stored(ShopOffer.ADULT_EGG) == 1
                        && m.participant().wallet().stored(ShopOffer.TRIAL_KEY) == keys.get(), "The egg and the keys are stored"))
                .thenExecute(() -> {
                    var player = m.current();
                    CampKit.tick(f.server);
                    var wallet = m.participant().wallet();
                    f.test.assertTrue(wallet.ordered(ShopOffer.ADULT_EGG) == 0 && wallet.ordered(ShopOffer.TRIAL_KEY) == 0,
                            "Nothing of them is left in the backpack's record");
                    f.test.assertValueEqual(wallet.bought(ShopOffer.ADULT_EGG), 1, "A stored egg still counts toward the egg's limit");
                    var menu = locker(f, player);
                    int keySlot = inLocker(menu, Items.TRIAL_KEY);
                    f.test.assertTrue(keySlot >= 0 && menu.lockerItem(keySlot).getCount() == keys.get()
                            && inLocker(menu, Items.ZOMBIE_SPAWN_EGG) >= 0, "The locker shows the stored egg and keys in one stack each");
                    f.test.assertTrue(count(player, Items.ZOMBIE_SPAWN_EGG) == 0 && count(player, Items.TRIAL_KEY) == 0,
                            "The backpack does not show what is stored");
                    // A camp coin is no sortie goods: a click leaves it on the cursor, and it goes back where it was.
                    int coins = m.participant().wallet().coins();
                    int at = kit(player, Items.AMETHYST_SHARD);
                    var coin = player.getInventory().getItem(at).copy();
                    f.test.assertTrue(CampKit.isCoin(coin), "The granted coins are projected");
                    int empty = emptyLocker(menu);
                    click(player, lockerMenuSlot(at), ContainerInput.PICKUP);
                    click(player, empty, ContainerInput.PICKUP);
                    f.test.assertTrue(menu.lockerItem(empty).isEmpty() && ItemStack.matches(menu.getCarried(), coin), "A click cannot put a coin in");
                    click(player, lockerMenuSlot(at), ContainerInput.PICKUP);
                    click(player, lockerMenuSlot(at), ContainerInput.QUICK_MOVE);
                    f.test.assertTrue(ItemStack.matches(player.getInventory().getItem(at), coin) && menu.getCarried().isEmpty()
                            && inLocker(menu, Items.AMETHYST_SHARD) < 0, "Nor does a shift click; the coins are back where they were");
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(menu.containerId));
                    f.test.assertValueEqual(notice(player), ONLY_STORABLE, "Once closed, the locker says what it takes");
                    clearNotice(player);
                    CampKit.tick(f.server);
                    f.test.assertValueEqual(m.participant().wallet().coins(), coins, "The coins turned down are neither spent nor copied");
                    f.test.assertValueEqual(count(player, Items.AMETHYST_SHARD), coin.getCount(), "The backpack shows the coins exactly once");
                    f.test.assertTrue(player.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            player.getBoundingBox().inflate(8), item -> item.getItem().is(Items.AMETHYST_SHARD)).isEmpty(), "No coin falls to the ground");
                    // Every key in the locker: the vault draws nothing and says where they are.
                    int gear = m.participant().wallet().gear().size();
                    use(player, LobbyFunction.VAULT);
                    f.test.assertFalse(f.session.mutationPending(), "A key in the locker opens no vault");
                    f.test.assertValueEqual(m.participant().wallet().gear().size(), gear, "Nothing is drawn");
                    f.test.assertValueEqual(m.participant().wallet().stored(ShopOffer.TRIAL_KEY), keys.get(), "The stored keys are not spent");
                    f.test.assertTrue(notice(player).contains("钥匙在寄存柜里"), "The vault says the keys are in the locker: " + notice(player));
                    clearNotice(player);
                    // The egg comes out by clicks, onto the cursor and into a free backpack slot.
                    use(player, LobbyFunction.LOCKER);
                    var reopened = locker(f, player);
                    int free = freeBackpack(player);
                    click(player, inLocker(reopened, Items.ZOMBIE_SPAWN_EGG), ContainerInput.PICKUP);
                    click(player, lockerMenuSlot(free), ContainerInput.PICKUP);
                    f.test.assertTrue(player.getInventory().getItem(free).is(Items.ZOMBIE_SPAWN_EGG) && inLocker(reopened, Items.ZOMBIE_SPAWN_EGG) < 0,
                            "Clicks take the egg out");
                    CampKit.tick(f.server);
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && m.participant().wallet().ordered(ShopOffer.ADULT_EGG) == 1,
                        "Taking the egg out is committed"))
                .thenExecute(() -> {
                    var player = m.current();
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(player.containerMenu.containerId));
                    CampKit.tick(f.server);
                    var wallet = m.participant().wallet();
                    f.test.assertTrue(wallet.stored(ShopOffer.ADULT_EGG) == 0 && wallet.stored(ShopOffer.TRIAL_KEY) == keys.get(),
                            "Only the keys stay stored");
                    f.test.assertValueEqual(count(player, Items.ZOMBIE_SPAWN_EGG), 1, "The backpack shows the egg taken out exactly once");
                    f.test.assertValueEqual(count(player, Items.TRIAL_KEY), 0, "The stored keys stay out of the backpack");
                    f.storedKeys = keys.get();
                    clearNotice(player);
                });
    }

    /**
     * After {@link #lockerInCamp}, the iron helmet worn and the golden one in the backpack: a real item in the backpack
     * does not come onto the locker's cursor, nor does a shift click move it, so closing the locker can never drop it.
     * It is taken out again afterwards, and the backpack still agrees with the wallet.
     */
    static void realItemsStayPutInLocker(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer m) {
        sequence.thenExecute(() -> {
            var player = m.current();
            CampKit.tick(f.server);
            var inventory = player.getInventory();
            int paper = freeBackpack(player);
            inventory.setItem(paper, new ItemStack(Items.PAPER));
            try {
                use(player, LobbyFunction.LOCKER);
                var menu = locker(f, player);
                click(player, lockerMenuSlot(paper), ContainerInput.PICKUP);
                f.test.assertTrue(menu.getCarried().isEmpty() && inventory.getItem(paper).is(Items.PAPER),
                        "A real item in the backpack does not come onto the locker's cursor");
                click(player, lockerMenuSlot(paper), ContainerInput.QUICK_MOVE);
                f.test.assertTrue(inventory.getItem(paper).is(Items.PAPER) && inLocker(menu, Items.PAPER) < 0, "Nor does a shift click move it");
                player.connection.handleContainerClose(new ServerboundContainerClosePacket(menu.containerId));
                f.test.assertTrue(player.containerMenu == player.inventoryMenu && inventory.getItem(paper).is(Items.PAPER),
                        "The locker closes with the paper where it was");
            } finally {
                inventory.setItem(paper, ItemStack.EMPTY);
            }
            f.test.assertTrue(player.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                    player.getBoundingBox().inflate(8), item -> item.getItem().is(Items.PAPER)).isEmpty(), "Nothing falls to the ground");
            CampKit.tick(f.server);
            f.test.assertValueEqual(count(player, Items.GOLDEN_HELMET), 1, "The backpack shows the golden helmet once");
            f.test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET) && wornHelmet(f, m).is(Items.IRON_HELMET),
                    "The iron helmet is still worn, as recorded");
            long shown = java.util.stream.IntStream.range(0, 36).mapToObj(inventory::getItem).filter(CampKit::isGear).count();
            long carried = m.participant().wallet().gear().stream().filter(piece -> !piece.stored() && !piece.worn()).count();
            f.test.assertValueEqual(shown, carried, "The backpack shows exactly the vault pieces the wallet carries");
            clearNotice(player);
        });
    }
}
