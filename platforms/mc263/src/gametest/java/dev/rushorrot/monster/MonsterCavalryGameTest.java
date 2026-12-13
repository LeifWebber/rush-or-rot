package dev.rushorrot.monster;

import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.hunt.SafeDeployment;
import dev.rushorrot.gametest.TestParticipants;
import java.util.*;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.commands.FillBiomeCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.camel.CamelHusk;
import net.minecraft.world.entity.animal.equine.ZombieHorse;
import net.minecraft.world.entity.monster.skeleton.Parched;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** The horsemen of docs/plan/骑兵形态.md: trigger, retrack, mounts, gear and horseman eggs; in-process, the quarry's horse real. */
public final class MonsterCavalryGameTest {
    @GameTest(maxTicks = 200)
    public void aMountedQuarryMakesZombiesAndSkeletonsLandAsHorsemenOnTheirOwnMounts(GameTestHelper test) {
        var zombie = MonsterRoleGameTest.actor(test);
        var skeleton = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var steed = new ArrayList<Entity>();
        TestTeardown.atEnd(test, () -> { steed.forEach(Entity::discard); remove(zombie, skeleton, human); });
        test.startSequence().thenExecute(() -> {
            plains(test, zombie);
            steed.add(ride(human, human.position()));
            test.assertTrue(SafeDeployment.riding(human), "A quarry on a live horse on land rides");
            test.assertTrue(MonsterRoles.deploy(zombie, "zombie", false, SafeDeployment.travel(human)), "The zombie lands turned");
            test.assertValueEqual(MonsterRoles.currentForm(zombie), MonsterForm.ZOMBIE_HORSEMAN, "as a zombie horseman");
            test.assertValueEqual(MonsterRoles.nativeModel(zombie).getType(), EntityTypes.ZOMBIE, "Its body is a zombie's");
            var spear = zombie.getMainHandItem();
            test.assertTrue(spear.is(Items.IRON_SPEAR) && MonsterItems.matches(zombie, spear, MonsterRoles.HORSEMAN_SPEAR),
                    "It holds its bound iron spear: " + spear);
            test.assertTrue(spear.has(DataComponents.UNBREAKABLE) && !spear.isDamageableItem(), "The spear never wears out");
            assertMount(test, zombie, EntityTypes.ZOMBIE_HORSE, 25);

            long boltsBefore = bolts(skeleton).size();
            test.assertTrue(MonsterRoles.deploy(skeleton, "skeleton", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "The skeleton lands turned");
            test.assertValueEqual(MonsterRoles.currentForm(skeleton), MonsterForm.SKELETON_HORSEMAN, "as a skeleton horseman");
            test.assertValueEqual(MonsterRoles.nativeModel(skeleton).getType(), EntityTypes.SKELETON, "Its body is a skeleton's");
            var helmet = skeleton.getItemBySlot(EquipmentSlot.HEAD);
            // A skeleton may land in a helmet of its own (random spawn armour); like the skeleton trap's rider, it keeps that.
            if (MonsterItems.matches(skeleton, helmet, MonsterRoles.SPAWN_GEAR)) {
                test.assertValueEqual(count(skeleton, MonsterRoles.HORSEMAN_HELMET), 0, "A head already covered takes no second helmet");
            } else {
                test.assertTrue(helmet.is(Items.IRON_HELMET) && MonsterItems.matches(skeleton, helmet, MonsterRoles.HORSEMAN_HELMET),
                        "A bare head takes the bound iron helmet: " + helmet);
                test.assertTrue(helmet.has(DataComponents.UNBREAKABLE), "The helmet never wears out");
            }
            var mount = assertMount(test, skeleton, EntityTypes.SKELETON_HORSE, 15);
            test.assertValueEqual(mount.getAttributeBaseValue(Attributes.MOVEMENT_SPEED), (double) 0.2F, "A skeleton horse's native speed");
            test.assertTrue(bolts(skeleton).size() > boltsBefore, "A lightning bolt strikes where the skeleton horseman lands");
        }).thenWaitUntil(() -> {
            assertSeated(test, zombie, "The zombie horseman sits on its mount");
            assertSeated(test, skeleton, "The skeleton horseman sits on its mount");
        }).thenIdle(10).thenExecute(() -> {
            test.assertValueEqual(skeleton.getHealth(), skeleton.getMaxHealth(), "The landing's bolt hurts no one");
            test.assertFalse(skeleton.isOnFire(), "and sets no one alight");
            var mount = MonsterMounts.mount(skeleton);
            test.assertValueEqual(mount.getHealth(), mount.getMaxHealth(), "not even its own horse");
            for (var pos : BlockPos.betweenClosed(skeleton.blockPosition().offset(-2, -1, -2), skeleton.blockPosition().offset(2, 2, 2)))
                test.assertFalse(skeleton.level().getBlockState(pos).is(Blocks.FIRE), "No fire around the landing: " + pos);
            test.assertTrue(MonsterMounts.mount(skeleton).getControllingPassenger() == skeleton, "A saddled horse is the rider's to steer");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void noHorsemanWithoutALiveMountOnLandNorUnderWaterInTheNetherOrForACreeper(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var vehicles = new ArrayList<Entity>();
        TestTeardown.atEnd(test, () -> { vehicles.forEach(Entity::discard); remove(p, human); });
        var overworld = p.level(); var position = p.position();
        test.startSequence().thenExecute(() -> {
            test.assertFalse(SafeDeployment.riding(human), "A quarry on foot rides nothing");
            MonsterRoles.deploy(p, "zombie", false, SafeDeployment.travel(human));
            test.assertTrue(MonsterRoles.currentForm(p).mount() == null && MonsterMounts.mount(p) == null, "On foot: no horseman");

            var boat = EntityTypes.OAK_BOAT.create(human.level(), EntitySpawnReason.COMMAND);
            boat.snapTo(human.position()); human.level().addFreshEntity(boat); vehicles.add(boat);
            human.startRiding(boat, true, true);
            test.assertTrue(human.getVehicle() == boat && !SafeDeployment.riding(human), "A boat is no live mount");

            MonsterRoles.clear(p);
            MonsterRoles.deploy(p, "zombie", true, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED, "Under water a drowned rises, not a horseman");
            test.assertTrue(MonsterMounts.mount(p) == null, "and no horse comes out");

            MonsterRoles.clear(p);
            MonsterRoles.deploy(p, "creeper", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.CREEPER, "A creeper has no mount");
            test.assertTrue(MonsterMounts.mount(p) == null, "and gets none");

            MonsterRoles.clear(p);
            MonsterRoles.select(p, "zombie");
            p.teleportTo(overworld.getServer().getLevel(Level.NETHER), .5, 150, .5, Set.of(), 0, 0, true);
            MonsterRoles.tick(overworld.getServer());
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A zombie landing in the nether turns");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIFIED_PIGLIN, "into a zombified piglin on foot, quarry mounted or not");
            MonsterRoles.select(p, "skeleton");
            test.assertFalse(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A skeleton landing in the nether stays one");
            test.assertTrue(MonsterMounts.mount(p) == null, "No horse in the nether");
            p.teleportTo(overworld, position.x, position.y, position.z, Set.of(), 0, 0, true);
            MonsterRoles.tick(overworld.getServer());
        }).thenSucceed();
    }

    /** The biome is repainted only around this actor's own arena and painted back at the end ({@link #desert}). */
    @GameTest(maxTicks = 200)
    public void theOpenDesertMakesAHuskHorsemanAndStillASkeletonHorseman(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.AFOOT);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK, "On foot the desert gives a husk");
            MonsterRoles.clear(p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "Mounted, a husk horseman before the husk");
            MonsterRoles.clear(p);
            MonsterRoles.deploy(p, "skeleton", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.SKELETON_HORSEMAN, "A skeleton horseman before the parched");
        }).thenSucceed();
    }

    /** A retrack's landing is judged as a sortie's (2026-12-11): whatever the body was, the quarry's mount decides. */
    @GameTest(maxTicks = 300)
    public void aRetrackJudgesEveryBodyAfreshAndBringsALiveMountAlong(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var husk = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, husk));
        var first = new UUID[1];
        test.startSequence().thenExecute(() -> {
            plains(test, p); plains(test, husk);
            MonsterRoles.select(p, "zombie");
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A zombie retracked onto a mounted quarry turns");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "into a zombie horseman");
            first[0] = MonsterMounts.mount(p).getUUID();

            MonsterRoles.select(husk, "zombie");
            MonsterRoles.convert(husk, MonsterForm.HUSK);
            test.assertTrue(MonsterRoles.settle(husk, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A husk retracked onto a mounted quarry turns");
            test.assertValueEqual(MonsterRoles.currentForm(husk), MonsterForm.ZOMBIE_HORSEMAN, "into the zombie horseman the plains make of it");
            test.assertTrue(MonsterMounts.mount(husk) != null, "on a horse of its own");
        }).thenWaitUntil(() -> assertSeated(test, p, "The new horseman sits on its mount"))
        .thenExecute(() -> {
            var away = p.position().add(0, 0, 6);
            p.teleportTo(p.level(), away.x, away.y, away.z, Set.of(), 0, 0, true);
            test.assertFalse(p.isPassenger(), "A retrack's teleport throws the rider off");
            test.assertFalse(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A horseman retracked onto a quarry still riding stays one");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "a horseman");
            var mount = MonsterMounts.mount(p);
            test.assertTrue(mount != null && mount.getUUID().equals(first[0]), "Its own mount, not a second one");
            test.assertTrue(mount.distanceTo(p) < 1, "The mount came along to the landing");
        }).thenWaitUntil(() -> test.assertTrue(p.getVehicle() != null && p.getVehicle().getUUID().equals(first[0]),
                "and the horseman is back in the saddle")).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.AFOOT), "A horseman retracked onto a quarry on foot turns");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE, "into a zombie again");
            test.assertTrue(mount.isRemoved() && MonsterMounts.mount(p) == null, "Its mount is gone at once");
            test.assertFalse(p.isPassenger(), "and the zombie is on its own");
            test.assertValueEqual(count(p, MonsterRoles.HORSEMAN_SPEAR), 0, "Its spear is taken back");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 300)
    public void aZombieHorsemansSpearChargeUnhorsesARidingHuman(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var steed = new ArrayList<Entity>();
        var combat = new MonsterCombatRuntime.Scope[1];
        TestTeardown.atEnd(test, () -> {
            if (combat[0] != null) combat[0].close();
            steed.forEach(Entity::discard); remove(p, human);
        });
        // Past the actors' spawn invulnerability, as MonsterNativeWeaponsGameTest waits.
        test.startSequence().thenIdle(80).thenExecute(() -> {
            plains(test, p);
            combat[0] = formalCombat(p, human);
            p.setYRot(0); p.setXRot(0);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "A zombie horseman");
            // Out of reach while the spear winds up: KineticWeapon.damageEntities remembers every entity its first
            // scan past the delay finds (rememberStabbedEntity) before testing any condition, and the server's own
            // tick runs that scan with no known speed, which would spend the human's contact cooldown on nothing.
            steed.add(ride(human, p.position().add(6, 0, 0)));
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            // Turned east after landing: the native model's scan must follow the rider's head, not its landing yaw.
            mount.setYRot(-90); p.setYRot(-90); p.setYHeadRot(-90); p.setXRot(0);
            test.assertTrue(MonsterItems.matches(p, p.getMainHandItem(), MonsterRoles.HORSEMAN_SPEAR), "spear in hand");
            test.assertTrue(MonsterNativeWeapons.startUse(p, InteractionHand.MAIN_HAND), "The spear charges from the saddle");
        }).thenIdle(13).thenExecute(() -> {
            var horse = steed.getFirst();
            horse.snapTo(MonsterMounts.mount(p).position().add(2, 0, 0));
            horse.positionRider(human);
            // What the rider's client reports for a steered horse (ServerGamePacketListenerImpl.handleMoveVehicle): 12 blocks a second.
            var gallop = new Vec3(.6, 0, 0);
            p.setKnownMovement(gallop);
            test.assertValueEqual(p.getKnownSpeed(), gallop, "Steering its horse, the rider's known speed is the horse's");
            test.assertTrue(human.isPassenger(), "The human still rides");
            float mountHealth = MonsterMounts.mount(p).getHealth();
            MonsterNativeWeapons.tick(p);
            test.assertFalse(human.isPassenger(), "The charge unhorses the riding human");
            test.assertValueEqual(MonsterMounts.mount(p).getHealth(), mountHealth, "The spear spares the horseman's own mount");
            assertSeated(test, p, "and the horseman keeps its seat");
            p.releaseUsingItem();
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void leavingTheHorsemanFormSendsTheMountAwayAndTakesItsGearAndEggsBack(GameTestHelper test) {
        var zombie = MonsterRoleGameTest.actor(test);
        var skeleton = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(zombie, skeleton));
        test.startSequence().thenExecute(() -> {
            MonsterRoles.deploy(zombie, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            MonsterRoles.deploy(skeleton, "skeleton", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
        }).thenWaitUntil(() -> {
            assertSeated(test, zombie, "The zombie horseman rides");
            assertSeated(test, skeleton, "The skeleton horseman rides");
        }).thenExecute(() -> {
            var horse = MonsterMounts.mount(zombie);
            var inventory = zombie.getInventory();
            inventory.setItem(10, MonsterCompanions.horsemanEgg(zombie, MonsterForm.ZOMBIE_HORSEMAN).copyWithCount(2));
            inventory.setItem(11, MonsterCompanions.egg(zombie, false, MonsterForm.ZOMBIE_HORSEMAN).copyWithCount(3));
            zombie.inventoryMenu.slots.get(1).set(MonsterCompanions.horsemanEgg(zombie, MonsterForm.ZOMBIE_HORSEMAN));
            zombie.containerMenu.setCarried(MonsterCompanions.horsemanEgg(zombie, MonsterForm.ZOMBIE_HORSEMAN));
            MonsterRoles.convert(zombie, MonsterForm.DROWNED);
            test.assertValueEqual(MonsterRoles.currentForm(zombie), MonsterForm.DROWNED, "Soaked, the horseman turns drowned");
            test.assertTrue(horse.isRemoved() && MonsterMounts.mount(zombie) == null, "Its mount is gone at once");
            test.assertFalse(zombie.isPassenger(), "and the drowned stands on its own feet");
            test.assertValueEqual(count(zombie, MonsterRoles.HORSEMAN_SPEAR), 0, "The spear stays with the horseman");
            test.assertValueEqual(count(zombie, MonsterRoles.SEA_TRIDENT), 1, "The drowned takes its trident");
            test.assertValueEqual(count(zombie, MonsterCompanions.HORSEMAN_EGG), 0, "No horseman egg is left");
            test.assertValueEqual(count(zombie, MonsterCompanions.ADULT_EGG), 2 + 3 + 1 + 1, "Each turns back into one adult egg");
            for (var stack : stacks(zombie)) if (MonsterItems.matches(zombie, stack, MonsterCompanions.ADULT_EGG))
                test.assertTrue(stack.is(Items.DROWNED_SPAWN_EGG), "and hatches drowned: " + stack);

            var skeletonHorse = MonsterMounts.mount(skeleton);
            MonsterRoles.convert(skeleton, MonsterForm.STRAY);
            test.assertTrue(skeletonHorse.isRemoved() && MonsterMounts.mount(skeleton) == null, "A skeleton horseman turned stray loses its mount");
            test.assertValueEqual(count(skeleton, MonsterRoles.HORSEMAN_HELMET), 0, "and gives its helmet back");
            // A skeleton may have landed in a helmet of its own (random spawn armour); only the horseman's one must be gone.
            test.assertFalse(MonsterItems.matches(skeleton, skeleton.getItemBySlot(EquipmentSlot.HEAD), MonsterRoles.HORSEMAN_HELMET), "Its head no longer wears the horseman's helmet");
            for (var item : skeleton.level().getEntitiesOfClass(ItemEntity.class, skeleton.getBoundingBox().inflate(4)))
                test.assertFalse(item.getItem().is(Items.SADDLE), "The vanished mount dropped nothing");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void nobodyButItsRiderClimbsOnOrOpensAMonstersHorse(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var other = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human, other));
        test.startSequence().thenExecute(() -> {
            plains(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            MonsterRoles.select(other, "zombie");
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = (AbstractHorse) MonsterMounts.mount(p);
            test.assertTrue(mount.isTamed() && mount.isSaddled(), "Tamed and saddled");
            human.teleportTo(mount.getX() + 1.5, mount.getY(), mount.getZ());
            other.teleportTo(mount.getX() - 1.5, mount.getY(), mount.getZ());
            p.stopRiding();
            for (var item : List.of(ItemStack.EMPTY, new ItemStack(Items.SHEARS), new ItemStack(Items.LEAD), new ItemStack(Items.GOLDEN_CARROT))) {
                human.setItemInHand(InteractionHand.MAIN_HAND, item.copy());
                test.assertValueEqual(use(human, mount), InteractionResult.FAIL, "A human's right-click is refused: " + item);
            }
            test.assertFalse(human.isPassenger() || mount.isLeashed(), "No human climbs on or leashes it");
            test.assertTrue(mount.isSaddled(), "nor unsaddles it");
            test.assertValueEqual(use(other, mount), InteractionResult.FAIL, "Another monster's right-click is refused");
            test.assertFalse(other.isPassenger(), "No other monster climbs on");
            mount.openCustomInventoryScreen(human);
            test.assertTrue(human.containerMenu == human.inventoryMenu, "Its inventory never opens to a human");
            test.assertValueEqual(use(p, mount), InteractionResult.SUCCESS, "Its rider climbs back on");
            test.assertTrue(p.getVehicle() == mount, "and sits on it again");
            // OPEN_INVENTORY from the saddle (ServerGamePacketListenerImpl.handlePlayerCommand).
            mount.openCustomInventoryScreen(p);
            test.assertTrue(p.containerMenu == p.inventoryMenu && mount.isSaddled(), "Nor to its rider: the saddle stays on");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aSlainMountLeavesAHorsemanWithItsSpearAndNoSaddle(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human));
        test.startSequence().thenExecute(() -> { plains(test, p); MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING); })
        .thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            human.teleportTo(mount.getX() + 1.5, mount.getY(), mount.getZ());
            mount.hurtServer((ServerLevel) mount.level(), human.damageSources().playerAttack(human), 1000);
            test.assertFalse(mount.isAlive(), "A human may strike the mount down");
            for (var item : mount.level().getEntitiesOfClass(ItemEntity.class, mount.getBoundingBox().inflate(4)))
                test.assertFalse(item.getItem().is(Items.SADDLE), "Its saddle is no prize");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "On foot it is still a horseman");
            test.assertValueEqual(count(p, MonsterRoles.HORSEMAN_SPEAR), 1, "with its spear");
            test.assertFalse(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A retrack after a quarry still riding keeps the horseman");
            test.assertTrue(MonsterMounts.mount(p) == null, "but a dead mount is never replaced");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void theMountLeavesWithItsSortie(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        var mounts = new ArrayList<net.minecraft.world.entity.Mob>();
        Runnable landed = () -> {
            var mount = MonsterMounts.mount(p);
            // On the test's first tick the arena may not track entities yet; the mount must be found all the same.
            test.assertTrue(mount != null && mount.isAlive(), "A mounted landing brings a live mount");
            mounts.add(mount);
        };
        test.startSequence().thenExecute(() -> {
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            landed.run();
            MonsterRoles.clear(p);
            test.assertFalse(mounts.getLast().isAlive() || MonsterMounts.mount(p) != null, "The end of the sortie takes the mount");
            MonsterRoles.deploy(p, "skeleton", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            landed.run();
            MonsterRoles.suspend(p);
            test.assertFalse(mounts.getLast().isAlive() || MonsterMounts.mount(p) != null, "So does a return");
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            landed.run();
        }).thenWaitUntil(() -> test.assertTrue(p.getVehicle() == mounts.getLast(), "in the saddle")).thenExecute(() -> {
            p.hurtServer(p.level(), p.damageSources().genericKill(), Float.MAX_VALUE);
            test.assertFalse(mounts.getLast().isAlive(), "So does the horseman's death");
            for (var mount : mounts)
                for (var item : mount.level().getEntitiesOfClass(ItemEntity.class, mount.getBoundingBox().inflate(4)))
                    test.assertFalse(item.getItem().is(Items.SADDLE), "A dismissed mount drops nothing");
        }).thenSucceed();
    }

    /**
     * Noon under a clear sky, held for one tick only: the daylight step ({@code Mob.burnUndead}) runs 500 times on the
     * spot, as MonsterRoleGameTest's daylight test runs its own, so neither the clock nor the weather leaks into
     * neighbouring tests. At full light a zombie horse burns on about one roll in 25.
     */
    @GameTest(maxTicks = 200)
    public void daylightSparesAHorsemansMountButNotACompanionZombieHorse(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var level = p.level();
        var companion = new ArrayList<Entity>();
        TestTeardown.atEnd(test, () -> { companion.forEach(Entity::discard); remove(p); });
        // The actor's barrier would shade the mount, which lands where its rider stands.
        level.setBlockAndUpdate(p.blockPosition().above(3), Blocks.AIR.defaultBlockState());
        MonsterRoleGameTest.whenArenaTicking(test, p, () -> {
            plains(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            var mount = MonsterMounts.mount(p);
            test.assertTrue(mount != null && mount.getType() == EntityTypes.ZOMBIE_HORSE, "A zombie horseman's zombie horse");
            var other = EntityTypes.ZOMBIE_HORSE.create(level, EntitySpawnReason.TRIGGERED);
            other.snapTo(p.position()); // under the same gap in the roof as the mount
            other.setNoAi(true);
            MonsterCompanions.adopt(p, other);
            level.addFreshEntity(other);
            companion.add(other);

            // The gap just cut in the roof lights the column a few ticks later, sooner or later with the server's load.
            test.runAfterDelay(40, () -> {
            var clock = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
            long daytime = level.clockManager().getInstance(clock).totalTicks();
            var weather = level.getWeatherData();
            boolean raining = weather.isRaining(), thundering = weather.isThundering();
            int clearTime = weather.getClearWeatherTime(), rainTime = weather.getRainTime(), thunderTime = weather.getThunderTime();
            float rainLevel = level.getRainLevel(1), thunderLevel = level.getThunderLevel(1);
            try {
                weather.setClearWeatherTime(6000); weather.setRaining(false); weather.setThundering(false);
                // Rain fades out over many ticks (Level.rainLevel), and on the plains a rain still falling would keep the
                // control from burning (Entity.isInWaterOrRain): the shower stops at once for this tick.
                level.setRainLevel(0); level.setThunderLevel(0);
                level.clockManager().setTotalTicks(clock, 6000);
                level.updateSkyBrightness(); // the darkness of the sky is only read once a tick, and the run may be at night
                test.assertTrue(level.canSeeSky(BlockPos.containing(mount.getEyePosition())), "The mount stands under open sky");
                mount.clearFire(); other.clearFire();
                for (int i = 0; i < 500; i++) {
                    ((dev.rushorrot.gametest.mixin.MobSunBurnInvoker) mount).ror$burnUndead();
                    ((dev.rushorrot.gametest.mixin.MobSunBurnInvoker) other).ror$burnUndead();
                }
                test.assertTrue(other.isOnFire(), "A companion zombie horse burns in daylight natively (the control)");
                test.assertFalse(mount.isOnFire(), "The horseman's own mount never catches fire in daylight");
            } finally {
                level.clockManager().setTotalTicks(clock, daytime);
                level.updateSkyBrightness();
                weather.setClearWeatherTime(clearTime); weather.setRainTime(rainTime); weather.setThunderTime(thunderTime);
                weather.setRaining(raining); weather.setThundering(thundering);
                level.setRainLevel(rainLevel); level.setThunderLevel(thunderLevel);
            }
            test.succeed();
            });
        });
    }

    @GameTest(maxTicks = 200)
    public void theSoulcatcherNeverTakesAMount(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING))
        .thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            p.getInventory().setItem(3, MonsterSoulcatcher.bag(p));
            p.getInventory().setSelectedSlot(3);
            test.assertValueEqual(use(p, mount), InteractionResult.SUCCESS, "A right-click on its own mount is the rider's");
            test.assertFalse(MonsterSoulcatcher.capture(p, InteractionHand.MAIN_HAND, mount), "The bag refuses the mount");
            test.assertTrue(mount.isAlive() && !mount.isRemoved() && MonsterMounts.mount(p) == mount, "The mount stays");
            test.assertTrue(p.getMainHandItem().getOrDefault(DataComponents.BUNDLE_CONTENTS,
                    net.minecraft.world.item.component.BundleContents.EMPTY).isEmpty(), "and the bag stays empty");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aZombieHorsemanTradesHalfItsOwnAdultEggsForHorsemanEggs(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            plains(test, p);
            for (int own = 1; own <= 4; own++) {
                MonsterRoles.clear(p);
                MonsterRoles.select(p, "zombie");
                eggs(p, own, 2);
                test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A retrack onto a mounted quarry makes a horseman");
                test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), (own + 1) / 2, own + " own adult eggs make half as many, rounded up");
                test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 0, "The rest of its own are gone: " + own);
                test.assertValueEqual(count(p, MonsterCompanions.BABY_EGG), 2, "Baby eggs stay as they are: " + own);
            }
            for (var stack : stacks(p)) if (MonsterItems.matches(p, stack, MonsterCompanions.HORSEMAN_EGG)) {
                test.assertTrue(stack.is(Items.ZOMBIE_HORSE_SPAWN_EGG), "A horseman egg looks like a zombie horse's");
                test.assertValueEqual(stack.getHoverName().getString(), "僵尸骑兵", "and is called 僵尸骑兵");
            }

            // Bought eggs share the stack and are spent last: five held, two of them bought, leave three of its own.
            MonsterRoles.clear(p);
            MonsterRoles.select(p, "zombie");
            eggs(p, 5, 1);
            MonsterRoles.enlistHorsemen(p, MonsterForm.ZOMBIE_HORSEMAN, kit(2, 2));
            test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), 2, "Three own adult eggs make two horseman eggs");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 2, "The two bought ones stay adult eggs");
            test.assertValueEqual(count(p, MonsterCompanions.BABY_EGG), 1, "The baby egg stays");
            // Two bought before a pause, one during it: all three are held once landed.
            test.assertValueEqual(MonsterRoles.ownAdultEggs(4, kit(3, 1), true), 1, "Landed, every bought egg is held");
            test.assertValueEqual(MonsterRoles.ownAdultEggs(4, kit(3, 1), false), 2, "Parked, this pause's purchase is not yet");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aHorsemanEggLetsOutASpearArmedZombieOnAZombieHorseBothCompanions(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human));
        test.startSequence().thenExecute(() -> {
            MonsterRoles.select(p, "zombie");
            p.getInventory().setSelectedSlot(8);
            p.getInventory().setItem(8, MonsterCompanions.horsemanEgg(p, MonsterForm.ZOMBIE_HORSEMAN).copyWithCount(2));
            p.setYRot(0); p.setXRot(60);
            var floor = p.blockPosition().below().offset(0, 0, 2);
            test.assertFalse(p.level().getBlockState(floor).getCollisionShape(p.level(), floor).isEmpty(), "The arena has a floor");
            var hit = new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false);
            test.assertTrue(MonsterCompanions.useOn(p, InteractionHand.MAIN_HAND, hit), "The horseman egg hatches");
            test.assertValueEqual(p.getMainHandItem().getCount(), 1, "One egg is spent");
            var horses = p.level().getEntitiesOfClass(ZombieHorse.class, p.getBoundingBox().inflate(8),
                    horse -> p.getUUID().equals(MonsterCompanions.owner(horse)));
            test.assertValueEqual(horses.size(), 1, "A zombie horse comes out, the owner's companion");
            var horse = horses.getFirst();
            test.assertFalse(MonsterMounts.isMount(horse), "It is a companion, not the monster's own mount");
            test.assertFalse(horse.isBaby(), "a grown zombie horse");
            test.assertTrue(horse.getFirstPassenger() instanceof Zombie, "carrying a zombie");
            var rider = (Zombie) horse.getFirstPassenger();
            test.assertTrue(!rider.isBaby() && rider.getMainHandItem().is(Items.IRON_SPEAR), "a grown zombie with an iron spear");
            test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(rider)), "also the owner's companion");
            test.assertTrue(MonsterCompanions.hatchedBaby(rider).isEmpty() && MonsterCompanions.hatchedBaby(horse).isEmpty(),
                    "Neither folds back into an egg");
            human.teleportTo(horse.getX() + 1.5, horse.getY(), horse.getZ());
            test.assertValueEqual(use(human, horse), InteractionResult.FAIL, "A human cannot touch a monster's horse");
            MonsterRoles.clear(p);
            test.assertFalse(horse.isAlive() || rider.isAlive(), "Both leave with the sortie");
        }).thenSucceed();
    }

    /**
     * A resumed sortie keeps exactly the bought adult eggs it parked unused, however many it bought before
     * (docs/plan/悬赏分档与追猎强度.md §5.1): one egg bought and hatched, then a sortie whose own eggs were all left
     * unused, parks them as its own and they stay behind; a bought egg still held comes back. Outside a round the stars
     * are one, which bring no eggs of their own, so the sortie's own eggs are handed over by hand.
     */
    @GameTest(maxTicks = 200)
    public void aResumeKeepsOnlyTheBoughtAdultEggsStillUnused(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            plains(test, p);
            MonsterRoles.select(p, "zombie");
            // The one bought egg was hatched: the body parks holding no egg.
            eggs(p, 0, 0);
            var spent = MonsterParking.decode(p, MonsterParking.capture(p), MonsterRole.ZOMBIE).orElseThrow();
            test.assertValueEqual(spent.paidAdultEggs(), 0, "Nothing bought is left to park");
            // Resumed onto a quarry whose stars bring three eggs of its own; none hatched before the next return.
            p.getInventory().clearContent();
            MonsterRoles.resume(p, spent, kit(1, 0), false);
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 0, "The hatched bought egg is not handed back");
            eggs(p, 3, 0);
            var own = MonsterParking.decode(p, MonsterParking.capture(p), MonsterRole.ZOMBIE).orElseThrow();
            test.assertValueEqual(own.paidAdultEggs(), 0, "The three parked are the sortie's own");
            p.getInventory().clearContent();
            MonsterRoles.resume(p, own, kit(1, 0), false);
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 0,
                    "Its own eggs stay behind; the egg bought long ago is not counted among them");

            // An egg bought during the pause joins the resumed body, which then holds its own beside it and parks them all.
            p.getInventory().clearContent();
            MonsterRoles.resume(p, own, kit(2, 1), false);
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 1, "The egg bought in the pause is handed over");
            eggs(p, 4, 0);
            var mixed = MonsterParking.decode(p, MonsterParking.capture(p), MonsterRole.ZOMBIE).orElseThrow();
            test.assertValueEqual(mixed.paidAdultEggs(), 1, "Of the four parked, the bought one is still unused");
            p.getInventory().clearContent();
            MonsterRoles.resume(p, mixed, kit(2, 0), false);
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 1, "Only the unused bought egg comes back");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aReturnParksHorsemanEggsAsAdultEggsOneForOne(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            plains(test, p);
            MonsterRoles.select(p, "zombie");
            eggs(p, 0, 0);
            MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "A horseman");
            p.getInventory().setItem(10, MonsterCompanions.horsemanEgg(p, MonsterForm.ZOMBIE_HORSEMAN).copyWithCount(3));
            p.getInventory().setItem(11, MonsterCompanions.egg(p, false, MonsterForm.ZOMBIE_HORSEMAN));
            var body = MonsterParking.decode(p, MonsterParking.capture(p), MonsterRole.ZOMBIE).orElseThrow();
            int adult = 0;
            for (var stack : body.items().values()) {
                test.assertFalse(MonsterItems.purpose(stack).equals(MonsterCompanions.HORSEMAN_EGG), "No horseman egg is parked");
                if (MonsterItems.purpose(stack).equals(MonsterCompanions.ADULT_EGG)) {
                    test.assertTrue(stack.is(Items.ZOMBIE_SPAWN_EGG), "It parks as a zombie egg: " + stack);
                    adult += stack.getCount();
                }
            }
            test.assertValueEqual(adult, 3 + 1, "Every horseman egg parks as one adult egg");
        }).thenSucceed();
    }

    /**
     * A landing chosen without room for a horse ({@code SafeDeployment.Result.mounted()} false): a sortie lands on foot
     * as its base form with no horse, and a horseman's retrack leaves its live horse where it was, a horseman still.
     */
    @GameTest(maxTicks = 300)
    public void noRoomForAHorseLandsOnFootAndLeavesAHorsemansMountBehind(GameTestHelper test) {
        var walker = MonsterRoleGameTest.actor(test);
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var steed = new ArrayList<Entity>();
        TestTeardown.atEnd(test, () -> { steed.forEach(Entity::discard); remove(walker, p, human); });
        var first = new UUID[1];
        test.startSequence().thenExecute(() -> {
            plains(test, p);
            steed.add(ride(human, human.position()));
            test.assertTrue(SafeDeployment.riding(human), "The quarry rides");
            boolean roomForHorse = false;
            // The arena's own biome may still turn it (a husk in a desert): only the horseman is ruled out.
            MonsterRoles.deploy(walker, "zombie", false, roomForHorse ? SafeDeployment.travel(human) : dev.rushorrot.monster.MonsterHabitat.Travel.AFOOT);
            test.assertTrue(MonsterRoles.currentForm(walker).mount() == null, "A sortie landing with no room for its horse is no horseman");
            test.assertTrue(MonsterMounts.mount(walker) == null, "with no horse");
            for (int i = 0; i < walker.getInventory().getContainerSize(); i++)
                test.assertFalse(MonsterItems.matches(walker, walker.getInventory().getItem(i), MonsterRoles.HORSEMAN_SPEAR), "and no spear");
            MonsterRoles.settle(walker, false, SafeDeployment.travel(human), roomForHorse);
            test.assertTrue(MonsterRoles.currentForm(walker).mount() == null && MonsterMounts.mount(walker) == null,
                    "Nor does a retrack with no room for a horse make one a horseman");

            MonsterRoles.select(p, "zombie");
            MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "A horseman");
            first[0] = MonsterMounts.mount(p).getUUID();
        }).thenWaitUntil(() -> assertSeated(test, p, "sits on its mount"))
        .thenExecute(() -> {
            var left = MonsterMounts.mount(p).position();
            var away = p.position().add(0, 0, 6);
            p.teleportTo(p.level(), away.x, away.y, away.z, Set.of(), 0, 0, true);
            boolean roomForHorse = false;
            test.assertFalse(MonsterRoles.settle(p, false, SafeDeployment.travel(human), roomForHorse),
                    "A horseman retracked where its horse has no room stays as it is");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE_HORSEMAN, "a horseman, on foot");
            test.assertTrue(MonsterItems.matches(p, p.getMainHandItem(), MonsterRoles.HORSEMAN_SPEAR)
                    || hasSpear(p), "keeping its spear");
            var mount = MonsterMounts.mount(p);
            test.assertTrue(mount != null && mount.getUUID().equals(first[0]), "Its horse lives on, still its own");
            test.assertTrue(mount.position().distanceTo(left) < .01 && mount.distanceTo(p) > 4, "and stays where it was");
            test.assertFalse(p.isPassenger(), "The horseman is not in the saddle");
        }).thenSucceed();
    }

    /**
     * A skeleton horseman's helmet and a zombie horseman's spear park with the body, like a drowned's trident, but a
     * sortie resuming on foot never gets them back: not worn, not in the backpack, the cursor or the crafting grid, and
     * not dropped either; also where vault armour takes the helmet's place.
     */
    @GameTest(maxTicks = 200)
    public void aParkedHorsemansGearNeverResumesOnFoot(GameTestHelper test) {
        var skeleton = MonsterRoleGameTest.actor(test);
        var zombie = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(skeleton, zombie));
        test.startSequence().thenExecute(() -> {
            for (boolean vault : List.of(true, false)) {
                MonsterRoles.select(skeleton, "skeleton");
                skeleton.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
                MonsterRoles.settle(skeleton, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
                test.assertTrue(MonsterItems.matches(skeleton, skeleton.getItemBySlot(EquipmentSlot.HEAD), MonsterRoles.HORSEMAN_HELMET),
                        "The skeleton horseman wears its helmet");
                var body = MonsterParking.decode(skeleton, MonsterParking.capture(skeleton), MonsterRole.SKELETON).orElseThrow();
                // The return parks it; the next sortie lands after a quarry on foot.
                MonsterRoles.convert(skeleton, MonsterForm.SKELETON);
                var gear = vault ? List.of(new MonsterWallet.GearPiece(1, MonsterWallet.GearSlot.HEAD, Set.of(MonsterRole.SKELETON),
                        MonsterGacha.encode(skeleton.level().registryAccess(), new ItemStack(Items.GOLDEN_HELMET)), 0, MonsterWallet.GearState.WORN)) : List.<MonsterWallet.GearPiece>of();
                resume(skeleton, body, gear);
                if (vault) test.assertTrue(skeleton.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET), "The vault helmet is worn");
                assertNone(test, skeleton, MonsterRoles.HORSEMAN_HELMET, Items.IRON_HELMET, vault ? "under a vault helmet" : "bare-headed");
                MonsterRoles.clear(skeleton);

                MonsterRoles.select(zombie, "zombie");
                MonsterRoles.settle(zombie, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
                test.assertTrue(hasSpear(zombie), "The zombie horseman holds its spear");
                var parked = MonsterParking.decode(zombie, MonsterParking.capture(zombie), MonsterRole.ZOMBIE).orElseThrow();
                MonsterRoles.convert(zombie, MonsterForm.ZOMBIE);
                resume(zombie, parked, List.of());
                assertNone(test, zombie, MonsterRoles.HORSEMAN_SPEAR, Items.IRON_SPEAR, vault ? "first time" : "second time");
                MonsterRoles.clear(zombie);
            }
        }).thenSucceed();
    }

    // --- husk horsemen (docs/plan/骑兵形态.md, 尸壳骑兵) ---

    @GameTest(maxTicks = 200)
    public void aHuskHorsemanRidesASaddledCamelHuskWithItsParchedBehind(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        var mount = new AbstractHorse[1];
        var parched = new Parched[1];
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            test.assertTrue(MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "The zombie lands turned");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "as a husk horseman");
            test.assertValueEqual(MonsterRoles.nativeModel(p).getType(), EntityTypes.HUSK, "Its body is a husk's");
            var spear = p.getMainHandItem();
            test.assertTrue(spear.is(Items.IRON_SPEAR) && MonsterItems.matches(p, spear, MonsterRoles.HORSEMAN_SPEAR)
                    && !spear.isDamageableItem(), "It holds its bound, unbreakable iron spear: " + spear);
            // Camel.createAttributes, which DefaultAttributes gives the camel husk too; nothing rolls it.
            mount[0] = assertMount(test, p, EntityTypes.CAMEL_HUSK, (float) net.minecraft.world.entity.ai.attributes.DefaultAttributes
                    .getSupplier(EntityTypes.CAMEL_HUSK).getBaseValue(Attributes.MAX_HEALTH));
            test.assertTrue(MonsterMounts.pillion(p) instanceof Parched, "A parched comes out with the camel husk");
            parched[0] = (Parched) MonsterMounts.pillion(p);
            test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(parched[0])), "the owner's companion");
            test.assertFalse(MonsterMounts.isMount(parched[0]), "not a mount");
            test.assertTrue(parched[0].getMainHandItem().is(Items.BOW), "holding its native bow");
            test.assertTrue(parched[0].getVehicle() == mount[0], "seated on the camel husk");
        }).thenWaitUntil(() -> assertSeated(test, p, "The husk horseman sits on its camel husk"))
        .thenExecute(() -> {
            test.assertTrue(mount[0].getPassengers().equals(List.of(p, parched[0])), "The rider in front, the parched behind: "
                    + mount[0].getPassengers());
            test.assertTrue(mount[0].getControllingPassenger() == p, "The rider steers");
            MonsterRoles.clear(p);
            test.assertFalse(mount[0].isAlive() || parched[0].isAlive(), "The end of the sortie takes the camel husk and its parched");
            for (var item : p.level().getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(6)))
                test.assertFalse(item.getItem().is(Items.SADDLE) || item.getItem().is(Items.BOW), "They drop nothing: " + item.getItem());
        }).thenSucceed();
    }

    @GameTest(maxTicks = 600)
    public void aHuskHorsemansParchedShootsAtAHumanFromTheBackSeat(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var combat = new MonsterCombatRuntime.Scope[1];
        TestTeardown.atEnd(test, () -> { if (combat[0] != null) combat[0].close(); remove(p, human); });
        // Past the actors' spawn invulnerability, as the spear test waits.
        test.startSequence().thenIdle(80).thenExecute(() -> {
            combat[0] = formalCombat(p, human);
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "A husk horseman");
            human.teleportTo(p.getX() + 5, p.getY(), p.getZ());
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle"))
        .thenWaitUntil(() -> {
            var parched = MonsterMounts.pillion(p);
            test.assertTrue(parched != null, "The parched is about");
            boolean loosed = parched.getTarget() == human && !p.level().getEntitiesOfClass(AbstractArrow.class,
                    p.getBoundingBox().inflate(16), arrow -> arrow.getOwner() == parched).isEmpty();
            test.assertTrue(loosed || human.getEffect(MobEffects.WEAKNESS) != null,
                    "The parched takes aim at the human and shoots from the back seat: target " + parched.getTarget());
        }).thenExecute(() -> {
            var parched = MonsterMounts.pillion(p);
            test.assertTrue(parched.getVehicle() == MonsterMounts.mount(p), "still seated");
            var weakness = human.getEffect(MobEffects.WEAKNESS);
            // A parched companion's arrows are vanilla's: no cap of a player's 10 seconds (MonsterForm.ArrowEffect).
            if (weakness != null) test.assertTrue(weakness.getDuration() > 200, "Its weakness lasts natively: " + weakness);
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aDismountedHuskHorsemansParchedNeverSteersTheCamelHusk(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = (AbstractHorse) MonsterMounts.mount(p);
            var parched = MonsterMounts.pillion(p);
            p.stopRiding();
            test.assertTrue(mount.getPassengers().equals(List.of(parched)), "Off its back, the parched stays seated: " + mount.getPassengers());
            test.assertTrue(mount.getControllingPassenger() == null, "but it does not steer the camel husk: " + mount.getControllingPassenger());
            // Camel.openCustomInventoryScreen overrides the horse's: guarded all the same, so the saddle stays on.
            mount.openCustomInventoryScreen(p);
            test.assertTrue(p.containerMenu == p.inventoryMenu && mount.isSaddled(), "Its inventory never opens, not even to its rider");
        }).thenIdle(20).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            var parched = MonsterMounts.pillion(p);
            test.assertTrue(mount.getControllingPassenger() == null && parched.getVehicle() == mount, "Still nobody steers, the parched aboard");
            test.assertValueEqual(use(p, mount), InteractionResult.SUCCESS, "Its rider climbs back on");
            test.assertTrue(mount.getPassengers().equals(List.of(p, parched)), "in front again, the parched behind: " + mount.getPassengers());
            test.assertTrue(mount.getControllingPassenger() == p, "and steers it");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aSlainCamelHuskLeavesItsParchedAFollowerOnFoot(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human));
        var parched = new Mob[1];
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            parched[0] = MonsterMounts.pillion(p);
            human.teleportTo(mount.getX() + 1.5, mount.getY(), mount.getZ());
            mount.hurtServer((ServerLevel) mount.level(), human.damageSources().playerAttack(human), 1000);
            test.assertFalse(mount.isAlive(), "The camel husk is struck down");
        }).thenWaitUntil(() -> test.assertFalse(parched[0].isPassenger(), "Its parched comes down"))
        .thenExecute(() -> {
            test.assertTrue(parched[0].isAlive() && p.getUUID().equals(MonsterCompanions.owner(parched[0])), "alive, still the owner's companion");
            test.assertTrue(((dev.rushorrot.monster.mixin.MonsterMobAccessor) parched[0]).ror$goalSelector().getAvailableGoals().stream()
                    .anyMatch(goal -> goal.getGoal().getClass().getSimpleName().equals("CompanionFollowGoal")), "which walks after its owner");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "On foot it is still a husk horseman");
            test.assertFalse(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A retrack keeps the horseman");
            test.assertTrue(MonsterMounts.mount(p) == null, "but brings no new camel husk");
            test.assertTrue(MonsterMounts.pillion(p) == parched[0] && !parched[0].isPassenger(), "nor a new parched");
            MonsterRoles.clear(p);
            test.assertFalse(parched[0].isAlive(), "The end of the sortie takes the parched");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aHuskHorsemanSprintsOnItsCamelHuskButNeverOnFootNorOnAHorse(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var zombie = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, zombie));
        test.startSequence().thenExecute(() -> {
            plains(test, zombie);
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            MonsterRoles.deploy(zombie, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(MonsterRoles.currentForm(zombie), MonsterForm.ZOMBIE_HORSEMAN, "The control rides a zombie horse");
        }).thenWaitUntil(() -> {
            assertSeated(test, p, "The husk horseman sits on its camel husk");
            assertSeated(test, zombie, "The zombie horseman on its zombie horse");
        }).thenExecute(() -> {
            var server = p.level().getServer();
            p.setSprinting(true); zombie.setSprinting(true);
            MonsterRoles.tick(server);
            test.assertTrue(p.isSprinting(), "On its camel husk the rider sprints natively");
            test.assertFalse(zombie.isSprinting(), "On a horse no rider sprints");
            p.stopRiding();
            p.setSprinting(true);
            MonsterRoles.tick(server);
            test.assertFalse(p.isSprinting(), "On foot no body sprints");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 400)
    public void aRetrackMountsAHuskAndBringsItsCamelHuskAndParchedAlong(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        var first = new UUID[2];
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.select(p, "zombie");
            MonsterRoles.convert(p, MonsterForm.HUSK);
            eggs(p, 3, 0);
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A husk retracked onto a rider in the open desert turns");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "into a husk horseman");
            first[0] = MonsterMounts.mount(p).getUUID();
            first[1] = MonsterMounts.pillion(p).getUUID();
        }).thenWaitUntil(() -> assertSeated(test, p, "on its camel husk"))
        .thenExecute(() -> {
            var away = p.position().add(0, 0, 4);
            p.teleportTo(p.level(), away.x, away.y, away.z, Set.of(), 0, 0, true);
            test.assertFalse(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A husk horseman retracked onto a quarry still riding stays one");
            var mount = MonsterMounts.mount(p);
            var parched = MonsterMounts.pillion(p);
            test.assertTrue(mount != null && mount.getUUID().equals(first[0]) && mount.distanceTo(p) < 1, "Its own camel husk came along");
            test.assertTrue(parched != null && parched.getUUID().equals(first[1]), "and its own parched, no second one");
            test.assertTrue(parched.getVehicle() == mount, "back in the back seat");
        }).thenWaitUntil(() -> {
            var mount = MonsterMounts.mount(p);
            test.assertTrue(mount.getPassengers().equals(List.of(p, MonsterMounts.pillion(p))), "The rider in front, the parched behind");
        }).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            var parched = MonsterMounts.pillion(p);
            test.assertTrue(MonsterRoles.settle(p, true, dev.rushorrot.monster.MonsterHabitat.Travel.AFOOT), "Retracked under water");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.DROWNED, "it rises as a drowned, as a sortie there would");
            test.assertTrue(mount.isRemoved() && MonsterMounts.mount(p) == null, "Its camel husk is sent away");
            test.assertValueEqual(count(p, MonsterRoles.HORSEMAN_SPEAR), 0, "its spear taken back");
            test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), 0, "its husk horseman eggs");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 2, "turned back into adult eggs one for one");
            test.assertTrue(parched.isAlive() && !parched.isPassenger() && p.getUUID().equals(MonsterCompanions.owner(parched)),
                    "Its parched walks on as a companion");
            test.assertTrue(MonsterMounts.pillion(p) == parched, "still remembered as its pillion rider");
            // Off wandering on its own when the husk mounts up again.
            parched.teleportTo(p.getX() + 4, p.getY(), p.getZ() - 3);
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "Retracked onto a rider in the open desert again");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "it is a husk horseman again");
            var again = MonsterMounts.mount(p);
            test.assertTrue(again != null && !again.getUUID().equals(first[0]), "on a fresh camel husk, the old one gone for good");
            test.assertTrue(MonsterMounts.pillion(p) == parched && parched.getVehicle() == again,
                    "its own parched brought back to the back seat, no second one");
            assertOneParched(test, p);
        }).thenWaitUntil(() -> {
            var mount = MonsterMounts.mount(p);
            test.assertTrue(mount.getPassengers().equals(List.of(p, MonsterMounts.pillion(p))), "Back in the saddle, the parched behind");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 300)
    public void aHuskHorsemanMountedAgainSeatsItsOwnParchedAndOnlyADeadOneIsReplaced(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        var first = new Mob[1];
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            first[0] = MonsterMounts.pillion(p);
            for (int round = 1; round <= 3; round++) {
                // Soaked into a zombie, then retracked back onto a rider in the open desert: a husk horseman each time.
                MonsterRoles.convert(p, MonsterForm.ZOMBIE);
                test.assertTrue(first[0].isAlive() && !first[0].isPassenger(), "On foot, its parched walks: " + round);
                test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "and mounts up again: " + round);
                test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "a husk horseman again: " + round);
                test.assertTrue(MonsterMounts.pillion(p) == first[0] && first[0].getVehicle() == MonsterMounts.mount(p),
                        "The same parched sits behind on the new camel husk: " + round);
                assertOneParched(test, p);
            }
            MonsterRoles.convert(p, MonsterForm.ZOMBIE);
            first[0].kill((ServerLevel) first[0].level());
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "With its parched dead, it mounts up");
            var fresh = MonsterMounts.pillion(p);
            test.assertTrue(fresh != null && fresh != first[0] && fresh.getVehicle() == MonsterMounts.mount(p),
                    "and a new parched comes out in the back seat");
            assertOneParched(test, p);
        }).thenSucceed();
    }

    /** {@code p} owns exactly one live parched anywhere near. */
    private static void assertOneParched(GameTestHelper test, ServerPlayer p) {
        var owned = p.level().getEntitiesOfClass(Parched.class, p.getBoundingBox().inflate(48),
                parched -> parched.isAlive() && p.getUUID().equals(MonsterCompanions.owner(parched)));
        test.assertValueEqual(owned.size(), 1, "One live parched for its owner, never more: " + owned);
    }

    @GameTest(maxTicks = 200)
    public void aSoakedHuskHorsemanTurnsZombieLeavingItsParchedOnFoot(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p));
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.deploy(p, "zombie", false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
        }).thenWaitUntil(() -> assertSeated(test, p, "in the saddle")).thenExecute(() -> {
            var mount = MonsterMounts.mount(p);
            var parched = MonsterMounts.pillion(p);
            var soaked = MonsterForm.HUSK_HORSEMAN.conversion();
            test.assertValueEqual(soaked.into(), MonsterForm.ZOMBIE, "Water turns a husk horseman as it turns a husk");
            MonsterRoles.convert(p, soaked.into());
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.ZOMBIE, "Soaked, it is a zombie");
            test.assertTrue(mount.isRemoved() && MonsterMounts.mount(p) == null, "Its camel husk is gone at once");
            test.assertFalse(p.isPassenger(), "and the zombie stands on its own feet");
            test.assertValueEqual(count(p, MonsterRoles.HORSEMAN_SPEAR), 0, "The spear stays with the horseman");
            test.assertTrue(parched.isAlive() && !parched.isPassenger(), "Its parched comes down alive");
            test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(parched)), "and walks on as the owner's companion");
        }).thenSucceed();
    }

    @GameTest(maxTicks = 200)
    public void aHuskHorsemanEggLetsOutACamelHuskWithASpearArmedHuskAndAParched(GameTestHelper test) {
        var p = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> remove(p, human));
        test.startSequence().thenExecute(() -> {
            desert(test, p);
            MonsterRoles.select(p, "zombie");
            eggs(p, 3, 1);
            test.assertTrue(MonsterRoles.settle(p, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), "A retrack onto a rider in the open desert");
            test.assertValueEqual(MonsterRoles.currentForm(p), MonsterForm.HUSK_HORSEMAN, "makes a husk horseman");
            test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), 2, "Three own adult eggs make two husk horseman eggs");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 0, "The rest of its own are gone");
            test.assertValueEqual(count(p, MonsterCompanions.BABY_EGG), 1, "The baby egg stays");
            int slot = -1;
            for (int i = 0; i < p.getInventory().getContainerSize(); i++)
                if (MonsterItems.matches(p, p.getInventory().getItem(i), MonsterCompanions.HORSEMAN_EGG)) slot = i;
            var egg = p.getInventory().getItem(slot);
            test.assertTrue(egg.is(Items.CAMEL_HUSK_SPAWN_EGG), "A husk horseman egg looks like a camel husk's: " + egg);
            test.assertValueEqual(egg.getHoverName().getString(), "尸壳骑兵", "and is called 尸壳骑兵");

            p.getInventory().setItem(8, egg.copy());
            p.getInventory().setItem(slot, ItemStack.EMPTY);
            p.getInventory().setSelectedSlot(8);
            p.setYRot(0); p.setXRot(60);
            var floor = p.blockPosition().below().offset(0, 0, 3);
            var hit = new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false);
            test.assertTrue(MonsterCompanions.useOn(p, InteractionHand.MAIN_HAND, hit), "The husk horseman egg hatches");
            test.assertValueEqual(p.getMainHandItem().getCount(), 1, "One egg is spent");
            var camels = p.level().getEntitiesOfClass(CamelHusk.class, p.getBoundingBox().inflate(8),
                    camel -> p.getUUID().equals(MonsterCompanions.owner(camel)) && camel != MonsterMounts.mount(p));
            test.assertValueEqual(camels.size(), 1, "A camel husk comes out, the owner's companion");
            var camel = camels.getFirst();
            test.assertFalse(MonsterMounts.isMount(camel) || camel.isSaddled(), "a companion, unsaddled, not the monster's own mount");
            var riders = camel.getPassengers();
            test.assertTrue(riders.size() == 2 && riders.get(0) instanceof Husk && riders.get(1) instanceof Parched,
                    "carrying a husk in front and a parched behind: " + riders);
            var husk = (Husk) riders.get(0);
            test.assertTrue(!husk.isBaby() && husk.getMainHandItem().is(Items.IRON_SPEAR), "a grown husk with an iron spear");
            test.assertTrue(camel.getControllingPassenger() == husk, "who steers it");
            for (var companion : List.of(camel, husk, (Mob) riders.get(1)))
                test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(companion)), "every one the owner's companion: " + companion);
            human.teleportTo(camel.getX() + 2, camel.getY(), camel.getZ());
            test.assertValueEqual(use(human, camel), InteractionResult.FAIL, "A human cannot touch a monster's camel husk");

            MonsterRoles.convert(p, MonsterForm.ZOMBIE);
            test.assertValueEqual(count(p, MonsterCompanions.HORSEMAN_EGG), 0, "Off the camel husk no horseman egg is left");
            test.assertValueEqual(count(p, MonsterCompanions.ADULT_EGG), 1, "The one left is an adult egg again");
            for (var stack : stacks(p)) if (MonsterItems.matches(p, stack, MonsterCompanions.ADULT_EGG))
                test.assertTrue(stack.is(Items.ZOMBIE_SPAWN_EGG), "of the new body's species: " + stack);
            MonsterRoles.clear(p);
            test.assertFalse(camel.isAlive() || husk.isAlive() || riders.get(1).isAlive(), "All three leave with the sortie");
        }).thenSucceed();
    }

    // --- fixtures ---

    /**
     * Paints the open desert round {@code p}'s own arena (BiomeManager fuzzes a lookup into a neighbouring quart, so the
     * paint reaches well past the feet), painted back once the test ends; and clears the barrier over its head, which a
     * rider on a camel husk would sit in.
     */
    private static void desert(GameTestHelper test, ServerPlayer p) {
        test.getLevel().setBlockAndUpdate(p.blockPosition().above(3), Blocks.AIR.defaultBlockState());
        paint(test, p, Biomes.DESERT);
        var site = MonsterHabitat.at(test.getLevel(), p.blockPosition(), false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
        test.assertTrue(site.hosts(EntityTypes.HUSK) && site.openSky(), "An open desert: " + site);
    }

    /**
     * Paints plains round {@code p}'s own arena, painted back once the test ends: the GameTest world is all desert
     * ({@code WorldPresets.FLAT_ALL_DIMENSIONS}), and under its open sky a zombie after a rider lands as a husk horseman.
     */
    private static void plains(GameTestHelper test, ServerPlayer p) {
        paint(test, p, Biomes.PLAINS);
        test.assertFalse(MonsterHabitat.at(test.getLevel(), p.blockPosition(), false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING).hosts(EntityTypes.HUSK),
                "No husk spawns on the plains");
    }

    /**
     * Paints {@code biome} over {@code p}'s own arena only, painted back once the test ends. Neighbouring arenas stand
     * about 25 blocks apart (TestArenas.Arena.Spec.DEFAULT_CLEARANCE) and FillBiomeCommand rounds out to whole quarts:
     * a wider paint, or its restoring, would land on a neighbour running its own desert or plains at the same time.
     */
    private static void paint(GameTestHelper test, ServerPlayer p, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> biome) {
        var level = test.getLevel();
        var feet = p.blockPosition();
        var from = feet.offset(-8, -8, -8); var to = feet.offset(8, 8, 8);
        var original = level.getBiome(feet);
        TestTeardown.atEnd(test, () -> FillBiomeCommand.fill(level, from, to, original));
        FillBiomeCommand.fill(level, from, to, level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(biome));
    }

    /** {@code human} riding a fresh, unsaddled horse at {@code at}; returns the horse. */
    private static Entity ride(ServerPlayer human, Vec3 at) {
        var horse = EntityTypes.HORSE.create(human.level(), EntitySpawnReason.COMMAND);
        horse.snapTo(at.x, at.y, at.z, 0, 0);
        horse.setNoAi(true);
        human.level().addFreshEntity(horse);
        human.teleportTo(at.x, at.y, at.z);
        human.startRiding(horse, true, true);
        return horse;
    }

    private static AbstractHorse assertMount(GameTestHelper test, ServerPlayer p, net.minecraft.world.entity.EntityType<?> type, float health) {
        var mount = MonsterMounts.mount(p) instanceof AbstractHorse horse ? horse : null;
        test.assertTrue(mount != null && mount.getType() == type, "Its own " + type + " comes out under it");
        test.assertTrue(mount.isTamed() && mount.isSaddled() && !mount.isBaby(), "grown, tamed and saddled");
        test.assertTrue(p.getUUID().equals(MonsterCompanions.owner(mount)) && MonsterMounts.isMount(mount), "and the sortie's own");
        test.assertTrue(mount.isPersistenceRequired(), "It never despawns");
        test.assertValueEqual(mount.getMaxHealth(), health, "Native health");
        return mount;
    }

    private static void assertSeated(GameTestHelper test, ServerPlayer p, String message) {
        var mount = MonsterMounts.mount(p);
        test.assertTrue(mount != null && p.getVehicle() == mount, message);
    }

    private static List<LightningBolt> bolts(ServerPlayer p) {
        return p.level().getEntitiesOfClass(LightningBolt.class, p.getBoundingBox().inflate(4));
    }

    private static InteractionResult use(ServerPlayer player, Entity target) {
        return UseEntityCallback.EVENT.invoker().interact(player, player.level(), InteractionHand.MAIN_HAND, target, null);
    }

    /** Replaces every egg the body carries with {@code adult} adult and {@code baby} baby eggs of its own. */
    private static void eggs(ServerPlayer p, int adult, int baby) {
        var inventory = p.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++)
            if (MonsterCompanions.ownEgg(p, inventory.getItem(i))) inventory.setItem(i, ItemStack.EMPTY);
        if (baby > 0) inventory.setItem(1, MonsterCompanions.egg(p, true, MonsterForm.ZOMBIE).copyWithCount(baby));
        if (adult > 0) inventory.setItem(2, MonsterCompanions.egg(p, false, MonsterForm.ZOMBIE).copyWithCount(adult));
    }

    private static MonsterWallet kit(int bought, int carried) {
        return new MonsterWallet(0, true, Map.of(ShopOffer.ADULT_EGG, bought), Map.of(), Map.of(ShopOffer.ADULT_EGG, carried),
                List.of(), List.of(), 0, Map.of());
    }

    private static List<ItemStack> stacks(ServerPlayer p) {
        var all = new ArrayList<ItemStack>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) all.add(p.getInventory().getItem(i));
        all.add(p.containerMenu.getCarried());
        for (int i = 1; i <= 4; i++) all.add(p.inventoryMenu.slots.get(i).getItem());
        return all;
    }

    private static int count(ServerPlayer p, String purpose) {
        int count = 0;
        for (var stack : stacks(p)) if (MonsterItems.matches(p, stack, purpose)) count += stack.getCount();
        return count;
    }

    /** Enters {@code monster} and {@code human} into a running formal round of their own until the scope closes. */
    private static MonsterCombatRuntime.Scope formalCombat(ServerPlayer monster, ServerPlayer human) {
        var level = monster.level(); var round = UUID.randomUUID();
        var participants = new HashMap<UUID, Participant>();
        for (var player : List.of(monster, human)) participants.put(player.getUUID(), TestParticipants.inRole(
                player == monster ? ParticipantRole.MONSTER_DEPLOYED : ParticipantRole.HUMAN_ACTIVE,
                r -> Participant.of(player.getUUID(), player.getGameProfile().name(), d -> {
                    d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                    d.monsterDeploymentSequence = 1;
                })));
        return RuntimeFixtures.monsterCombat(level.getServer(), new MonsterCombatRuntime.Access() {
            public Optional<RoundSnapshot> snapshot() { return Optional.of(new RoundSnapshot(round, 1, 42, 0, RulesConfig.defaults(),
                    RoundPhase.RUNNING, PauseReason.NONE, 0, 0, participants, false, false, null)); }
            public boolean competitionLocked() { return false; }
            public boolean formalLevel(ServerLevel candidate) { return candidate == level; }
        });
    }

    private static boolean hasSpear(ServerPlayer p) {
        for (int i = 0; i < p.getInventory().getContainerSize(); i++)
            if (MonsterItems.matches(p, p.getInventory().getItem(i), MonsterRoles.HORSEMAN_SPEAR)) return true;
        return false;
    }

    /** Resumes {@code body} on bare {@code p}, as a sortie onto one star (outside a round) that bought {@code gear} in the camp. */
    private static void resume(ServerPlayer p, MonsterParking.Body body, List<MonsterWallet.GearPiece> gear) {
        p.getInventory().clearContent();
        MonsterRoles.resume(p, new MonsterParking.Body(body.role(), body.charged(), body.health(), body.absorption(),
                body.selected(), body.items(), body.effects(), body.paidAdultEggs()), new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(), gear, 9, Map.of()), true);
    }

    /** No bound {@code purpose} item anywhere on {@code p}, and no {@code item} dropped about it. */
    private static void assertNone(GameTestHelper test, ServerPlayer p, String purpose, net.minecraft.world.item.Item item, String when) {
        var places = new ArrayList<ItemStack>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) places.add(p.getInventory().getItem(i));
        places.add(p.containerMenu.getCarried());
        places.addAll(p.inventoryMenu.getCraftSlots().getItems());
        // Spawn gear of the base form may be the same item (a zombie's own spear); only the form's bound copy counts.
        for (var stack : places)
            test.assertFalse(MonsterItems.matches(p, stack, purpose), "No " + purpose + " on the body (" + when + "): " + stack);
        test.assertTrue(p.level().getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(16))
                .stream().noneMatch(drop -> drop.getItem().is(item)), "No " + item + " dropped about it (" + when + ")");
    }

    private static void remove(ServerPlayer... players) { for (var player : players) MonsterRoleGameTest.remove(player); }
}
