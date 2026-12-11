package dev.rushorrot.revival;

import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.MonsterDimension;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.WitchRecord;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import java.util.ArrayList;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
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
            var life = new Participant(player.getUUID(), "Revived", ParticipantRole.HUMAN_ACTIVE, true, false, 0, 0, 2, 0,
                    MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, HumanThreat.NONE,
                    Map.of(), WitchRecord.NONE.supplied(2, Map.of(ShopOffer.SHIELD, 1, ShopOffer.BREAD, 1, ShopOffer.COAL, 3, ShopOffer.ARROWS, 2, ShopOffer.FLINT_AND_STEEL, 1)));
            var leftovers = new ArrayList<ItemStack>();
            RevivalSupplies.fill(player, life, leftovers);
            test.assertTrue(player.getOffhandItem().is(Items.TORCH) && player.getOffhandItem().getCount() == 3,
                    "The bought shield never replaces what the off hand kept");
            test.assertTrue(leftovers.stream().anyMatch(stack -> stack.is(Items.SHIELD))
                            && leftovers.stream().filter(stack -> stack.is(Items.BREAD)).mapToInt(ItemStack::getCount).sum() == 8
                            && leftovers.stream().filter(stack -> stack.is(Items.COAL)).mapToInt(ItemStack::getCount).sum() == 24
                            && leftovers.stream().filter(stack -> stack.is(Items.ARROW)).mapToInt(ItemStack::getCount).sum() == 16
                            && leftovers.stream().anyMatch(stack -> stack.is(Items.FLINT_AND_STEEL)),
                    "Supplies with no room wait to be set down at the landing: " + leftovers);
            test.assertTrue(player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(4)).isEmpty(),
                    "Nothing spills where the body stands before it lands");
        } finally { MonsterRoleGameTest.remove(player); }
        test.succeed();
    }
}
