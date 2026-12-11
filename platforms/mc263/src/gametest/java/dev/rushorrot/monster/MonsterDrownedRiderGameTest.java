package dev.rushorrot.monster;

import dev.rushorrot.gametest.MonsterRoleGameTest;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.hunt.SafeDeployment;
import dev.rushorrot.monster.MonsterHabitat.Travel;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.nautilus.ZombieNautilus;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** The drowned rider of docs/plan/溺尸骑兵.md: trigger, retrack, its zombie nautilus and its squad eggs; in-process. */
public final class MonsterDrownedRiderGameTest {
    @GameTest(maxTicks = 200)
    public void aQuarryUnderSailMakesAZombieRiseAsADrownedRiderOnItsOwnNautilus(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var skeleton = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, skeleton));
        test.startSequence().thenExecute(() -> {
            test.assertTrue(MonsterRoles.deploy(p, "zombie", true, Travel.SAILING), "The zombie lands turned");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED_RIDER, "as a drowned rider");
            test.assertValueEqual(MonsterRoles.nativeModel(p).getType(), EntityTypes.DROWNED, "Its body is a drowned's");
            var trident = p.getMainHandItem();
            test.assertTrue(trident.is(Items.TRIDENT) && MonsterItems.matches(p, trident, MonsterRoles.SEA_TRIDENT),
                    "It holds the drowned's own bound trident: " + trident);
            var mount = nautilus(test, p);
            test.assertTrue(mount.isTame() && mount.isSaddled() && !mount.isBaby(), "grown, tamed and saddled");
            test.assertTrue(mount.isOwnedBy(p), "Owned by its rider, so it stays tame when loaded again");
            test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(mount)) && MonsterMounts.isMount(mount), "and the sortie's own");
            test.assertTrue(mount.isPersistenceRequired(), "It never despawns");
            test.assertValueEqual(mount.getMaxHealth(), 15F, "Native health");

            MonsterRoles.deploy(skeleton, "skeleton", true, Travel.SAILING);
            test.assertTrue(MonsterRoles.currentForm(skeleton).mount() == null && MonsterMounts.mount(skeleton) == null,
                    "A skeleton has no nautilus to ride");
        }).thenWaitUntil(() -> test.assertTrue(p.getVehicle() == MonsterMounts.mount(p), "The rider sits on its nautilus"))
        .thenExecute(() -> {
            test.assertTrue(MonsterMounts.mount(p).getControllingPassenger() == p, "A saddled nautilus is the rider's to steer");
            // Saved and loaded again, as an unloaded chunk or a trip across dimensions does (TamableAnimal.readAdditionalSaveData).
            var mount = nautilus(test, p);
            var output = net.minecraft.world.level.storage.TagValueOutput.createWithoutContext(net.minecraft.util.ProblemReporter.DISCARDING);
            mount.saveWithoutId(output);
            var copy = EntityTypes.ZOMBIE_NAUTILUS.create(mount.level(), net.minecraft.world.entity.EntitySpawnReason.LOAD);
            copy.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING,
                    mount.level().registryAccess(), output.buildResult()));
            test.assertTrue(copy.isTame() && copy.isSaddled(), "Loaded again, the nautilus is still tamed and saddled");
            copy.discard();
            MonsterRoles.clear(p);
            MonsterRoles.deploy(p, "zombie", true, Travel.AFOOT);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED, "A swimmer or a slow boat meets a plain drowned");
            test.assertTrue(MonsterMounts.mount(p) == null, "with no nautilus");
            MonsterRoles.clear(p);
            MonsterRoles.deploy(p, "zombie", false, Travel.SAILING);
            // The arena's biome may make it a husk; what matters is that it lands on foot.
            test.assertTrue(MonsterRoles.currentForm(p).mount() == null && MonsterMounts.mount(p) == null,
                    "Only a landing under water makes a rider: " + MonsterRoles.currentForm(p));
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void nobodyButItsRiderClimbsOnOrOpensItsNautilus(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human));
        test.startSequence().thenExecute(() -> MonsterRoles.deploy(p, "zombie", true, Travel.SAILING))
        .thenWaitUntil(() -> test.assertTrue(p.getVehicle() == MonsterMounts.mount(p), "on its nautilus")).thenExecute(() -> {
            var mount = nautilus(test, p);
            human.teleportTo(mount.getX() + 1.5, mount.getY(), mount.getZ());
            p.stopRiding();
            for (var item : List.of(ItemStack.EMPTY, new ItemStack(Items.SHEARS), new ItemStack(Items.LEAD),
                    new ItemStack(Items.PUFFERFISH), new ItemStack(Items.COD))) {
                human.setItemInHand(InteractionHand.MAIN_HAND, item.copy());
                test.assertValueEqual(use(human, mount), InteractionResult.FAIL, "A human's right-click is refused: " + item);
            }
            test.assertFalse(human.isPassenger() || mount.isLeashed(), "No human climbs on or leashes it");
            test.assertTrue(mount.isSaddled(), "nor unsaddles it");
            mount.openCustomInventoryScreen(human);
            test.assertTrue(human.containerMenu == human.inventoryMenu, "Its inventory never opens to a human");
            test.assertValueEqual(use(p, mount), InteractionResult.SUCCESS, "Its rider climbs back on");
            test.assertTrue(p.getVehicle() == mount, "and sits on it again");
            mount.openCustomInventoryScreen(p);
            test.assertTrue(p.containerMenu == p.inventoryMenu && mount.isSaddled(), "Nor to its rider: the saddle stays on");

            mount.hurtServer((ServerLevel) mount.level(), human.damageSources().playerAttack(human), 1000);
            test.assertFalse(mount.isAlive(), "A human may strike the nautilus down");
            for (var item : mount.level().getEntitiesOfClass(ItemEntity.class, mount.getBoundingBox().inflate(4)))
                test.assertFalse(item.getItem().is(Items.SADDLE), "Its saddle is no prize");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED_RIDER, "Unseated it is still a drowned rider");
            test.assertValueEqual(count(p, MonsterRoles.SEA_TRIDENT), 1, "with its trident");
            test.assertFalse(MonsterRoles.settle(p, true, Travel.SAILING), "A retrack after a quarry still under sail keeps the rider");
            test.assertTrue(MonsterMounts.mount(p) == null, "but a dead nautilus is never replaced");
        }).thenSucceed();
    }

    /** A retrack's landing is judged as a sortie's (2026-12-11): the sea makes a drowned, and the shore takes it back. */
    @GameTest(maxTicks = 200)
    public void aRetrackLandsAsASortieWouldAtSeaAndAshore(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        var mounts = new ArrayList<Entity>();
        test.startSequence().thenExecute(() -> {
            MonsterRoles.select(p, "zombie");
            test.assertTrue(MonsterRoles.settle(p, true, Travel.AFOOT), "A zombie retracked into water beside a slow boat turns");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED, "into a drowned at once");
            test.assertTrue(MonsterItems.matches(p, p.getMainHandItem(), MonsterRoles.SEA_TRIDENT), "with its trident in hand");
            eggs(p, 3, 1);
            test.assertTrue(MonsterRoles.settle(p, true, Travel.SAILING), "A drowned retracked onto a quarry under sail turns");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED_RIDER, "into a drowned rider");
            mounts.add(nautilus(test, p));
            test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), 2, "Three own adult eggs make two rider eggs");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 0, "and leave no adult egg");
            test.assertValueEqual(count(p, MonsterCompanions.BABY_EGG), 1, "The baby egg stays");
            for (var stack : stacks(p)) if (MonsterItems.matches(p, stack, MonsterCompanions.HORSEMAN_EGG)) {
                test.assertTrue(stack.is(Items.ZOMBIE_NAUTILUS_SPAWN_EGG), "A rider egg looks like a zombie nautilus's");
                test.assertValueEqual(stack.getHoverName().getString(), "溺尸骑兵", "and is called 溺尸骑兵");
            }
        }).thenWaitUntil(() -> test.assertTrue(p.getVehicle() == MonsterMounts.mount(p), "on its nautilus")).thenExecute(() -> {
            test.assertTrue(MonsterRoles.settle(p, true, Travel.AFOOT), "A retrack under water beside a slow boat turns the rider");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED, "into a drowned on foot");
            test.assertTrue(mounts.getFirst().isRemoved() && MonsterMounts.mount(p) == null, "Its nautilus is gone at once");
            test.assertFalse(p.isPassenger(), "and the drowned is on its own");
            test.assertValueEqual(count(p, MonsterRoles.SEA_TRIDENT), 1, "It keeps the one trident");
            test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), 0, "No rider egg is left");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 2, "Each turns back into one adult egg");

            // The GameTest world is all desert: ashore under the open sky the zombie it is again lands as a husk.
            var ashore = MonsterHabitat.sortie(MonsterForm.ZOMBIE,
                    MonsterHabitat.at((ServerLevel) p.level(), p.blockPosition(), false, Travel.AFOOT));
            test.assertTrue(MonsterRoles.settle(p, false, Travel.AFOOT), "A retrack ashore turns the drowned");
            test.assertValueEqual(MonsterRoles.currentForm(p), ashore, "into what the shore makes of a zombie, no drowned");
            test.assertValueEqual(count(p, MonsterRoles.SEA_TRIDENT), 0, "Its trident is taken back");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 2, "Its eggs stay");
            test.assertValueEqual(count(p, MonsterCompanions.BABY_EGG), 1, "every one of them");
            for (var stack : stacks(p)) if (MonsterItems.matches(p, stack, MonsterCompanions.ADULT_EGG))
                test.assertTrue(stack.is(ashore.egg), "hatching its own species: " + stack);

            MonsterRoles.clear(p);
            MonsterRoles.select(p, "zombie");
            // The GameTest world is all desert (WorldPresets.FLAT_ALL_DIMENSIONS), where a zombie after a rider under the
            // open sky rides as a husk horseman: plains round the actor's own arena, painted back at the end.
            var level = test.getLevel();
            var from = p.blockPosition().offset(-8, -8, -8); var to = p.blockPosition().offset(8, 8, 8);
            var original = level.getBiome(p.blockPosition());
            TestTeardown.atEnd(test, () -> net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, original));
            net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, level.registryAccess()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
            test.assertTrue(MonsterRoles.settle(p, false, Travel.RIDING), "A zombie horseman first");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "on plains");
            test.assertTrue(MonsterRoles.settle(p, true, Travel.SAILING), "then out at sea after a quarry under sail");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED_RIDER, "it leaves its horse for a nautilus");
            test.assertValueEqual(MonsterMounts.mount(p).getType(), EntityTypes.ZOMBIE_NAUTILUS, "Its mount is a nautilus now");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aRiderEggLetsOutATridentArmedDrownedOnAZombieNautilusBothCompanions(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human));
        test.startSequence().thenExecute(() -> {
            MonsterRoles.select(p, "zombie");
            p.getInventory().setSelectedSlot(8);
            p.getInventory().setItem(8, MonsterCompanions.horsemanEgg(p, MonsterForm.DROWNED_RIDER).copyWithCount(2));
            p.setYRot(0); p.setXRot(60);
            var floor = p.blockPosition().below().offset(0, 0, 2);
            var hit = new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false);
            test.assertTrue(MonsterCompanions.useOn(p, InteractionHand.MAIN_HAND, hit), "The rider egg hatches");
            test.assertValueEqual(p.getMainHandItem().getCount(), 1, "One egg is spent");
            var nautili = p.level().getEntitiesOfClass(ZombieNautilus.class, p.getBoundingBox().inflate(8),
                    mob -> p.getUUID().equals(MonsterCompanions.owner(mob)));
            test.assertValueEqual(nautili.size(), 1, "A zombie nautilus comes out, the owner's companion");
            var mount = nautili.getFirst();
            test.assertFalse(MonsterMounts.isMount(mount), "It is a companion, not the monster's own mount");
            test.assertFalse(mount.isTame() || mount.isSaddled(), "untamed and unsaddled, as a native one");
            test.assertTrue(mount.getFirstPassenger() instanceof Drowned, "carrying a drowned");
            var rider = (Drowned) mount.getFirstPassenger();
            test.assertTrue(!rider.isBaby() && rider.getMainHandItem().is(Items.TRIDENT), "a grown drowned with a trident");
            test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(rider)), "also the owner's companion");
            human.teleportTo(mount.getX() + 1.5, mount.getY(), mount.getZ());
            human.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.PUFFERFISH));
            test.assertValueEqual(use(human, mount), InteractionResult.FAIL, "A human cannot tame a monster's nautilus");
            MonsterRoles.clear(p);
            test.assertFalse(mount.isAlive() || rider.isAlive(), "Both leave with the sortie");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void theNautilusLeavesWithItsSortie(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            MonsterRoles.deploy(p, "zombie", true, Travel.SAILING);
            var mount = nautilus(test, p);
            MonsterRoles.clear(p);
            test.assertFalse(mount.isAlive() || MonsterMounts.mount(p) != null, "The end of the sortie takes the nautilus");
            for (var item : mount.level().getEntitiesOfClass(ItemEntity.class, mount.getBoundingBox().inflate(4)))
                test.assertFalse(item.getItem().is(Items.SADDLE), "The vanished nautilus dropped nothing");
            test.assertValueEqual(SafeDeployment.Quarry.afloat(Vec3.ZERO, new Vec3(8, 0, 0), true).travel(), Travel.SAILING,
                    "Aboard at full speed is under sail");
            test.assertValueEqual(SafeDeployment.Quarry.afloat(Vec3.ZERO, new Vec3(1.5, 0, 0), true).travel(), Travel.AFOOT,
                    "a slow boat is not");
            test.assertValueEqual(SafeDeployment.Quarry.afloat(Vec3.ZERO, new Vec3(8, 0, 0), false).travel(), Travel.AFOOT,
                    "nor is a swimmer, however fast");
        }).thenSucceed();
    }

    // --- fixtures ---

    private static ZombieNautilus nautilus(GameTestHelper test, ServerPlayer p) {
        var mount = MonsterMounts.mount(p) instanceof ZombieNautilus nautilus ? nautilus : null;
        test.assertTrue(mount != null, "Its own zombie nautilus comes out under it");
        return mount;
    }

    private static InteractionResult use(ServerPlayer player, Entity target) {
        return UseEntityCallback.EVENT.invoker().interact(player, player.level(), InteractionHand.MAIN_HAND, target, null);
    }

    /** Replaces every egg the body carries with {@code adult} adult and {@code baby} baby eggs of its own species. */
    private static void eggs(ServerPlayer p, int adult, int baby) {
        var inventory = p.getInventory();
        var form = MonsterRoles.currentForm(p);
        for (int i = 0; i < inventory.getContainerSize(); i++)
            if (MonsterCompanions.ownEgg(p, inventory.getItem(i))) inventory.setItem(i, ItemStack.EMPTY);
        if (baby > 0) inventory.setItem(1, MonsterCompanions.egg(p, true, form).copyWithCount(baby));
        if (adult > 0) inventory.setItem(2, MonsterCompanions.egg(p, false, form).copyWithCount(adult));
    }

    private static List<ItemStack> stacks(ServerPlayer p) {
        var all = new ArrayList<ItemStack>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) all.add(p.getInventory().getItem(i));
        all.add(p.containerMenu.getCarried());
        return all;
    }

    private static int count(ServerPlayer p, String purpose) {
        int count = 0;
        for (var stack : stacks(p)) if (MonsterItems.matches(p, stack, purpose)) count += stack.getCount();
        return count;
    }

    private static void remove(ServerPlayer... players) { for (var player : players) MonsterRoleGameTest.remove(player); }
}
