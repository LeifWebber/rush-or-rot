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

/**
 * A resumed sortie lands in the vault armour the camp showed on the body, and only that; its spawn gear is issued afresh
 * (docs/plan/悬赏分档与追猎强度.md §5.1). Outside a round a sortie reads one star, whose spawn armour is vanilla's own roll.
 */
public final class MonsterVaultGearGameTest {
    @GameTest(maxTicks = 200)
    public void resumedBodyWearsTheCampsArmor(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            p.setItemSlot(EquipmentSlot.HEAD, MonsterItems.bind(p, new ItemStack(Items.GOLDEN_HELMET), MonsterVaultGear.PURPOSE));
            p.setItemSlot(EquipmentSlot.MAINHAND, MonsterItems.bind(p, new ItemStack(Items.IRON_SWORD), MonsterVaultGear.PURPOSE));
            resume(p, List.of(piece(p, 1, GearSlot.HEAD, Items.IRON_HELMET, true), piece(p, 2, GearSlot.HEAD, Items.CHAINMAIL_HELMET, false),
                    piece(p, 3, GearSlot.LEGS, Items.IRON_LEGGINGS, true), piece(p, 4, GearSlot.FEET, Items.IRON_BOOTS, false),
                    piece(p, 5, GearSlot.MAINHAND, Items.IRON_SHOVEL, false)));
            worn(test, p, EquipmentSlot.HEAD, Items.IRON_HELMET);
            worn(test, p, EquipmentSlot.LEGS, Items.IRON_LEGGINGS);
            worn(test, p, EquipmentSlot.MAINHAND, Items.IRON_SWORD);
            // Spawn gear rolled afresh may wear boots; only vault boots would break the rule.
            test.assertFalse(MonsterItems.matches(p, p.getItemBySlot(EquipmentSlot.FEET), MonsterVaultGear.PURPOSE),
                    "Boots nobody put on are not worn for the monster");
            for (var item : List.of(Items.GOLDEN_HELMET, Items.CHAINMAIL_HELMET, Items.IRON_BOOTS, Items.IRON_SHOVEL))
                test.assertValueEqual(backpack(p, item), 1, "Waits in the backpack: " + item);
        });
    }

    @GameTest(maxTicks = 200)
    public void aResumedSortieLeavesItsParkedSpawnGearBehind(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            for (var slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST))
                p.setItemSlot(slot, MonsterItems.bind(p, new ItemStack(slot == EquipmentSlot.HEAD ? Items.DIAMOND_HELMET : Items.DIAMOND_CHESTPLATE),
                        MonsterRoles.SPAWN_GEAR));
            p.getInventory().setItem(20, MonsterItems.bind(p, new ItemStack(Items.DIAMOND_BOOTS), MonsterRoles.SPAWN_GEAR));
            // No spawn armour this time, so whatever is left of the parked set could only have come back.
            noSpawnArmour(test, p);
            resume(p, List.of(piece(p, 1, GearSlot.HEAD, Items.IRON_HELMET, true)));
            worn(test, p, EquipmentSlot.HEAD, Items.IRON_HELMET);
            for (var item : List.of(Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_BOOTS))
                for (int i = 0; i < p.getInventory().getContainerSize(); i++)
                    test.assertFalse(p.getInventory().getItem(i).is(item), "The parked spawn gear, worn or in the backpack, stays behind: " + item);
            test.assertTrue(!MonsterItems.matches(p, p.getItemBySlot(EquipmentSlot.CHEST), MonsterVaultGear.PURPOSE), "No vault chestplate was issued");
        });
    }

    /** A slot the vault armour takes still gets the spawn piece the stars roll: into the backpack, not worn (§5.1). */
    @GameTest(maxTicks = 200)
    public void spawnArmourWhereVaultArmourIsWornWaitsInTheBackpack(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            spawnHelmet(test, p);
            resume(p, List.of(piece(p, 1, GearSlot.HEAD, Items.IRON_HELMET, true)));
            worn(test, p, EquipmentSlot.HEAD, Items.IRON_HELMET);
            int helmets = 0;
            for (int i = 0; i < 36; i++) {
                var stack = p.getInventory().getItem(i);
                if (MonsterItems.matches(p, stack, MonsterRoles.SPAWN_GEAR) && p.getEquipmentSlotForItem(stack) == EquipmentSlot.HEAD) helmets++;
            }
            test.assertValueEqual(helmets, 1, "The rolled spawn helmet waits in the backpack");
        });
    }

    /** The same with a full backpack: the spawn helmet is simply not issued, and nothing falls to the ground. */
    @GameTest(maxTicks = 200)
    public void spawnArmourWithNoRoomIsNotIssued(GameTestHelper test) {
        zombie(test, p -> {
            bare(p);
            // The parked body fills every backpack and hotbar slot with bound filler, which comes back in place.
            for (int i = 0; i < 36; i++) p.getInventory().setItem(i, MonsterItems.bind(p, new ItemStack(Items.STICK), MonsterVaultGear.PURPOSE));
            spawnHelmet(test, p);
            resume(p, List.of(piece(p, 1, GearSlot.HEAD, Items.IRON_HELMET, true)));
            worn(test, p, EquipmentSlot.HEAD, Items.IRON_HELMET);
            for (int i = 0; i < 36; i++) {
                var stack = p.getInventory().getItem(i);
                test.assertFalse(MonsterItems.matches(p, stack, MonsterRoles.SPAWN_GEAR) && p.getEquipmentSlotForItem(stack) == EquipmentSlot.HEAD,
                        "No room: no spawn helmet in slot " + i);
            }
            test.assertTrue(p.level().getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(4)).stream()
                    .noneMatch(item -> p.getEquipmentSlotForItem(item.getItem()) == EquipmentSlot.HEAD), "Nor does it fall to the ground");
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
    /** Parks the body and resumes it here, where a sortie outside a round reads one star. */
    private static void resume(ServerPlayer p, List<GearPiece> gear) {
        var body = MonsterParking.decode(p, MonsterParking.capture(p), MonsterRole.ZOMBIE).orElseThrow();
        bare(p);
        MonsterRoles.resume(p, new MonsterParking.Body(body.role(), body.charged(), body.health(), body.absorption(),
                body.selected(), body.items(), body.effects(), body.paidAdultEggs()), new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(), gear, 9, Map.of()), false);
    }
    private static void worn(GameTestHelper test, ServerPlayer p, EquipmentSlot slot, Item item) {
        var stack = p.getItemBySlot(slot);
        test.assertTrue(stack.is(item) && MonsterItems.matches(p, stack, MonsterVaultGear.PURPOSE), slot + " wears " + item + ": " + stack);
    }
    /**
     * Seeds the native model's random so the next spawn roll at one star brings a helmet: the roll uses the model's own
     * random ({@link MonsterSpawnEquipment#generate(ServerPlayer, net.minecraft.world.entity.Mob, boolean, int)}), and
     * nothing between here and the roll in {@link MonsterRoles#resume} draws from it.
     */
    private static void spawnHelmet(GameTestHelper test, ServerPlayer p) { seed(test, p, gear -> !gear.get(EquipmentSlot.HEAD).isEmpty()); }

    /** Seeds the native model's random so the next spawn roll at one star brings no armour at all. */
    private static void noSpawnArmour(GameTestHelper test, ServerPlayer p) {
        seed(test, p, gear -> List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET).stream()
                .allMatch(slot -> gear.get(slot).isEmpty()));
    }

    private static void seed(GameTestHelper test, ServerPlayer p, java.util.function.Predicate<Map<EquipmentSlot, ItemStack>> wanted) {
        var random = MonsterRoles.nativeModel(p).getRandom();
        var level = (net.minecraft.server.level.ServerLevel) p.level();
        for (long seed = 0; seed < 10_000; seed++) {
            random.setSeed(seed);
            if (!wanted.test(MonsterSpawnEquipment.generate(level, random, false, 1))) continue;
            random.setSeed(seed);
            return;
        }
        test.fail("No seed rolls the wanted spawn gear");
    }

    /** Vault pieces of {@code item} in the backpack; spawn gear rolled afresh may be the same item. */
    private static int backpack(ServerPlayer p, Item item) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            var stack = p.getInventory().getItem(i);
            if (stack.is(item) && MonsterItems.matches(p, stack, MonsterVaultGear.PURPOSE)) count += stack.getCount();
        }
        return count;
    }
}
