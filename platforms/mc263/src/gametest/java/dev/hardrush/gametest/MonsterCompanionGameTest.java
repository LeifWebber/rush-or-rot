package dev.hardrush.gametest;

import dev.hardrush.core.api.DamagePort.AttackKind;
import dev.hardrush.core.combat.CombatActor;
import dev.hardrush.core.combat.CombatOrigin;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.monster.MonsterCompanions;
import dev.hardrush.monster.MonsterRoles;
import dev.hardrush.monster.mixin.MonsterMobAccessor;
import dev.hardrush.combat.CombatOriginHolder;
import dev.hardrush.combat.CombatRuntime;
import dev.hardrush.combat.FrozenMonsterSource;
import dev.hardrush.combat.MonsterSourceHolder;
import dev.hardrush.combat.MonsterCombatRuntime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.lang.reflect.Proxy;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ConversionParams;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Headless native entity integration; does not use a real client. */
public final class MonsterCompanionGameTest {
    @GameTest(maxTicks = 200)
    public void eggsHaveExactAgeAndCreateOneMob(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(player, "zombie");
                for (boolean drowned : List.of(false, true)) for (boolean baby : List.of(false, true)) {
                    Zombie zombie = summon(test, player, baby, drowned);
                    test.assertTrue(zombie.isBaby() == baby, "Egg age remains exact after native finalization");
                    test.assertTrue((zombie instanceof Drowned) == drowned, "Egg species remains exact");
                    test.assertTrue(zombie.getVehicle() == null && zombie.getPassengers().isEmpty(), "An egg never creates a chicken jockey");
                    test.assertTrue(player.getMainHandItem().isEmpty(), "Successful egg consumes exactly one item");
                    zombie.discard();
                }
            } finally { clean(player); }
            test.succeed();
        });
    }

    /**
     * A hatched drowned holds a trident one time in five, on top of vanilla's own ~6.25% spawn roll: about a quarter
     * overall. The bounds sit more than four standard deviations out, so neither "always" nor "never" can pass.
     */
    @GameTest(maxTicks = 200)
    public void drownedEggsOnlySometimesHoldATrident(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(player, "zombie");
                int hatched = 200, tridents = 0;
                for (int i = 0; i < hatched; i++) {
                    Zombie zombie = summon(test, player, i % 2 == 0, true);
                    if (zombie.getMainHandItem().is(Items.TRIDENT)) tridents++;
                    zombie.discard();
                }
                test.assertTrue(tridents >= 25 && tridents <= 80,
                        "About a quarter of hatched drowned hold a trident, got " + tridents + "/" + hatched);
            } finally { clean(player); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void eggCannotEditSpawnerOrBeReusedAfterNewSortie(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(player, "zombie");
                var egg = MonsterCompanions.egg(player, false, dev.hardrush.monster.MonsterForm.ZOMBIE);
                player.setItemInHand(InteractionHand.MAIN_HAND, egg);
                var spawner = player.blockPosition().east(2);
                player.level().setBlockAndUpdate(spawner, Blocks.SPAWNER.defaultBlockState());
                test.assertTrue(!MonsterCompanions.useOn(player, InteractionHand.MAIN_HAND, hit(spawner)), "Bound egg does not mutate spawners");
                test.assertValueEqual(egg.getCount(), 1, "Rejected spawner use does not consume the egg");
                player.level().setBlockAndUpdate(spawner, Blocks.AIR.defaultBlockState());
                MonsterRoles.clear(player);
                MonsterRoles.select(player, "zombie");
                player.setItemInHand(InteractionHand.MAIN_HAND, egg);
                test.assertTrue(!MonsterCompanions.useOn(player, InteractionHand.MAIN_HAND, hit(spawner.below())), "Old sortie egg cannot be reused");
                test.assertValueEqual(egg.getCount(), 1, "Rejected stale egg is not consumed");
            } finally { clean(player); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void airUseRequiresSourceLiquidAndSpawnsOneDrowned(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            var water = owner.blockPosition().east(2);
            try {
                MonsterRoles.select(owner, "zombie");
                var egg = MonsterCompanions.egg(owner, false, dev.hardrush.monster.MonsterForm.DROWNED);
                owner.setItemInHand(InteractionHand.MAIN_HAND, egg);
                owner.setXRot(-90);
                test.assertTrue(!MonsterCompanions.use(owner, InteractionHand.MAIN_HAND), "Ordinary air never spawns a companion");
                test.assertValueEqual(egg.getCount(), 1, "Air rejection does not consume the egg");
                owner.level().setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
                // The vanilla POV ray uses head yaw; simulated transport must update both body and head.
                owner.setYRot(-90); owner.setYHeadRot(-90); owner.setXRot(40);
                test.assertTrue(MonsterCompanions.use(owner, InteractionHand.MAIN_HAND), "Native source-liquid raycast accepts a water surface");
                var drowned = owner.level().getEntitiesOfClass(Drowned.class, owner.getBoundingBox().inflate(8)).stream()
                        .filter(mob -> owner.getUUID().equals(MonsterCompanions.owner(mob))).toList();
                test.assertValueEqual(drowned.size(), 1, "Water-surface use creates exactly one drowned");
                test.assertTrue(!drowned.getFirst().isBaby(), "Water-surface spawn retains age");
            } finally {
                owner.level().setBlockAndUpdate(water, Blocks.AIR.defaultBlockState());
                clean(owner);
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void companionsIgnoreOwnerAndRequireAnOrderForOtherMonsters(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        var other = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(owner, "zombie");
                MonsterRoles.select(other, "skeleton");
                other.teleportTo(owner.getX() - 2, owner.getY(), owner.getZ());
                var zombie = summon(test, owner, false, false);
                zombie.setTarget(owner);
                test.assertTrue(zombie.getTarget() == null, "Companions cannot target their owner");
                zombie.setTarget(other);
                test.assertTrue(zombie.getTarget() == null, "Companions do not automatically hunt monster players");
                MonsterCompanions.onOwnerAttack(owner, other);
                test.assertTrue(zombie.getTarget() == other, "A successful-owner-attack order permits a monster target");
                zombie.setTarget(null);
                var cow = EntityTypes.COW.create(owner.level(), EntitySpawnReason.COMMAND);
                cow.snapTo(owner.getX(), owner.getY(), owner.getZ() + 2, 0, 0);
                owner.level().addFreshEntity(cow);
                test.assertTrue(cow.hurtServer(owner.level(), owner.damageSources().mobAttack(MonsterRoles.nativeModel(owner)), 1), "Owner deals actual damage");
                test.assertTrue(zombie.getTarget() == cow, "AFTER_DAMAGE orders companions to the owner's ordinary-mob target");
                cow.discard();
            } finally { clean(owner); clean(other); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void conversionAndInfectionKeepImmutableOwnerAndCombatOrigin(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(owner, "zombie");
                var zombie = summon(test, owner, false, false);
                var frozen = new FrozenMonsterSource(UUID.randomUUID(), owner.getUUID(), 2, 3, true);
                ((MonsterSourceHolder) zombie).hardrush$stampMonsterSource(frozen);
                var origin = new CombatOrigin(frozen.roundId(), UUID.randomUUID(),
                        new CombatActor(owner.getUUID(), ParticipantRole.MONSTER_DEPLOYED, 2, 3),
                        AttackKind.SUMMON, Optional.of(zombie.getUUID()), List.of());
                ((CombatOriginHolder) zombie).hardrush$sealCombatOrigin(Optional.of(origin));
                var drowned = zombie.convertTo(EntityTypes.DROWNED, ConversionParams.single(zombie, true, true), ignored -> {});
                test.assertTrue(drowned != null && owner.getUUID().equals(MonsterCompanions.owner(drowned)), "Water conversion retains owner");
                test.assertTrue(MonsterCombatRuntime.source(drowned).orElseThrow().equals(frozen), "Conversion preserves frozen monster combat source");
                var childOrigin = CombatRuntime.originOf(drowned).orElseThrow();
                test.assertTrue(childOrigin.actor().equals(origin.actor()) && childOrigin.directEntityId().orElseThrow().equals(drowned.getUUID()), "Converted combat source keeps identity and binds its new entity ID");
                var villager = EntityTypes.VILLAGER.create(owner.level(), EntitySpawnReason.COMMAND);
                villager.snapTo(owner.getX(), owner.getY(), owner.getZ() + 2, 0, 0);
                owner.level().addFreshEntity(villager);
                test.assertTrue(drowned.convertVillagerToZombieVillager(owner.level(), villager), "Native villager infection remains enabled");
                var infected = owner.level().getEntitiesOfClass(ZombieVillager.class, owner.getBoundingBox().inflate(8)).stream()
                        .filter(mob -> owner.getUUID().equals(MonsterCompanions.owner(mob))).findFirst().orElseThrow();
                test.assertTrue(MonsterCombatRuntime.source(infected).orElseThrow().equals(frozen), "Infection inherits the attacker's immutable source");
                test.assertTrue(CombatRuntime.originOf(infected).orElseThrow().actor().equals(origin.actor()), "Infection preserves combat actor");
                var cured = infected.convertTo(EntityTypes.VILLAGER, ConversionParams.single(infected, true, true), ignored -> {});
                try {
                    test.assertTrue(cured != null && MonsterCompanions.owner(cured) == null
                            && MonsterCompanions.event(cured) == null, "Curing removes all companion ownership");
                    test.assertTrue(MonsterCombatRuntime.source(cured).isEmpty() && CombatRuntime.originOf(cured).isEmpty(), "Curing ends the inherited combat lineage");
                    MonsterRoles.clear(owner);
                    test.assertTrue(cured.isAlive() && !MonsterCompanions.isDismissing(cured), "An ordinary cured villager survives the owner's departure");
                } finally { if (cured != null) cured.discard(); }
            } finally { clean(owner); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void ordinaryDeathDropsEquipmentButDismissalAndOldLoadsDoNot(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(owner, "zombie");
                var ordinary = summon(test, owner, false, false);
                ordinary.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
                ordinary.setGuaranteedDrop(EquipmentSlot.MAINHAND);
                test.assertTrue(ordinary.hurtServer(owner.level(), human.damageSources().playerAttack(human), 1000), "Ordinary lethal combat succeeds");
                test.assertTrue(owner.level().getEntitiesOfClass(ItemEntity.class, owner.getBoundingBox().inflate(8)).stream()
                        .anyMatch(item -> item.getItem().is(Items.DIAMOND_SWORD)), "Native equipment drop remains enabled");
                ordinary.discard();
                for (var item : owner.level().getEntitiesOfClass(ItemEntity.class, owner.getBoundingBox().inflate(8))) item.discard();
                var dismissed = summon(test, owner, false, false);
                dismissed.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_SWORD));
                dismissed.setGuaranteedDrop(EquipmentSlot.MAINHAND);
                var unloaded = EntityTypes.ZOMBIE.create(owner.level(), EntitySpawnReason.COMMAND);
                MonsterCompanions.inherit(dismissed, unloaded);
                unloaded.snapTo(owner.getX(), owner.getY(), owner.getZ() + 3, 0, 0);
                MonsterRoles.clear(owner);
                test.assertTrue(dismissed.isDeadOrDying() && MonsterCompanions.isDismissing(dismissed), "Leaving an outing immediately starts companion death");
                test.assertTrue(owner.level().getEntitiesOfClass(ItemEntity.class, owner.getBoundingBox().inflate(8)).isEmpty(), "Dismissal drops no equipment or loot");
                MonsterRoles.select(owner, "zombie");
                owner.level().addFreshEntity(unloaded);
                test.assertTrue(unloaded.isDeadOrDying() && MonsterCompanions.isDismissing(unloaded), "Loading a previous outing's companion rejects its old binding");
            } finally { clean(owner); clean(human); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void newReinforcementChickenInheritsButBorrowedChickenRemainsOrdinary(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            var borrowed = EntityTypes.CHICKEN.create(owner.level(), EntitySpawnReason.COMMAND);
            try {
                owner.level().getEntitiesOfClass(Chicken.class, owner.getBoundingBox().inflate(8)).forEach(Entity::discard);
                MonsterRoles.select(owner, "zombie");
                var ancestor = summon(test, owner, false, false);
                var frozen = new FrozenMonsterSource(UUID.randomUUID(), owner.getUUID(), 4, 5, true);
                ((MonsterSourceHolder) ancestor).hardrush$stampMonsterSource(frozen);
                var newborn = EntityTypes.ZOMBIE.create(owner.level(), EntitySpawnReason.REINFORCEMENT);
                newborn.snapTo(owner.getX() - 2, owner.getY(), owner.getZ(), 0, 0);
                MonsterCompanions.inherit(ancestor, newborn);
                // Native draws: handedness, pickup, reject existing-chicken branch, accept new-chicken branch.
                newborn.finalizeSpawn(spawnLevel(owner, .5f, .5f, .5f, 0),
                        owner.level().getCurrentDifficultyAt(newborn.blockPosition()), EntitySpawnReason.REINFORCEMENT,
                        new Zombie.ZombieGroupData(true, true));
                owner.level().addFreshEntity(newborn);
                test.assertTrue(newborn.getVehicle() instanceof Chicken, "The native reinforcement path creates its jockey mount");
                var generated = (Chicken) newborn.getVehicle();
                test.assertValueEqual(MonsterCompanions.owner(generated), owner.getUUID(), "A newly created mount inherits the sortie owner");
                test.assertValueEqual(MonsterCompanions.event(generated), MonsterCompanions.event(ancestor), "A new mount keeps the ancestor event");
                test.assertValueEqual(MonsterCombatRuntime.source(generated).orElseThrow(), frozen, "The mount preserves its ancestor's frozen combat source");
                borrowed.snapTo(owner.getX(), owner.getY(), owner.getZ() + 3, 0, 0);
                owner.level().addFreshEntity(borrowed);
                var rider = EntityTypes.ZOMBIE.create(owner.level(), EntitySpawnReason.REINFORCEMENT);
                rider.snapTo(owner.getX(), owner.getY(), owner.getZ() + 2, 0, 0);
                MonsterCompanions.inherit(ancestor, rider);
                rider.finalizeSpawn(spawnLevel(owner, .5f, .5f, 0),
                        owner.level().getCurrentDifficultyAt(rider.blockPosition()), EntitySpawnReason.REINFORCEMENT,
                        new Zombie.ZombieGroupData(true, true));
                owner.level().addFreshEntity(rider);
                test.assertTrue(rider.getVehicle() == borrowed, "The alternate native branch borrows an existing chicken");
                test.assertTrue(MonsterCompanions.owner(borrowed) == null, "Borrowing never takes ownership of an ordinary chicken");
                MonsterRoles.clear(owner);
                test.assertTrue(generated.isDeadOrDying() && MonsterCompanions.isDismissing(generated), "A generated mount is cleaned up with the whole sortie");
                test.assertTrue(borrowed.isAlive() && !MonsterCompanions.isDismissing(borrowed), "An existing ordinary mount survives departure");
            } finally { borrowed.discard(); clean(owner); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void distantCompanionFollowsIntoLoadedSafeSpace(GameTestHelper test) { assertFollows(test, false); }

    /** A drowned's native navigation is amphibious, not ground; it must follow all the same. */
    @GameTest(maxTicks = 200)
    public void distantDrownedCompanionFollows(GameTestHelper test) { assertFollows(test, true); }

    private static void assertFollows(GameTestHelper test, boolean drowned) {
        var owner = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(owner, "zombie");
                var zombie = summon(test, owner, false, drowned);
                ((MonsterMobAccessor) zombie).hardrush$targetSelector().removeAllGoals(ignored -> true);
                zombie.setNoGravity(true);
                zombie.snapTo(owner.getX() + 18, owner.getY(), owner.getZ(), 0, 0);
                test.runAfterDelay(20, () -> {
                    try {
                        test.assertTrue(zombie.isAlive() && zombie.distanceToSqr(owner) < 64, "Follow goal reaches a safe nearby loaded position");
                        test.assertTrue(zombie.getTarget() == null, "Following never turns owner into a combat target");
                        test.succeed();
                    } finally { clean(owner); }
                });
            } catch (RuntimeException failure) { clean(owner); throw failure; }
        });
    }

    /** Hidden in a sealed burrow, its followers stay put: the only room nearby is the quarry's tunnel. */
    @GameTest(maxTicks = 200)
    public void followersWaitWhileTheOwnerHidesInABurrow(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(owner, "zombie");
                var zombie = summon(test, owner, false, false);
                ((MonsterMobAccessor) zombie).hardrush$goalSelector().removeAllGoals(ignored -> true);
                zombie.setNoGravity(true);
                var cell = owner.blockPosition();
                for (int y = 0; y < 2; y++) for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL)
                    owner.level().setBlockAndUpdate(cell.above(y).relative(side), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                dev.hardrush.hunt.HuntBurrows.entered(owner, owner.position());
                var far = owner.position().add(-18, 0, 0);
                zombie.snapTo(far.x, far.y, far.z, 0, 0);
                MonsterCompanions.regroup(owner);
                test.assertTrue(zombie.position().distanceTo(far) < 1, "A hidden owner's follower is not brought into the tunnel");
                owner.level().setBlockAndUpdate(cell.east(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                owner.level().setBlockAndUpdate(cell.east().above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                MonsterCompanions.regroup(owner);
                test.assertTrue(zombie.distanceToSqr(owner) < 64, "Once the wall is open the follower comes along again");
                for (int y = 0; y < 2; y++) for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL)
                    owner.level().setBlockAndUpdate(cell.above(y).relative(side), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                test.succeed();
            } finally { clean(owner); }
        });
    }

    /**
     * A baby zombie fits a passage one block high: sent after a quarry at the far end of a six-block crawlway, it goes
     * through and reaches it. Regression only (no code makes it so); the quarry waits in a small two-high chamber.
     */
    @GameTest(maxTicks = 400)
    public void aBabyZombieFollowsThroughACrawlway(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        var level = owner.level();
        var origin = owner.blockPosition();
        var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
        TestTeardown.atEnd(test, () -> {
            cow.discard();
            for (var pos : BlockPos.betweenClosed(origin.offset(3, 0, -2), origin.offset(12, 2, 2)))
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            clean(owner);
        });
        Zombie[] baby = new Zombie[1];
        test.startSequence().thenIdle(80)
                .thenExecute(() -> {
                    // Rock east of the arena: a crawlway x+3..x+8 one block high, then a chamber x+9..x+10 two high.
                    for (var pos : BlockPos.betweenClosed(origin.offset(3, -1, -2), origin.offset(12, 2, 2)))
                        level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
                    for (int x = 3; x <= 8; x++) level.setBlockAndUpdate(origin.offset(x, 0, 0), Blocks.AIR.defaultBlockState());
                    for (int x = 9; x <= 10; x++) for (int y = 0; y < 2; y++) level.setBlockAndUpdate(origin.offset(x, y, 0), Blocks.AIR.defaultBlockState());
                    cow.snapTo(origin.getX() + 10.5, origin.getY(), origin.getZ() + .5, -90, 0);
                    cow.setNoAi(true);
                    level.addFreshEntity(cow);
                    MonsterRoles.select(owner, "zombie");
                    baby[0] = summon(test, owner, true, false);
                    test.assertTrue(baby[0].isBaby(), "A baby zombie companion");
                    MonsterCompanions.onOwnerAttack(owner, cow);
                    test.assertTrue(baby[0].getTarget() == cow, "The owner's order sends it after the quarry");
                })
                .thenWaitUntil(() -> test.assertTrue(baby[0].isAlive() && (baby[0].distanceTo(cow) <= 1.5 || cow.getHealth() < cow.getMaxHealth()),
                        "The baby zombie comes through the crawlway to the quarry: at " + baby[0].position()))
                .thenExecute(() -> test.assertTrue(baby[0].getX() > origin.getX() + 3, "It went into the rock, through the crawlway"))
                .thenSucceed();
    }

    /** A retrack lands the owner far away; every follower comes along before its old chunks can unload. */
    @GameTest(maxTicks = 200)
    public void retrackRegroupsFollowersBesideOwner(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(owner, "zombie");
                var zombie = summon(test, owner, false, false);
                var drowned = summon(test, owner, true, true);
                var victim = EntityTypes.CHICKEN.create(owner.level(), EntitySpawnReason.COMMAND);
                victim.snapTo(owner.getX() - 20, owner.getY(), owner.getZ(), 0, 0);
                victim.setNoAi(true); victim.setNoGravity(true);
                owner.level().addFreshEntity(victim);
                for (var companion : List.of(zombie, drowned)) {
                    ((MonsterMobAccessor) companion).hardrush$goalSelector().removeAllGoals(ignored -> true);
                    ((MonsterMobAccessor) companion).hardrush$targetSelector().removeAllGoals(ignored -> true);
                    companion.setNoGravity(true);
                    companion.snapTo(owner.getX() - 18, owner.getY(), owner.getZ(), 0, 0);
                    companion.setTarget(victim);
                }
                MonsterCompanions.regroup(owner);
                for (var companion : List.of(zombie, drowned)) {
                    test.assertTrue(companion.isAlive() && companion.distanceToSqr(owner) < 64, "Regroup lands each follower beside its owner");
                    test.assertTrue(companion.getTarget() == null, "A regrouped follower drops the fight it left behind");
                }
                victim.discard();
                test.succeed();
            } finally { clean(owner); }
        });
    }

    /**
     * A retrack into another dimension: each follower travels as vanilla's fresh copy of itself, beside its owner
     * and still this sortie's companion, with its combat lineage and equipment intact.
     */
    @GameTest(maxTicks = 400)
    public void retrackRegroupsFollowersAcrossDimensions(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        var nether = owner.level().getServer().getLevel(Level.NETHER);
        // The owner is teleported straight onto a smooth stone floor of its own in the GameTest nether; nothing derives
        // the landing from the owner's position. clean() discards items within 24 blocks of the owner, so other arenas'
        // boxes stay 24 blocks away.
        var arena = TestArenas.claim(test, nether, TestArenas.Arena.Spec.square(6).floor(99, Blocks.SMOOTH_STONE.defaultBlockState()).clearance(24));
        var landing = arena.origin();
        TestTeardown.atEnd(test, () -> clean(owner));
        var frozen = new FrozenMonsterSource(UUID.randomUUID(), owner.getUUID(), 6, 7, true);
        var travellers = new java.util.LinkedHashMap<UUID, CombatOrigin>();
        var held = new java.util.HashMap<UUID, ItemStack>();
        test.startSequence()
                .thenIdle(80)
                .thenWaitUntil(() -> test.assertTrue(arena.entitiesTicking(), "The Nether landing is loaded and simulated"))
                .thenExecute(() -> {
                    MonsterRoles.select(owner, "zombie");
                    for (boolean drowned : List.of(false, true)) {
                        var companion = summon(test, owner, false, drowned);
                        ((MonsterSourceHolder) companion).hardrush$stampMonsterSource(frozen);
                        var origin = new CombatOrigin(frozen.roundId(), UUID.randomUUID(),
                                new CombatActor(owner.getUUID(), ParticipantRole.MONSTER_DEPLOYED, 6, 7),
                                AttackKind.SUMMON, Optional.of(companion.getUUID()), List.of());
                        ((CombatOriginHolder) companion).hardrush$sealCombatOrigin(Optional.of(origin));
                        travellers.put(companion.getUUID(), origin);
                        if (drowned) companion.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.TRIDENT));
                        held.put(companion.getUUID(), companion.getMainHandItem().copy());
                    }
                    var left = travellers.keySet().stream().map(id -> (Zombie) owner.level().getEntity(id)).toList();
                    var events = left.stream().map(MonsterCompanions::event).toList();
                    owner.teleportTo(nether, landing.getX() + .5, landing.getY(), landing.getZ() + .5, Set.of(), 0, 0, true);
                    MonsterCompanions.regroup(owner);
                    for (int i = 0; i < left.size(); i++) {
                        var original = left.get(i);
                        test.assertTrue(original.isRemoved(), "The follower leaves its old dimension");
                        var copy = nether.getEntity(original.getUUID());
                        test.assertTrue(copy instanceof Zombie && copy.getClass() == original.getClass() && copy.isAlive()
                                && copy.distanceToSqr(owner) < 64, "Each follower arrives beside its owner in the new dimension");
                        var arrived = (Zombie) copy;
                        test.assertTrue(owner.getUUID().equals(MonsterCompanions.owner(arrived))
                                && events.get(i).equals(MonsterCompanions.event(arrived)), "The copy keeps its owner and creation event");
                        test.assertTrue(MonsterCombatRuntime.source(arrived).orElseThrow().equals(frozen)
                                && CombatRuntime.originOf(arrived).orElseThrow().equals(travellers.get(arrived.getUUID())),
                                "The copy keeps its frozen combat source and sealed combat origin");
                        test.assertTrue(((MonsterMobAccessor) arrived).hardrush$goalSelector().getAvailableGoals().stream()
                                .anyMatch(goal -> goal.getGoal().getClass().getSimpleName().equals("CompanionFollowGoal")),
                                "Loading the copy configures it to follow again");
                        test.assertTrue(ItemStack.matches(arrived.getMainHandItem(), held.get(arrived.getUUID())),
                                "The copy keeps whatever its hand held, a drowned's trident included");
                    }
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    for (var id : travellers.keySet()) {
                        var arrived = nether.getEntity(id);
                        test.assertTrue(arrived != null && arrived.isAlive() && !MonsterCompanions.isDismissing(arrived),
                                "The copy's sortie binding still matches, so the companion sweep keeps it");
                    }
                })
                .thenSucceed();
    }

    /** Loaded but outside simulation: goals no longer run there, so the companion is fetched instead. */
    @GameTest(maxTicks = 600)
    public void companionLeftOutsideSimulationCatchesUp(GameTestHelper test) {
        var owner = MonsterRoleGameTest.actor(test);
        var level = owner.level();
        // Stays off the arena band on purpose: the chunk must be loaded yet outside every player's simulation distance
        // and every ticking arena, and the band keeps fixture players and ticking arenas side by side. A loading-only
        // ticket loads it in the background while the test idles, so the server thread never waits for it.
        var far = new BlockPos(owner.getBlockX(), 150, -4096);
        var farChunk = new ChunkPos(far.getX() >> 4, far.getZ() >> 4);
        level.getChunkSource().addTicketWithRadius(LOADED_ONLY, farChunk, 1);
        TestTeardown.atEnd(test, () -> { level.getChunkSource().removeTicketWithRadius(LOADED_ONLY, farChunk, 1); clean(owner); });
        Zombie[] drowned = new Zombie[1];
        test.startSequence().thenIdle(80)
                .thenWaitUntil(() -> test.assertTrue(level.areEntitiesLoaded(farChunk.pack()) && !level.isPositionEntityTicking(far),
                        "Fixture chunk is loaded without entity simulation"))
                .thenExecute(() -> {
                    MonsterRoles.select(owner, "zombie");
                    drowned[0] = summon(test, owner, false, true);
                    ((MonsterMobAccessor) drowned[0]).hardrush$targetSelector().removeAllGoals(ignored -> true);
                    drowned[0].setNoGravity(true);
                    drowned[0].snapTo(far.getX() + .5, far.getY(), far.getZ() + .5, 0, 0);
                })
                .thenWaitUntil(() -> test.assertTrue(drowned[0].isAlive() && drowned[0].distanceToSqr(owner) < 64,
                        "A follower outside entity simulation is brought back beside its owner"))
                .thenSucceed();
    }
    private static final TicketType LOADED_ONLY = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);

    private static Zombie summon(GameTestHelper test, ServerPlayer owner, boolean baby, boolean drowned) {
        var floor = owner.blockPosition().east(2).below();
        owner.setItemInHand(InteractionHand.MAIN_HAND, MonsterCompanions.egg(owner, baby, drowned ? dev.hardrush.monster.MonsterForm.DROWNED : dev.hardrush.monster.MonsterForm.ZOMBIE));
        long before = owner.level().getEntitiesOfClass(Zombie.class, owner.getBoundingBox().inflate(8)).stream()
                .filter(zombie -> owner.getUUID().equals(MonsterCompanions.owner(zombie))).count();
        test.assertTrue(MonsterCompanions.useOn(owner, InteractionHand.MAIN_HAND, hit(floor)), "Bound egg spawns on a safe floor");
        var all = owner.level().getEntitiesOfClass(Zombie.class, owner.getBoundingBox().inflate(8)).stream()
                .filter(zombie -> owner.getUUID().equals(MonsterCompanions.owner(zombie))).toList();
        test.assertValueEqual((long) all.size(), before + 1, "Each egg creates exactly one owned zombie");
        return all.getLast();
    }
    private static BlockHitResult hit(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos).add(0, .5, 0), Direction.UP, pos, false);
    }
    private static ServerLevelAccessor spawnLevel(ServerPlayer owner, float... draws) {
        var random = new LegacyRandomSource(1) {
            private int index;
            @Override public float nextFloat() { return index < draws.length ? draws[index++] : .99f; }
        };
        return (ServerLevelAccessor) Proxy.newProxyInstance(ServerLevelAccessor.class.getClassLoader(),
                new Class<?>[]{ServerLevelAccessor.class}, (proxy, method, args) ->
                        method.getName().equals("getRandom") ? random : method.invoke(owner.level(), args));
    }
    private static void clean(ServerPlayer player) {
        for (var entity : player.level().getEntitiesOfClass(Entity.class, player.getBoundingBox().inflate(24)))
            if (!(entity instanceof ServerPlayer) && (player.getUUID().equals(MonsterCompanions.owner(entity)) || entity instanceof ItemEntity)) entity.discard();
        MonsterRoleGameTest.remove(player);
    }
}
