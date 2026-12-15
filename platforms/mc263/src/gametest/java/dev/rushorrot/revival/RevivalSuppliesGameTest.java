package dev.rushorrot.revival;

import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import java.util.ArrayList;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Items;

/** Revival supplies join a body that may already hold the kept belongings of its previous life (PR #74 review). */
public final class RevivalSuppliesGameTest {
    @GameTest
    public void suppliesNeverReplaceKeptBelongingsAndOverflowWaitsForTheLanding(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        try {
            // What the previous life kept: a torch in the off hand and a full backpack.
            player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TORCH, 3));
            for (int slot = 0; slot < 36; slot++) player.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            var life = Participant.of(player.getUUID(), "Revived", d -> {
                d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 2;
                d.merchant = MerchantRecord.NONE.supplied(2, Map.of(ShopOffer.SHIELD, 1, ShopOffer.BREAD, 1, ShopOffer.COAL, 3, ShopOffer.ARROWS, 2, ShopOffer.BED, 2));
            });
            var leftovers = new ArrayList<ItemStack>();
            RevivalSupplies.fill(player, life, leftovers);
            test.assertTrue(player.getOffhandItem().is(Items.TORCH) && player.getOffhandItem().getCount() == 3,
                    "The bought shield never replaces what the off hand kept");
            test.assertTrue(leftovers.stream().anyMatch(stack -> stack.is(Items.SHIELD))
                            && leftovers.stream().filter(stack -> stack.is(Items.BREAD)).mapToInt(ItemStack::getCount).sum() == 8
                            && leftovers.stream().filter(stack -> stack.is(Items.COAL)).mapToInt(ItemStack::getCount).sum() == 24
                            && leftovers.stream().filter(stack -> stack.is(Items.ARROW)).mapToInt(ItemStack::getCount).sum() == 16
                            && leftovers.stream().filter(stack -> stack.is(Items.BED.pick(DyeColor.WHITE)) && stack.getCount() == 1).count() == 2,
                    "Supplies with no room wait to be set down at the landing: " + leftovers);
            test.assertTrue(player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(4)).isEmpty(),
                    "Nothing spills where the body stands before it lands");
        } finally { MonsterRoleGameTest.remove(player); }
        test.succeed();
    }

    /** docs/plan/复生补给解锁与商人对话.md 1.3: armour goes on where its slot is free, beds come one per purchase. */
    @GameTest
    public void armourIsWornWhereItsSlotIsFreeAndEachBedIsABedOfItsOwn(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        try {
            // The previous life kept a leather cap on.
            player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            var life = Participant.of(player.getUUID(), "Revived", d -> {
                d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 2;
                d.merchant = MerchantRecord.NONE.supplied(2, Map.of(ShopOffer.IRON_HELMET, 1, ShopOffer.DIAMOND_CHESTPLATE, 1,
                        ShopOffer.GOLDEN_HELMET, 1, ShopOffer.IRON_BOOTS, 1, ShopOffer.BED, 3, ShopOffer.STRONGHOLD_COMPASS, 1));
            });
            var leftovers = new ArrayList<ItemStack>();
            RevivalSupplies.fill(player, life, leftovers);
            test.assertTrue(leftovers.isEmpty(), "Everything finds room: " + leftovers);
            test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.LEATHER_HELMET), "A worn piece is never replaced");
            test.assertTrue(player.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE), "The chestplate is put on");
            test.assertTrue(player.getItemBySlot(EquipmentSlot.FEET).is(Items.IRON_BOOTS), "So are the boots");
            var inventory = player.getInventory();
            var backpack = java.util.stream.IntStream.range(0, 36).mapToObj(inventory::getItem).filter(stack -> !stack.isEmpty()).toList();
            test.assertTrue(backpack.stream().filter(stack -> stack.is(Items.IRON_HELMET)).count() == 1
                    && backpack.stream().filter(stack -> stack.is(Items.GOLDEN_HELMET)).count() == 1,
                    "Both helmets wait in the backpack: " + backpack);
            test.assertValueEqual(backpack.stream().filter(stack -> stack.is(Items.BED.pick(DyeColor.WHITE)) && stack.getCount() == 1).count(),
                    3L, "Three purchases, three white beds");
            test.assertTrue(backpack.stream().noneMatch(stack -> stack.is(Items.COMPASS)),
                    "The 要塞指针 is the hotbar's, after the 遗落之地 (StrongholdCompass.give)");
        } finally { MonsterRoleGameTest.remove(player); }
        test.succeed();
    }
}
