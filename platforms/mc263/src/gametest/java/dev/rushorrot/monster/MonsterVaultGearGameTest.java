package dev.rushorrot.monster;

import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.MonsterWallet.GearPiece;
import dev.rushorrot.core.round.MonsterWallet.GearSlot;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** A resumed sortie lands in the vault armour the camp showed on the body, and only that. */
public final class MonsterVaultGearGameTest {
    @GameTest(maxTicks = 200)
    public void resumedBodyWearsTheCampsArmor(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            p.setItemSlot(EquipmentSlot.HEAD, MonsterItems.bind(p, new ItemStack(Items.GOLDEN_HELMET), MonsterVaultGear.PURPOSE));
            p.setItemSlot(EquipmentSlot.MAINHAND, MonsterItems.bind(p, new ItemStack(Items.IRON_SWORD), MonsterVaultGear.PURPOSE));
            resume(p, 0, List.of(piece(p, 1, GearSlot.HEAD, Items.IRON_HELMET, true), piece(p, 2, GearSlot.HEAD, Items.CHAINMAIL_HELMET, false),
                    piece(p, 3, GearSlot.LEGS, Items.IRON_LEGGINGS, true), piece(p, 4, GearSlot.FEET, Items.IRON_BOOTS, false),
                    piece(p, 5, GearSlot.MAINHAND, Items.IRON_SHOVEL, false)));
            worn(test, p, EquipmentSlot.HEAD, Items.IRON_HELMET);
            worn(test, p, EquipmentSlot.LEGS, Items.IRON_LEGGINGS);
            worn(test, p, EquipmentSlot.MAINHAND, Items.IRON_SWORD);
            test.assertTrue(p.getItemBySlot(EquipmentSlot.FEET).isEmpty(), "Boots nobody put on are not worn for the monster");
            for (var item : List.of(Items.GOLDEN_HELMET, Items.CHAINMAIL_HELMET, Items.IRON_BOOTS, Items.IRON_SHOVEL))
                test.assertValueEqual(backpack(p, item), 1, "Waits in the backpack: " + item);
        });
    }

    @GameTest(maxTicks = 200)
    public void loweredTierNeverRollsOverTheCampsArmor(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            for (var slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST))
                p.setItemSlot(slot, MonsterItems.bind(p, new ItemStack(slot == EquipmentSlot.HEAD ? Items.DIAMOND_HELMET : Items.DIAMOND_CHESTPLATE),
                        MonsterRoles.SPAWN_GEAR));
            resume(p, 5, List.of(piece(p, 1, GearSlot.HEAD, Items.IRON_HELMET, true)));
            worn(test, p, EquipmentSlot.HEAD, Items.IRON_HELMET);
            test.assertValueEqual(backpack(p, Items.DIAMOND_HELMET), 0, "The higher tier's own helmet is gone");
            test.assertTrue(!MonsterItems.matches(p, p.getItemBySlot(EquipmentSlot.CHEST), MonsterVaultGear.PURPOSE), "No vault chestplate was issued");
        });
    }

    @GameTest(maxTicks = 200)
    public void fullBackpackNeverLosesVaultGear(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            p.getInventory().setSelectedSlot(0);
            for (int i = 0; i < 36; i++) p.getInventory().setItem(i, MonsterItems.bind(p, new ItemStack(Items.IRON_SWORD), MonsterVaultGear.PURPOSE));
            p.getInventory().setItem(20, MonsterItems.bind(p, new ItemStack(Items.WOODEN_SWORD), MonsterRoles.SPAWN_GEAR));
            MonsterVaultGear.stow(p, MonsterItems.bind(p, new ItemStack(Items.IRON_HELMET), MonsterVaultGear.PURPOSE));
            test.assertTrue(p.getInventory().getItem(20).is(Items.IRON_HELMET), "Vault gear takes the place of free spawn gear");
            MonsterVaultGear.stow(p, MonsterItems.bind(p, new ItemStack(Items.IRON_BOOTS), MonsterVaultGear.PURPOSE));
            var dropped = p.level().getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(4)).stream()
                    .filter(item -> item.getItem().is(Items.IRON_BOOTS)).toList();
            test.assertTrue(dropped.size() == 1 && !MonsterItems.bound(dropped.getFirst().getItem()), "Otherwise it falls as a world item");
            dropped.forEach(ItemEntity::discard);
        });
    }

    private static void zombie(GameTestHelper test, Consumer<ServerPlayer> body) {
        var p = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try { MonsterRoles.select(p, "zombie"); body.accept(p); }
            finally { MonsterRoles.clear(p); MonsterRoleGameTest.remove(p); }
            test.succeed();
        });
    }
    private static void bare(ServerPlayer p) { p.getInventory().clearContent(); }
    private static GearPiece piece(ServerPlayer p, int serial, GearSlot slot, Item item, boolean worn) {
        return new GearPiece(serial, slot, Set.of(MonsterRole.ZOMBIE), MonsterGacha.encode(p.level().registryAccess(), new ItemStack(item)), 0,
                worn ? MonsterWallet.GearState.WORN : MonsterWallet.GearState.CARRIED);
    }
    /** Parks the body as a sortie of {@code tier} and resumes it here, where a sortie outside a round reads tier 1. */
    private static void resume(ServerPlayer p, int tier, List<GearPiece> gear) {
        var body = MonsterParking.decode(p, MonsterParking.capture(p), MonsterRole.ZOMBIE).orElseThrow();
        bare(p);
        MonsterRoles.resume(p, new MonsterParking.Body(body.role(), body.charged(), body.health(), body.absorption(),
                body.selected(), body.items(), body.effects(), tier), new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(), gear, 9, Map.of()), false);
    }
    private static void worn(GameTestHelper test, ServerPlayer p, EquipmentSlot slot, Item item) {
        var stack = p.getItemBySlot(slot);
        test.assertTrue(stack.is(item) && MonsterItems.matches(p, stack, MonsterVaultGear.PURPOSE), slot + " wears " + item + ": " + stack);
    }
    private static int backpack(ServerPlayer p, Item item) {
        int count = 0;
        for (int i = 0; i < 36; i++) if (p.getInventory().getItem(i).is(item)) count += p.getInventory().getItem(i).getCount();
        return count;
    }
}
