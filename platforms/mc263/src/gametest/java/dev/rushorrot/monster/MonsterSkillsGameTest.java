package dev.rushorrot.monster;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestEnvironments;
import dev.rushorrot.monster.mixin.MonsterLivingAccessor;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.combat.MonsterCombatRuntime;
import java.util.*;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/** Native species effects and persistence, using native players with simulated transport only. */
public final class MonsterSkillsGameTest {
    private record Shot(AbstractArrow arrow, long nanos, Vec3 direction) {}
    private static final Map<UUID, List<Shot>> SHOTS = new HashMap<>();
    static {
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof AbstractArrow arrow && arrow.getOwner() != null) {
                var shots = SHOTS.get(arrow.getOwner().getUUID());
                if (shots != null) shots.add(new Shot(arrow, System.nanoTime(), arrow.getDeltaMovement().normalize()));
            }
        });
    }

    @GameTest(maxTicks = 400)
    public void eggsSaveLoadKeepNativeStateAndOldSortiesDieWithoutLoot(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            var children = new ArrayList<Zombie>();
            var unloaded = new ArrayList<Zombie>();
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "zombie");
                for (boolean baby : List.of(true, false)) {
                    f.owner.setItemInHand(InteractionHand.MAIN_HAND, MonsterCompanions.egg(f.owner, baby, MonsterForm.ZOMBIE));
                    var floor = f.owner.blockPosition().offset(baby ? 2 : -2, -1, 0);
                    test.assertTrue(MonsterCompanions.useOn(f.owner, InteractionHand.MAIN_HAND,
                            new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0),
                                    net.minecraft.core.Direction.UP, floor, false)), "One egg spawns one native companion");
                }
                children.addAll(f.level.getEntitiesOfClass(Zombie.class, f.owner.getBoundingBox().inflate(8)).stream()
                        .filter(child -> f.owner.getUUID().equals(MonsterCompanions.owner(child))).toList());
                test.assertValueEqual(children.size(), 2, "Two eggs create exactly two companions");
                test.assertValueEqual(children.stream().filter(Zombie::isBaby).count(), 1L, "One child is young and the other is adult");
                test.assertTrue(!MonsterCompanions.event(children.getFirst()).equals(MonsterCompanions.event(children.getLast())),
                        "Each consumed egg gets its own creation event");
                for (var child : children) {
                    test.assertTrue(!child.isPersistenceRequired() && !child.requiresCustomPersistence(),
                            "Ownership does not disable natural despawn");
                    var frozen = MonsterCombatRuntime.source(child).orElseThrow();
                    var saved = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, f.level.registryAccess());
                    child.saveWithoutId(saved);
                    var restored = EntityTypes.ZOMBIE.create(f.level, EntitySpawnReason.LOAD);
                    restored.load(TagValueInput.create(ProblemReporter.DISCARDING, f.level.registryAccess(), saved.buildResult()));
                    MonsterCompanions.configure(restored);
                    test.assertValueEqual(MonsterCompanions.event(restored), MonsterCompanions.event(child), "Native save/load retains the creation event");
                    test.assertValueEqual(MonsterCompanions.owner(restored), f.owner.getUUID(), "Native save/load retains the owner");
                    test.assertValueEqual(MonsterCombatRuntime.source(restored).orElseThrow(), frozen,
                            "Native save/load retains round, owner life and sortie");
                    test.assertValueEqual(restored.isBaby(), child.isBaby(), "Native save/load retains exact age");
                    test.assertValueEqual(restored.getAttributeValue(Attributes.SPAWN_REINFORCEMENTS_CHANCE),
                            child.getAttributeValue(Attributes.SPAWN_REINFORCEMENTS_CHANCE), "Reload preserves native reinforcement chance");
                    for (var slot : EquipmentSlot.values()) test.assertTrue(ItemStack.matches(restored.getItemBySlot(slot), child.getItemBySlot(slot)),
                            "Reload preserves randomized native equipment");
                    restored.setTarget(f.owner);
                    test.assertTrue(restored.getTarget() == null, "The owner is never a legal target");
                    unloaded.add(restored);
                    var natural = EntityTypes.ZOMBIE.create(f.level, EntitySpawnReason.LOAD);
                    natural.load(TagValueInput.create(ProblemReporter.DISCARDING, f.level.registryAccess(), saved.buildResult()));
                    natural.setPosRaw(f.owner.getX() + 10000, f.owner.getY(), f.owner.getZ());
                    natural.checkDespawn();
                    test.assertTrue(natural.isRemoved(), "Native far-distance despawn still removes an owned companion");
                }
                var lootArea = f.owner.getBoundingBox().inflate(12);
                var ordinary = children.getFirst();
                ordinary.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
                ordinary.setGuaranteedDrop(EquipmentSlot.MAINHAND);
                ordinary.hurtServer(f.level, f.level.damageSources().playerAttack(f.target), 1000);
                test.assertTrue(f.level.getEntitiesOfClass(ItemEntity.class, lootArea).stream()
                        .anyMatch(item -> item.getItem().is(Items.DIAMOND_SWORD)), "Ordinary combat death restores native equipment drops");
                int items = f.level.getEntitiesOfClass(ItemEntity.class, lootArea).size();
                int xp = f.level.getEntitiesOfClass(ExperienceOrb.class, lootArea).size();
                var dismissed = children.getLast();
                dismissed.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_SWORD));
                dismissed.setGuaranteedDrop(EquipmentSlot.MAINHAND);
                f.participants.put(f.owner.getUUID(), f.participants.get(f.owner.getUUID())
                        .withRole(ParticipantRole.HUMAN_ACTIVE).withSession("revived-offline", false));
                MonsterRoles.clear(f.owner);
                test.assertTrue(dismissed.isDeadOrDying() && MonsterCompanions.isDismissing(dismissed), "Leaving the sortie kills loaded companions");
                test.assertValueEqual(f.level.getEntitiesOfClass(ItemEntity.class, lootArea).size(), items, "Dismissal creates no new loot");
                test.assertValueEqual(f.level.getEntitiesOfClass(ExperienceOrb.class, lootArea).size(), xp, "Dismissal creates no new XP");
                children.forEach(Entity::discard);
                for (var restored : unloaded) {
                    f.level.addFreshEntity(restored);
                    test.assertTrue(restored.isDeadOrDying() && MonsterCompanions.isDismissing(restored), "An old saved outing is rejected on entity load");
                    restored.setTarget(f.target);
                    test.assertTrue(restored.getTarget() == null, "An invalid old sortie cannot regain a target");
                }
            } finally {
                children.forEach(Entity::discard); unloaded.forEach(Entity::discard);
                f.level.getEntitiesOfClass(ItemEntity.class, f.owner.getBoundingBox().inflate(12)).forEach(Entity::discard);
                f.close();
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void nativeBabyNavigationPursuesLegalHumanWithoutAttackingItsOwner(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            var children = new ArrayList<Zombie>();
            var origins = new HashMap<UUID, Vec3>();
            // Keep native entity ticks within this temporary round so unrelated test commits
            // cannot clear the owner. Native melee retry cooldowns also need advancing world time.
            try (var ignored = f.installCombat()) {
                for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++)
                    f.level.setBlockAndUpdate(BlockPos.containing(f.center).offset(dx, 3, dz), Blocks.STONE.defaultBlockState());
                f.target.teleportTo(f.center.x, f.center.y, f.center.z + 60);
                f.target.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000); f.target.setHealth(1000);
                MonsterRoles.select(f.owner, "zombie");
                for (boolean baby : List.of(true, false)) {
                    f.owner.setItemInHand(InteractionHand.MAIN_HAND, MonsterCompanions.egg(f.owner, baby, MonsterForm.ZOMBIE));
                    var floor = f.owner.blockPosition().offset(baby ? 2 : -2, -1, 0);
                    test.assertTrue(MonsterCompanions.useOn(f.owner, InteractionHand.MAIN_HAND,
                            new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0),
                                    net.minecraft.core.Direction.UP, floor, false)), "The adult and baby spawn under a roof");
                }
                children.addAll(f.level.getEntitiesOfClass(Zombie.class, f.owner.getBoundingBox().inflate(8)).stream()
                        .filter(child -> f.owner.getUUID().equals(MonsterCompanions.owner(child))).toList());
                test.assertValueEqual(children.size(), 2, "The AI sample has two real native companions");
                for (var child : children) {
                    test.assertFalse(child.isNoAi(), "The sample retains native zombie AI");
                    origins.put(child.getUUID(), child.position());
                }
                boolean pursued = false;
                var clock = (net.minecraft.world.level.storage.ServerLevelData) f.level.getLevelData();
                long savedTime = clock.getGameTime();
                try {
                    for (int tick = 0; tick < 200 && !pursued; tick++) {
                        clock.setGameTime(savedTime + tick + 1);
                        test.assertValueEqual(f.level.getGameTime(), savedTime + tick + 1,
                                "The isolated AI step advances the native 20-tick melee retry clock");
                        // First let native melee record a no-target check, then introduce the human.
                        // This deterministically exercises its retry clock instead of depending on random goal order.
                        if (tick == 5) f.target.teleportTo(f.center.x, f.center.y, f.center.z + 6);
                        for (var child : children) f.level.tickNonPassenger(child);
                        pursued = children.stream().anyMatch(child -> child.getTarget() == f.target
                                && child.getNavigation().isInProgress()
                                && ((dev.rushorrot.monster.mixin.MonsterMobAccessor) child).ror$goalSelector().getAvailableGoals().stream()
                                    .anyMatch(goal -> goal.isRunning() && goal.getGoal() instanceof net.minecraft.world.entity.ai.goal.MeleeAttackGoal)
                                && child.distanceToSqr(f.target) < origins.get(child.getUUID()).distanceToSqr(f.target.position())
                                && child.position().subtract(origins.get(child.getUUID())).horizontalDistanceSqr() > 1);
                    }
                } finally { clock.setGameTime(savedTime); }
                test.assertTrue(pursued, "Native target selection and navigation pursue the legal human");
                for (var child : children) test.assertTrue(child.getTarget() != f.owner,
                        "Native AI never selects its owner even when the owner is closer");
                test.assertValueEqual(f.owner.getHealth(), f.owner.getMaxHealth(), "The owner receives no native companion melee damage");
            } finally { children.forEach(Entity::discard); f.close(); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 1800)
    public void burstUsesCurrentAimEveryTwoHundredMillisAndClearCancelsOnlyUnfiredArrows(GameTestHelper test) {
        var f = new Fixture(test, 2);
        var shots = new ArrayList<Shot>();
        var cancelled = new ArrayList<Shot>();
        SHOTS.put(f.owner.getUUID(), shots); SHOTS.put(f.target.getUUID(), cancelled);
        MonsterRoles.select(f.owner, "skeleton"); MonsterRoles.select(f.target, "skeleton");
        f.ready().thenExecute(() -> {
                    f.owner.setYRot(0); f.owner.setXRot(0);
                    test.assertTrue(MonsterBow.burst(f.owner), "The first shot is emitted immediately");
                    test.assertValueEqual(shots.size(), 1, "A burst emits exactly one immediate arrow");
                    f.owner.getInventory().setSelectedSlot(0);
                    test.assertFalse(MonsterRoles.useControl(f.owner, InteractionHand.MAIN_HAND), "Ordinary draw cannot overlap the burst");
                    MonsterBow.release(f.owner);
                    test.assertValueEqual(shots.size(), 1, "An ordinary release cannot add a burst arrow");
                    f.owner.setYRot(90);
                    test.assertTrue(MonsterBow.burst(f.target), "A second body's burst begins");
                    test.assertValueEqual(cancelled.size(), 1, "A second body's burst emits its immediate arrow");
                    var alreadyFired = cancelled.getFirst().arrow();
                    MonsterRoles.clear(f.target);
                    test.assertFalse(alreadyFired.isRemoved(), "Clearing a body preserves the already-fired arrow");
                    test.onEachTick(() -> { if (shots.size() == 2) f.owner.setYRot(180); });
                })
                .thenWaitUntil(() -> {
                    // GameTest may advance thousands of ticks per real second. Give
                    // the production monotonic 0.4-second scheduler real time to run;
                    // the assertions below still require both exact native intervals.
                    if (shots.size() < 3) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
                    test.assertValueEqual(shots.size(), 3, "The complete burst emits three arrows");
                })
                .thenExecute(() -> {
                    try {
                        test.assertValueEqual(cancelled.size(), 1, "Leaving the body cancels both still-unfired arrows");
                        for (int i = 1; i < 3; i++) test.assertTrue(shots.get(i).nanos() - shots.get(i - 1).nanos() >= 200_000_000L,
                                "Consecutive arrows respect the real 0.2-second interval");
                        test.assertTrue(shots.get(0).direction().z > .8 && shots.get(1).direction().x < -.8
                                        && shots.get(2).direction().z < -.8,
                                "Each shot uses the owner's current aim, with native scatter and no homing");
                        for (var shot : shots) {
                            test.assertValueEqual(shot.arrow().pickup, AbstractArrow.Pickup.DISALLOWED, "Role arrows cannot be farmed");
                            test.assertFalse(shot.arrow().isCritArrow(), "Native mob arrows do not acquire player full-draw critical damage");
                        }
                    } finally {
                        SHOTS.remove(f.owner.getUUID()); SHOTS.remove(f.target.getUUID());
                        shots.forEach(shot -> shot.arrow().discard()); cancelled.forEach(shot -> shot.arrow().discard()); f.close();
                    }
                }).thenSucceed();
    }

    @GameTest(maxTicks = 1800)
    public void sneakingReleaseLoosesVolleyWhileStandingOrCoolingReleaseShootsOnce(GameTestHelper test) {
        var f = new Fixture(test, 2);
        var shots = new ArrayList<Shot>();
        var single = new ArrayList<Shot>();
        SHOTS.put(f.owner.getUUID(), shots); SHOTS.put(f.target.getUUID(), single);
        var ownerClient = f.clients.get(f.owner.getUUID());
        MonsterRoles.select(f.owner, "skeleton"); MonsterRoles.select(f.target, "skeleton");
        test.assertFalse(f.owner.getInventory().contains(stack -> stack.is(Items.BONE)), "The volley needs no separate control item");
        f.ready().thenExecute(() -> {
            f.owner.setShiftKeyDown(true);
            test.assertTrue(MonsterRoles.useControl(f.owner, InteractionHand.MAIN_HAND), "A sneaking skeleton draws its bow natively");
            test.assertTrue(MonsterRoles.useControl(f.target, InteractionHand.MAIN_HAND), "A standing skeleton draws its bow natively");
        }).thenIdle(25).thenExecute(() -> {
            test.assertTrue(ownerClient.packets().stream().anyMatch(packet -> packet instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket sound
                    && sound.getSound().is(net.minecraft.sounds.SoundEvents.CROSSBOW_QUICK_CHARGE_3.unwrapKey().orElseThrow())),
                    "A ready sneaking full draw gives the owner a private cue");
            MonsterBow.release(f.owner); MonsterBow.release(f.target);
            test.assertValueEqual(shots.size(), 1, "A sneaking release looses the first volley arrow at once");
            test.assertTrue(MonsterRoles.status(f.owner).contains("burstRemaining=2"), "Two volley arrows follow");
            test.assertTrue(MonsterBow.volleying(f.owner), "The native body keeps its bow raised during the volley");
            test.assertTrue(MonsterBow.burstCooldownRemaining(f.owner) > 0, "The volley starts its cooldown");
            test.assertValueEqual(single.size(), 1, "A standing release is one ordinary arrow");
            test.assertTrue(MonsterRoles.status(f.target).contains("burstRemaining=0"), "A standing release starts no volley");
            test.assertValueEqual(MonsterBow.burstCooldownRemaining(f.target), 0L, "A standing release keeps the volley ready");
        }).thenWaitUntil(() -> {
            if (shots.size() < 3) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
            test.assertValueEqual(shots.size(), 3, "The volley completes with three arrows");
        }).thenIdle(45).thenExecute(() -> {
            test.assertFalse(MonsterBow.volleying(f.owner), "The raised bow lowers after the last arrow");
            test.assertTrue(MonsterRoles.useControl(f.owner, InteractionHand.MAIN_HAND), "The bow can be drawn while the volley cools down");
        }).thenIdle(25).thenExecute(() -> {
            try {
                MonsterBow.release(f.owner);
                test.assertValueEqual(shots.size(), 4, "A cooling sneaking release falls back to one ordinary arrow");
                test.assertTrue(MonsterRoles.status(f.owner).contains("burstRemaining=0"), "The fallback starts no volley");
            } finally {
                SHOTS.remove(f.owner.getUUID()); SHOTS.remove(f.target.getUUID());
                shots.forEach(shot -> shot.arrow().discard()); single.forEach(shot -> shot.arrow().discard()); f.close();
            }
        }).thenSucceed();
    }

    @GameTest(maxTicks = 400)
    public void ownerAloneSeesFormNamedBowWithReadyGlintAndCooldownBar(GameTestHelper test) {
        var f = new Fixture(test, 2);
        var ownerClient = f.clients.get(f.owner.getUUID());
        MonsterRoles.select(f.owner, "skeleton");
        int slot = f.owner.getInventory().getSelectedSlot();
        test.startSequence().thenIdle(2).thenExecute(() -> {
            var shown = shownBow(test, ownerClient.packets(), slot);
            test.assertValueEqual(shown.getHoverName().getString(), "骷髅之弓", "The owner sees the skeleton's bow name");
            test.assertFalse(shown.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME), "The bow is named like a native item, not an italic rename");
            test.assertValueEqual(shown.get(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE), Boolean.TRUE,
                    "A ready volley glints");
            test.assertFalse(shown.isBarVisible(), "A ready volley shows a full, hidden bar");
            var lore = shown.get(net.minecraft.core.component.DataComponents.LORE).lines();
            test.assertValueEqual(lore.get(0).getString(), MonsterBowDisplay.HOW_TO, "The bow explains the sneaking release");
            test.assertValueEqual(lore.get(1).getString(), "三连射已就绪", "The bow states readiness");
            test.assertValueEqual(lore.get(2).getString(), MonsterBowDisplay.UPGRADE_HINT, "A bow outside a formal sortie has no upgrades");
            test.assertValueEqual(MonsterBowDisplay.heldHint(f.owner, f.owner.getInventory().getItem(slot)).orElseThrow(),
                    MonsterBowDisplay.HOW_TO, "A ready bow in hand tells how to loose the volley");
            var real = f.owner.getInventory().getItem(slot);
            test.assertTrue(real.is(Items.BOW) && !real.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME) && !real.getHoverName().getString().equals("骷髅之弓")
                    && !real.has(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE)
                    && real.get(net.minecraft.core.component.DataComponents.LORE).lines().isEmpty() && real.getDamageValue() == 0,
                    "The authoritative bow stays vanilla");
            var observed = MonsterRoles.actualEquipment(f.owner, EquipmentSlot.MAINHAND);
            test.assertFalse(observed.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME), "Observers receive the real bow");
            test.assertFalse(observed.has(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE),
                    "Observers see no glint on a bow without upgrades, whatever the owner's volley glint says");
            assertWorldBowUndressed(test, f.owner);
            ownerClient.clearPackets();
            test.assertTrue(MonsterBow.burst(f.owner), "The volley starts");
        }).thenIdle(2).thenExecute(() -> {
            var shown = shownBow(test, ownerClient.packets(), slot);
            test.assertValueEqual(shown.get(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE), Boolean.FALSE,
                    "A cooling volley suppresses the glint");
            test.assertTrue(shown.isBarVisible() && shown.getBarWidth() >= 1 && shown.getBarWidth() < MonsterBowDisplay.BAR_WIDTH,
                    "The cooldown refills the durability bar");
            test.assertValueEqual(shown.get(net.minecraft.core.component.DataComponents.LORE).lines().get(1).getString(), "三连射冷却中",
                    "The bow states the cooldown");
            test.assertValueEqual(MonsterBowDisplay.heldHint(f.owner, f.owner.getInventory().getItem(slot)).orElseThrow(),
                    "三连射冷却中", "A cooling bow in hand says so instead of the usage");
            assertWorldBowUndressed(test, f.owner);
            ownerClient.clearPackets();
            MonsterRoles.convert(f.owner, MonsterForm.STRAY);
        }).thenIdle(2).thenExecute(() -> {
            try {
                test.assertValueEqual(shownBow(test, ownerClient.packets(), slot).getHoverName().getString(), "流浪者之弓", "Conversion renames the bow at once");
                MonsterRoles.clear(f.owner);
                var raw = new net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket(0, new ItemStack(Items.BOW));
                test.assertTrue(MonsterBowDisplay.rewrite(f.owner, raw) == raw, "A former monster receives authoritative bows");
            } finally { f.close(); }
        }).thenSucceed();
    }

    /** A server-side replay applies the observer view to the owner's inventory packets a second time. */
    @GameTest(maxTicks = 200)
    public void aSecondObserverViewKeepsTheOwnersDressedBow(GameTestHelper test) {
        var f = new Fixture(test, 2);
        MonsterRoles.select(f.owner, "skeleton");
        int slot = f.owner.getInventory().getSelectedSlot();
        test.startSequence().thenIdle(2).thenExecute(() -> {
            try {
                var server = f.level.getServer();
                var bow = f.owner.getInventory().getItem(slot);
                test.assertTrue(bow.is(Items.BOW), "The skeleton holds its bow");
                var menu = f.owner.inventoryMenu;
                List<Packet<?>> packets = List.of(
                        new net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket(slot, bow),
                        new net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket(bow),
                        new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(menu.containerId, menu.getStateId(),
                                net.minecraft.world.inventory.InventoryMenu.USE_ROW_SLOT_START + slot, bow),
                        new net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket(menu.containerId, menu.getStateId(),
                                menu.getItems(), bow));
                for (var packet : packets) {
                    var before = dev.rushorrot.gametest.PacketBytes.of(server, packet);
                    var once = dev.rushorrot.view.ObserverView.rewrite(f.owner, packet);
                    test.assertTrue(once != packet, "The owner's own bow is dressed: " + packet.getClass().getSimpleName());
                    test.assertValueEqual(dev.rushorrot.gametest.PacketBytes.of(server, dev.rushorrot.view.ObserverView.rewrite(f.owner, once)),
                            dev.rushorrot.gametest.PacketBytes.of(server, once),
                            "A second observer view keeps the dressed bow: " + packet.getClass().getSimpleName());
                    test.assertValueEqual(dev.rushorrot.gametest.PacketBytes.of(server, packet), before, "The shared packet is never mutated");
                }
            } finally { f.close(); }
        }).thenSucceed();
    }

    /**
     * A monster's bow arrow deals at most 19 before armour (docs/plan/骷髅专武.md §6), whatever its base damage; the
     * same arrow without the bow's mark is not capped. An unarmoured victim with a thousand health loses exactly what
     * reached armour.
     */
    @GameTest(maxTicks = 200)
    public void aMonsterBowArrowDealsAtMostNineteenBeforeArmour(GameTestHelper test) {
        var f = new Fixture(test, 2);
        MonsterRoles.select(f.owner, "skeleton");
        test.runAfterDelay(80, () -> {
            try {
                f.target.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
                for (boolean marked : List.of(true, false)) {
                    f.prepareVictim(4, false);
                    var arrow = EntityTypes.ARROW.create(f.level, EntitySpawnReason.COMMAND);
                    arrow.snapTo(f.center); arrow.setBaseDamage(1000);
                    if (marked) MonsterRoles.tagShot(arrow, f.owner, MonsterRoles.bowBody(f.owner));
                    // No owner: the hit is judged by the arrow alone, so the unmarked one is no monster player's either.
                    test.assertTrue(f.target.hurtServer(f.level, f.level.damageSources().arrow(arrow, arrow), 100),
                            "The arrow hurts the human: marked=" + marked);
                    float taken = 1000 - f.target.getHealth();
                    if (marked) test.assertValueEqual(taken, (float) BowProfile.MAX_ARROW_DAMAGE, "A monster's bow arrow is capped at 19");
                    else test.assertTrue(taken > BowProfile.MAX_ARROW_DAMAGE, "Any other arrow is not capped: " + taken);
                    arrow.discard();
                }
            } finally {
                f.target.getAttribute(Attributes.MAX_HEALTH).setBaseValue(20);
                f.close();
            }
            test.succeed();
        });
    }

    @GameTest
    public void everySkeletonFormNamesItsBowAndTheBarTracksTheCooldown(GameTestHelper test) {
        for (var form : MonsterForm.values())
            test.assertValueEqual(MonsterBowDisplay.bowName(form) != null, form.skeleton(), "Only skeleton forms carry a named bow: " + form);
        var bow = new ItemStack(Items.BOW);
        for (long remaining = 0; remaining <= 20_000; remaining += 250) {
            var look = MonsterBowDisplay.look(MonsterForm.SKELETON, remaining, 20_000, List.of(MonsterBowDisplay.UPGRADE_HINT));
            var shown = MonsterBowDisplay.dress(bow, look);
            if (remaining == 0) test.assertTrue(look.ready() && !shown.isBarVisible(), "A finished cooldown is a full bar");
            else test.assertTrue(!look.ready() && shown.isBarVisible() && shown.getBarWidth() == look.filled(),
                    "Each cooldown step shows exactly its bar pixel: " + remaining);
        }
        test.assertFalse(bow.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME) || bow.getHoverName().getString().equals("骷髅之弓"),
                "Dressing never mutates the source stack");
        test.succeed();
    }

    /** A bow picked up in the world carries no volley, so the owner sees it exactly as it is. */
    private static void assertWorldBowUndressed(GameTestHelper test, net.minecraft.server.level.ServerPlayer owner) {
        var world = new ItemStack(Items.BOW);
        world.setDamageValue(17);
        var raw = new net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket(4, world);
        test.assertTrue(MonsterBowDisplay.rewrite(owner, raw) == raw, "A picked-up world bow keeps its own name and durability");
        var cursor = new net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket(world);
        test.assertTrue(MonsterBowDisplay.rewrite(owner, cursor) == cursor, "A carried world bow keeps its own name and durability");
    }

    private static ItemStack shownBow(GameTestHelper test, List<Packet<?>> sent, int slot) {
        for (int i = sent.size() - 1; i >= 0; i--)
            if (sent.get(i) instanceof net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket packet
                    && packet.slot() == slot && packet.contents().is(Items.BOW)) return packet.contents();
        throw test.assertionException("The owner received no bow at slot " + slot);
    }

    /** The fuse runs over real server ticks, so mob griefing is off as this test's environment, not by its own hand. */
    @GameTest(maxTicks = 400, environment = TestEnvironments.NO_MOB_GRIEFING)
    public void creeperCanWalkDuringThirtyTickFuseAndDefeatCancelsPendingBlast(GameTestHelper test) {
        var f = new Fixture(test, 3);
        test.runAfterDelay(80, () -> {
            // This blast is about the fuse, not blocks: it must not crater the shared ground.
            test.assertFalse(f.level.getGameRules().get(GameRules.MOB_GRIEFING), "The environment keeps mob griefing off");
            MonsterRoles.select(f.owner, "creeper"); MonsterRoles.select(f.target, "creeper");
            var victim = f.players.get(2);
            victim.teleportTo(f.target.getX() + 2, f.target.getY(), f.target.getZ());
            double walkingSpeed = f.owner.getAttributeValue(Attributes.MOVEMENT_SPEED);
            Vec3 origin = f.owner.position();
            test.assertTrue(MonsterRoles.ignite(f.owner) && MonsterRoles.ignite(f.target), "Both native fuses begin");
            test.assertTrue(walkingSpeed > 0, "The deployed creeper has a positive walking speed");
            test.assertValueEqual(f.owner.getAttributeValue(Attributes.MOVEMENT_SPEED), walkingSpeed,
                    "Priming preserves the creeper's normal walking speed");
            f.owner.setDeltaMovement(Vec3.ZERO);
            f.owner.setSpeed((float) f.owner.getAttributeValue(Attributes.MOVEMENT_SPEED));
            f.owner.moveRelative(f.owner.getSpeed(), new Vec3(0, 0, 1));
            f.owner.move(net.minecraft.world.entity.MoverType.SELF, f.owner.getDeltaMovement());
            f.owner.setDeltaMovement(Vec3.ZERO);
            test.assertTrue(f.owner.position().subtract(origin).horizontalDistanceSqr() > 0,
                    "Native walking acceleration moves the body during its fuse");
            test.assertTrue(MonsterRoles.select(f.owner, "zombie").contains("膨胀期间"), "Priming cannot switch species");
            f.target.hurtServer(f.level, f.level.damageSources().genericKill(), Float.MAX_VALUE);
            test.runAfterDelay(29, () -> {
                test.assertTrue(f.owner.isAlive() && MonsterRoles.isIgniting(f.owner),
                        "Walking does not cancel or shorten the 30-tick fuse");
                test.assertValueEqual(f.owner.getAttributeValue(Attributes.MOVEMENT_SPEED), walkingSpeed,
                        "Normal walking speed remains available throughout the fuse");
            });
            test.runAfterDelay(31, () -> {
                try {
                    test.assertFalse(f.owner.isAlive(), "The native 30-tick warning ends the igniting body");
                    test.assertValueEqual(victim.getHealth(), 20f, "An early-defeated body's pending blast never damages a nearby human");
                    test.assertTrue(f.level.getBlockState(f.owner.blockPosition()).isAir(), "The live blast does not create fire");
                } finally {
                    f.close();
                }
                test.succeed();
            });
        });
    }

    @GameTest(maxTicks = 400)
    public void creeperDamageMatchesActualNativeCreeperAcrossDifficultyDistanceCoverAndArmor(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            var difficulty = f.level.getDifficulty();
            boolean griefing = f.level.getGameRules().get(GameRules.MOB_GRIEFING);
            try {
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, false, f.level.getServer());
                f.owner.teleportTo(f.center.add(-20, 0, 0).x, f.center.y, f.center.z);
                f.target.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
                int comparisons = 0;
                for (var mode : List.of(Difficulty.EASY, Difficulty.NORMAL, Difficulty.HARD)) {
                    f.level.getServer().setDifficulty(mode, true);
                    for (double distance : List.of(2d, 4d, 7d)) for (boolean cover : List.of(false, true))
                            for (boolean armored : List.of(false, true)) {
                        f.wall(cover);
                        f.prepareVictim(distance, armored);
                        var source = EntityTypes.CREEPER.create(f.level, EntitySpawnReason.COMMAND);
                        source.snapTo(f.center);
                        MonsterRoles.nativeCreeperBlast(source, f.owner.getUUID(), f.center, 3);
                        float actual = 1000 - f.target.getHealth();
                        var actualSource = f.target.getLastDamageSource();
                        test.assertTrue(f.level.getBlockState(BlockPos.containing(f.center).below()).is(Blocks.SMOOTH_STONE),
                                "The formal native blast leaves solid blocks intact");
                        test.assertTrue(f.level.getBlockState(BlockPos.containing(f.center)).isAir(), "The formal native blast creates no fire");
                        source.discard();
                        f.prepareVictim(distance, armored);
                        var nativeCreeper = EntityTypes.CREEPER.create(f.level, EntitySpawnReason.COMMAND);
                        nativeCreeper.setNoAi(true); nativeCreeper.setNoGravity(true); nativeCreeper.snapTo(f.center); nativeCreeper.ignite();
                        // Tick the real private vanilla explodeCreeper path synchronously. Global
                        // difficulty and mobGriefing are restored before this callback yields.
                        for (int tick = 0; tick < 31 && !nativeCreeper.isRemoved(); tick++) nativeCreeper.tick();
                        float expected = 1000 - f.target.getHealth();
                        test.assertValueEqual(actual, expected, "Actual native Creeper damage: " + mode + "/distance=" + distance
                                + "/cover=" + cover + "/armor=" + armored);
                        if (actual > 0) test.assertTrue(actualSource != null && actualSource.getEntity() instanceof Creeper
                                        && actualSource.typeHolder().equals(f.target.getLastDamageSource().typeHolder()),
                                "Damage uses the same native Creeper source type and difficulty scaling");
                        nativeCreeper.discard(); comparisons++;
                    }
                }
                test.assertValueEqual(comparisons, 36, "All difficulty/distance/cover/armor combinations were compared");
            } finally {
                f.level.getServer().setDifficulty(difficulty, true);
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, f.level.getServer());
                f.wall(false); f.close();
            }
            test.succeed();
        });
    }

    /**
     * An overdrawn arrow trails crit particles but its hit adds none of the native crit's random damage
     * (docs/plan/骷髅专武.md §4.4; AbstractArrow.onHitEntity adds {@code nextInt(damage / 2 + 2)} to a crit). Identical
     * arrows hit an armourless cow from the same spot at the same speed: two plain ones fix the native damage, then
     * four overdrawn crit arrows must each deal exactly that. Were the crit not left out, each would add 0 to 10 at
     * random, and all four adding 0 has a chance of 1 in 20736.
     */
    @GameTest(maxTicks = 400)
    public void overdrawnArrowsTrailCritsWithoutTheCritsDamage(GameTestHelper test) {
        var level = test.getLevel();
        var cow = test.spawn(EntityTypes.COW, new BlockPos(3, 2, 1));
        cow.setNoAi(true);
        cow.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000); cow.setHealth(1000);
        var spot = cow.position();
        var damages = new ArrayList<Float>();
        var sequence = test.startSequence().thenIdle(5);
        for (int i = 0; i < 6; i++) {
            boolean overdrawn = i >= 2;
            var arrow = new net.minecraft.world.entity.projectile.arrow.Arrow[1];
            float[] before = new float[1];
            // Past the hurt window of the arrow before (LivingEntity.hurtServer), so every hit counts in full.
            sequence.thenIdle(12).thenExecute(() -> {
                        cow.teleportTo(spot.x, spot.y, spot.z); cow.setDeltaMovement(Vec3.ZERO);
                        before[0] = cow.getHealth();
                        var shot = new net.minecraft.world.entity.projectile.arrow.Arrow(level, spot.x - 1.5, spot.y + 0.5, spot.z,
                                new ItemStack(Items.ARROW), null);
                        shot.setBaseDamage(10);
                        shot.setDeltaMovement(2, 0, 0);
                        shot.pickup = AbstractArrow.Pickup.DISALLOWED;
                        if (overdrawn) { shot.setCritArrow(true); shot.entityTags().add(MonsterBow.OVERDRAWN); }
                        test.assertTrue(MonsterBow.overdrawn(shot) == overdrawn, "Only the tagged arrow reads as overdrawn");
                        test.assertTrue(level.addFreshEntity(shot), "The arrow enters the world");
                        arrow[0] = shot;
                    })
                    .thenWaitUntil(() -> test.assertTrue(arrow[0].isRemoved(),
                            "The arrow hits the cow and is gone: at " + arrow[0].position() + ", cow at " + cow.position()
                                    + ", damages so far " + damages + ", cow health " + cow.getHealth()))
                    .thenExecute(() -> {
                        if (overdrawn) test.assertTrue(arrow[0].isCritArrow(), "The overdrawn arrow still trails crits");
                        damages.add(before[0] - cow.getHealth());
                    });
        }
        sequence.thenExecute(() -> {
            float plain = damages.getFirst();
            test.assertTrue(plain > 0 && damages.get(1) == plain, "Two plain arrows deal the same native damage: " + damages);
            for (int i = 2; i < damages.size(); i++)
                test.assertTrue(damages.get(i) == plain, "Every overdrawn crit arrow deals the plain damage, no crit bonus: " + damages);
            cow.discard();
        }).thenSucceed();
    }

    private static final class Fixture implements AutoCloseable {
        final GameTestHelper test;
        final ServerLevel level;
        final Vec3 center;
        final List<ServerPlayer> players = new ArrayList<>();
        final Map<UUID, TestClient> clients = new HashMap<>();
        final Map<UUID, Participant> participants = new HashMap<>();
        final TestArenas.Arena arena;
        final UUID round = UUID.randomUUID();
        final ServerPlayer owner, target;
        Fixture(GameTestHelper test, int count) {
            this.test = test; level = test.getLevel();
            // Players stand 24 blocks apart along +x on a smooth stone floor at y = 149. Arrows, blasts and players
            // sent 20 blocks west leave the floor; 32 blocks of clearance keep them in ticking chunks.
            arena = TestArenas.claim(test, TestArenas.Arena.Spec.box(-8, count * 24, -8, 8).clearance(32));
            center = arena.center();
            for (int index = 0; index < count; index++) {
                var profile = new GameProfile(UUID.randomUUID(), "HRSkill" + arena.id() + "_" + index);
                var client = new TestClient(level.getServer(), profile);
                var player = client.place(level);
                player.teleportTo(center.x + index * 24, center.y, center.z);
                player.setGameMode(GameType.SURVIVAL); client.acknowledge();
                players.add(player); clients.put(player.getUUID(), client);
                participants.put(player.getUUID(), new Participant(player.getUUID(), profile.name(),
                        index == 0 ? ParticipantRole.MONSTER_DEPLOYED : ParticipantRole.HUMAN_ACTIVE,
                        true, false, 0, 0, 1, false, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 1));
            }
            owner = players.get(0); target = players.get(1);
        }
        /**
         * Starts a sequence once every arena chunk tracks and ticks entities.
         *
         * <p>The arena's chunks are FULL when it is claimed, or loaded by its floor, so the blocks are usable at once, but
         * vanilla hands a chunk's entity-section promotion to a later main-thread task
         * ({@code ChunkHolder.scheduleFullChunkPromotion}). An entity spawned before that task runs sits in a
         * hidden section: it does not tick and {@code ENTITY_LOAD} fires only when the chunk is promoted. Tests
         * that spawn projectiles or record them through {@code ENTITY_LOAD} must start from here rather than in
         * the construction tick.
         */
        net.minecraft.gametest.framework.GameTestSequence ready() {
            return test.startSequence().thenWaitUntil(() -> {
                for (var chunk : arena.chunks()) test.assertTrue(level.isPositionEntityTicking(chunk.getMiddleBlockPosition((int) center.y)),
                        "Arena chunk " + chunk + " tracks and ticks entities");
            });
        }
        MonsterCombatRuntime.Scope installCombat() {
            var combat = dev.rushorrot.gametest.RuntimeFixtures.monsterCombat(level.getServer(), new MonsterCombatRuntime.Access() {
                public Optional<RoundSnapshot> snapshot() { return Optional.of(new RoundSnapshot(round, 1, 42, 0, RulesConfig.defaults(),
                        RoundPhase.RUNNING, PauseReason.NONE, 0, 0, participants, false, false, null)); }
                public boolean competitionLocked() { return false; }
                public boolean formalLevel(ServerLevel candidate) { return candidate == level; }
            });
            var evidence = dev.rushorrot.gametest.RuntimeFixtures.combat(level.getServer(), new CombatRuntime.RoundAccess() {
                public Optional<UUID> roundOf(ServerLevel candidate) { return candidate == level ? Optional.of(round) : Optional.empty(); }
                public Optional<CombatActor> actor(UUID roundId, UUID id) { return Optional.ofNullable(participants.get(id))
                        .map(p -> new CombatActor(p.id(), p.role(), p.lifeSequence(), p.monsterDeploymentSequence())); }
            }, event -> {});
            return () -> { evidence.close(); combat.close(); };
        }
        void wall(boolean closed) {
            for (int dx = -3; dx <= 3; dx++) for (int y = 0; y < 4; y++)
                level.setBlockAndUpdate(BlockPos.containing(center).offset(dx, y, 1),
                        (closed ? Blocks.STONE : Blocks.AIR).defaultBlockState());
        }
        void prepareVictim(double distance, boolean armored) {
            target.stopUsingItem(); target.removeAllEffects(); target.clearFire(); target.setHealth(1000);
            target.setAbsorptionAmount(0); target.setInvulnerableTime(0); target.damageCooldownTime = 0;
            target.teleportTo(center.x, center.y, center.z + distance); target.setDeltaMovement(Vec3.ZERO);
            for (var slot : EquipmentSlot.values()) target.setItemSlot(slot, ItemStack.EMPTY);
            if (armored) for (var slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET))
                target.setItemSlot(slot, new ItemStack(switch (slot) {
                    case HEAD -> Items.DIAMOND_HELMET; case CHEST -> Items.DIAMOND_CHESTPLATE;
                    case LEGS -> Items.DIAMOND_LEGGINGS; default -> Items.DIAMOND_BOOTS;
                }));
            ((MonsterLivingAccessor)target).ror$detectEquipmentUpdates();
        }
        @Override public void close() {
            // The arena's chunks are released when the test ends.
            for (var player : players) { MonsterRoles.clear(player); clients.get(player.getUUID()).close(); }
        }
    }
}
