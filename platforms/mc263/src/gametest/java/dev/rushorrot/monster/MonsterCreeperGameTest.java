package dev.rushorrot.monster;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestParticipants;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/** Native-server coverage; the visual swell interpolation still needs human client acceptance. */
public final class MonsterCreeperGameTest {
    @GameTest(maxTicks = 200)
    public void heldIgniterMovesBetweenHandsAndReleaseReversesNativeSwell(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(f.owner, "creeper");
                var igniter = f.owner.getInventory().getItem(0);
                test.assertTrue(igniter.is(Items.FLINT_AND_STEEL) && MonsterItems.matches(f.owner, igniter, "igniter"),
                        "The first slot initially contains a body-bound flint and steel");
                test.assertValueEqual(igniter.getHoverName().getString(), "引爆器", "The control is named 引爆器");
                test.assertValueEqual(igniter.get(DataComponents.USE_EFFECTS).speedMultiplier(), 1f,
                        "Native clients preserve walking speed while using the igniter");
                test.assertFalse(igniter.has(DataComponents.FOOD), "The input transport is not food");
                f.owner.getInventory().setItem(0, ItemStack.EMPTY);
                f.owner.getInventory().setItem(5, igniter);
                f.owner.getInventory().setSelectedSlot(5);
                var reference = EntityTypes.CREEPER.create(f.level, EntitySpawnReason.COMMAND);
                reference.setNoAi(true); reference.setNoGravity(true); reference.snapTo(f.center);
                test.assertTrue(MonsterRoles.useControl(f.owner, InteractionHand.MAIN_HAND), "A moved control still works");
                for (int tick = 0; tick < 12; tick++) { MonsterCreeper.tick(f.owner); reference.setSwellDir(1); reference.tick(); }
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), Math.round(reference.getSwelling(1f) * 28),
                        "Held input advances exactly like native Creeper.tick");
                f.owner.releaseUsingItem();
                for (int tick = 0; tick < 5; tick++) { MonsterCreeper.tick(f.owner); reference.setSwellDir(-1); reference.tick(); }
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 7, "Native RELEASE_USE_ITEM reverses the fuse by one tick at a time");
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), Math.round(reference.getSwelling(1f) * 28),
                        "Release decay matches the native curve");
                f.owner.getInventory().setItem(5, ItemStack.EMPTY);
                f.owner.setItemSlot(EquipmentSlot.OFFHAND, igniter);
                test.assertTrue(MonsterRoles.useControl(f.owner, InteractionHand.OFF_HAND), "The same bound control works in the off hand");
                MonsterCreeper.tick(f.owner);
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 8, "Holding again resumes existing progress");
                f.owner.releaseUsingItem();
                var fake = new ItemStack(Items.FLINT_AND_STEEL);
                fake.set(DataComponents.CUSTOM_NAME, Component.literal("引爆器"));
                f.owner.getInventory().setItem(5, fake);
                test.assertFalse(MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND), "A matching name cannot forge body ownership");
                for (int tick = 0; tick < 8; tick++) MonsterCreeper.tick(f.owner);
                test.assertFalse(MonsterCreeper.isSwelling(f.owner), "A fully released fuse returns to zero");
                test.assertTrue(f.owner.isAlive(), "Release never schedules an unconditional delayed explosion");
                reference.discard();
            } finally { f.close(); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void nativeFallDamageCapsSwellAndLightningPersistsOnlyForCurrentBody(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(f.owner, "creeper");
                var reference = EntityTypes.CREEPER.create(f.level, EntitySpawnReason.COMMAND);
                reference.setNoAi(true); reference.setNoGravity(true); reference.snapTo(f.center);
                f.owner.causeFallDamage(5, 1, f.owner.damageSources().fall());
                reference.causeFallDamage(5, 1, reference.damageSources().fall());
                test.assertValueEqual(f.owner.getHealth(), reference.getHealth(), "Native fall damage remains intact");
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), Math.round(reference.getSwelling(1f) * 28),
                        "Fall progress uses native truncation after multiplying distance by 1.5");
                test.assertTrue(MonsterCreeper.swellTicks(f.owner) > 0 && !MonsterRoles.isIgniting(f.owner),
                        "A landing's passive swell is not igniting, so it breaks no return or retrack channel");
                f.owner.setHealth(20); f.owner.damageCooldownTime = 0; f.owner.setInvulnerableTime(0);
                MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND);
                while (MonsterCreeper.swellTicks(f.owner) < 28) MonsterCreeper.tick(f.owner);
                f.owner.causeFallDamage(1, 0, f.owner.damageSources().fall());
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 25, "The native fall cap also lowers progress already above fuse minus five");
                f.owner.releaseUsingItem();
                MonsterCreeper.tick(f.owner);
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 24, "Unheld fall progress naturally decays");
                var bolt = EntityTypes.LIGHTNING_BOLT.create(f.level, EntitySpawnReason.COMMAND);
                f.owner.thunderHit(f.level, bolt);
                test.assertValueEqual(f.owner.getHealth(), 15f, "Lightning applies its original five damage once");
                test.assertTrue(((Creeper)MonsterRoles.nativeModel(f.owner)).isPowered(), "Lightning powers the actual native explosion body");
                var replacement = EntityTypes.CREEPER.create(f.level, EntitySpawnReason.COMMAND);
                MonsterCreeper.bindModel(f.owner, replacement);
                test.assertTrue(replacement.isPowered(), "A same-body model rebuild preserves charge");
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 24, "A same-body model rebuild preserves swell");
                MonsterCreeper.clear(f.owner);
                MonsterCreeper.bindModel(f.owner, replacement);
                test.assertFalse(replacement.isPowered(), "Clearing a departed body resets charge for the next body");
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 0, "A new body starts with an empty fuse");
                bolt.discard(); reference.discard(); replacement.discard();
            } finally { f.close(); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void humanIgniterLightsAFuseTheCreeperCannotLetGoOf(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            boolean griefing = f.level.getGameRules().get(GameRules.MOB_GRIEFING);
            try {
                // The blast is about the fuse, not blocks: keep the shared ground whole.
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, false, f.level.getServer());
                MonsterRoles.select(f.owner, "creeper");
                var human = f.players.get(1);
                test.assertTrue(MonsterCreeper.forceIgnite(f.owner, human), "A human's igniter lights the creeper player");
                test.assertFalse(MonsterCreeper.forceIgnite(f.owner, human), "A lit fuse is not lit twice");
                test.assertTrue(MonsterCreeper.forced(f.owner) && MonsterRoles.isIgniting(f.owner), "The lit fuse counts as igniting");
                test.assertTrue(f.owner.getLastHurtByPlayer() == human, "The igniter is remembered as the last player to hurt it");
                f.owner.releaseUsingItem();
                MonsterCreeper.release(f.owner);
                for (int tick = 0; tick < 10; tick++) MonsterCreeper.tick(f.owner);
                test.assertValueEqual(MonsterCreeper.swellTicks(f.owner), 10, "Releasing the igniter cannot cancel a lit fuse");
                for (int tick = 0; tick < 40 && f.owner.isAlive(); tick++) MonsterCreeper.tick(f.owner);
                test.assertFalse(f.owner.isAlive(), "The lit fuse runs out into the creeper's own blast");
                test.assertTrue(MonsterCreeper.litBy(f.owner).isEmpty(), "The igniter mark ends with the blast");
            } finally {
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, f.level.getServer());
                f.close();
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void aLitCreeperThatDisconnectsIsSpentWithoutABlast(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(f.owner, "creeper");
                var human = f.players.get(1);
                MonsterCreeper.disconnected(f.owner);
                test.assertTrue(f.owner.isAlive(), "An unlit creeper leaves the game alive; its own swell never kills it");
                test.assertTrue(MonsterCreeper.forceIgnite(f.owner, human), "A human's igniter lights the creeper player");
                float humanHealth = human.getHealth();
                MonsterCreeper.disconnected(f.owner);
                test.assertFalse(f.owner.isAlive(), "Leaving with a lit fuse spends the body as if the fuse ran out");
                test.assertTrue(MonsterCreeper.litBy(f.owner).isEmpty(), "The igniter mark ends with the death");
                test.assertValueEqual(human.getHealth(), humanHealth, "No blast reaches the human who lit it");
            } finally { f.close(); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void humanRightClickWithFlintAndSteelLightsTheCreeperPlayer(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(f.owner, "creeper");
                var human = f.players.get(1);
                human.teleportTo(f.owner.getX() + 2, f.owner.getY(), f.owner.getZ());
                human.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STICK));
                interact(human, f.owner);
                test.assertFalse(MonsterCreeper.forced(f.owner), "Any other item leaves the creeper alone");
                var flint = new ItemStack(Items.FLINT_AND_STEEL);
                human.setItemInHand(InteractionHand.MAIN_HAND, flint);
                interact(human, f.owner);
                test.assertTrue(MonsterCreeper.forced(f.owner), "The native interaction packet lights the creeper player");
                test.assertValueEqual(human.getMainHandItem().getDamageValue(), 1, "The flint and steel wears by one, as on a native creeper");
                f.owner.releaseUsingItem();
            } finally { f.close(); }
            test.succeed();
        });
    }

    private static void interact(ServerPlayer player, Entity target) {
        var bytes = io.netty.buffer.Unpooled.buffer();
        try {
            var packet = new net.minecraft.network.protocol.game.ServerboundInteractPacket(target.getId(), InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false);
            net.minecraft.network.protocol.game.ServerboundInteractPacket.STREAM_CODEC.encode(bytes, packet);
            player.connection.handleInteract(net.minecraft.network.protocol.game.ServerboundInteractPacket.STREAM_CODEC.decode(bytes));
        } finally { bytes.release(); }
    }

    @GameTest(maxTicks = 200)
    public void creeperIgniterLightsANativeCreeperWithoutWearingOut(GameTestHelper test) {
        var f = new Fixture(test, 1);
        test.runAfterDelay(80, () -> {
            try {
                MonsterRoles.select(f.owner, "creeper");
                var target = EntityTypes.CREEPER.create(f.level, EntitySpawnReason.COMMAND);
                target.setNoAi(true); target.snapTo(f.center.add(2, 0, 0));
                f.level.addFreshEntity(target);
                var igniter = f.owner.getInventory().getItem(0);
                test.assertTrue(MonsterCreeper.igniteNative(f.owner, InteractionHand.MAIN_HAND, target), "The igniter lights a native creeper");
                test.assertTrue(target.isIgnited(), "The native creeper is ignited the vanilla way");
                test.assertFalse(MonsterRoles.isIgniting(f.owner), "Lighting another creeper leaves the player's own fuse alone");
                test.assertValueEqual(f.owner.getInventory().getItem(0), igniter, "The igniter stays in its slot");
                test.assertValueEqual(igniter.getDamageValue(), 0, "The igniter does not wear out");
                test.assertFalse(MonsterCreeper.igniteNative(f.owner, InteractionHand.MAIN_HAND, target), "An ignited creeper is not lit again");
                target.discard();
            } finally { f.close(); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void aBlastWithOnlyNightVisionLeavesNoCloud(GameTestHelper test) {
        var f = new Fixture(test, 1);
        test.runAfterDelay(80, () -> {
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "creeper");
                test.assertTrue(f.owner.hasEffect(MobEffects.NIGHT_VISION), "The creeper body sees in the dark");
                MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND);
                for (int tick = 0; tick < 30; tick++) MonsterCreeper.tick(f.owner);
                test.assertFalse(f.owner.isAlive(), "The held fuse ends the body");
                test.assertTrue(f.level.getEntitiesOfClass(AreaEffectCloud.class, f.owner.getBoundingBox().inflate(5)).isEmpty(),
                        "Like a native creeper with no effects, a body with only its own night vision leaves no cloud");
            } finally { f.close(); }
            test.succeed();
        });
    }

    /** docs/plan/女巫药水与药水盲盒.md 9.3: native scaling skips an infinite duration, so a parting gift enters the cloud as 5:00. */
    @GameTest(maxTicks = 200)
    public void anEndlessPartingGiftEntersTheCloudAsFiveMinutesAndHumansGetAQuarter(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "creeper");
                MonsterPotions.apply(f.owner, MonsterRole.CREEPER,
                        new PotionBox.Dose(PotionBrew.INFESTED, PotionBrew.Grade.EPIC, 0, PotionBox.UNTIL_DEATH));
                f.owner.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 800));
                test.assertTrue(f.owner.getEffect(MobEffects.INFESTED).isInfiniteDuration(), "The parting gift is endless on the body");
                test.assertTrue(f.owner.getEffect(MobEffects.NIGHT_VISION) != null
                        && MonsterRoles.intrinsic(f.owner.getEffect(MobEffects.NIGHT_VISION)), "The body still sees in the dark");
                var survivor = f.players.get(1);
                survivor.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000); survivor.setHealth(1000);
                survivor.teleportTo(f.center.x, f.center.y, f.center.z + 8);
                MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND);
                for (int tick = 0; tick < 30; tick++) MonsterCreeper.tick(f.owner);
                test.assertFalse(f.owner.isAlive(), "The held fuse ends the body");
                var clouds = f.level.getEntitiesOfClass(AreaEffectCloud.class, f.owner.getBoundingBox().inflate(5));
                test.assertValueEqual(clouds.size(), 1, "The blast leaves one cloud");
                var cloud = clouds.getFirst();
                f.participants.put(f.owner.getUUID(), f.participants.get(f.owner.getUUID())
                        .withRole(ParticipantRole.HUMAN_ACTIVE).withSession("revived-offline", false));
                survivor.teleportTo(f.center.x, f.center.y, f.center.z);
                survivor.damageCooldownTime = 0; survivor.setInvulnerableTime(0);
                for (int tick = 0; tick < 10; tick++) { cloud.tickCount++; cloud.tick(); }
                var gift = survivor.getEffect(MobEffects.INFESTED);
                test.assertTrue(gift != null && !gift.isInfiniteDuration(), "A human never keeps a parting gift for good");
                test.assertValueEqual(gift.getDuration(), 1500, "A quarter of five minutes: one and a quarter");
                test.assertValueEqual(survivor.getEffect(MobEffects.SLOWNESS).getDuration(), 200, "A timed effect is copied as it was");
                test.assertFalse(survivor.hasEffect(MobEffects.NIGHT_VISION), "The body's own night vision never rides the cloud");
            } finally { f.close(); }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void chargedBlastKeepsNativeHeadsCloudSourceAndOneDeathBatch(GameTestHelper test) {
        var f = new Fixture(test, 3);
        test.runAfterDelay(80, () -> {
            boolean mobDrops = f.level.getGameRules().get(GameRules.MOB_DROPS);
            boolean griefing = f.level.getGameRules().get(GameRules.MOB_GRIEFING);
            try (var ignored = f.installCombat()) {
                f.level.getGameRules().set(GameRules.MOB_DROPS, true, f.level.getServer());
                // Charged blasts here are about heads and clouds, not blocks: keep the shared ground whole.
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, false, f.level.getServer());
                MonsterRoles.select(f.owner, "creeper");
                var model = (Creeper)MonsterRoles.nativeModel(f.owner);
                f.zombie(2, 0);
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), f.center, 3);
                test.assertValueEqual(f.heads(), 0, "An uncharged native blast cannot drop a mob head");
                var bolt = EntityTypes.LIGHTNING_BOLT.create(f.level, EntitySpawnReason.COMMAND);
                f.owner.thunderHit(f.level, bolt); bolt.discard();
                f.level.getGameRules().set(GameRules.MOB_DROPS, false, f.level.getServer());
                f.zombie(2, 0);
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), f.center, 3);
                test.assertValueEqual(f.heads(), 0, "The powered native source respects the mob-drops game rule");
                f.level.getGameRules().set(GameRules.MOB_DROPS, true, f.level.getServer());
                f.zombie(2, 0); f.zombie(0, 2); f.zombie(-2, 0);
                var victim = f.players.get(1);
                victim.teleportTo(f.center.x, f.center.y, f.center.z + 2); victim.setHealth(1);
                var survivor = f.players.get(2);
                survivor.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000); survivor.setHealth(1000);
                survivor.teleportTo(f.center.x, f.center.y, f.center.z + 8);
                f.owner.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 800));
                f.owner.addEffect(new MobEffectInstance(MobEffects.INSTANT_DAMAGE, 800));
                MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND);
                for (int tick = 0; tick < 29; tick++) MonsterCreeper.tick(f.owner);
                test.assertTrue(f.owner.isAlive(), "The body stays alive for the first 29 held ticks");
                MonsterCreeper.tick(f.owner);
                test.assertFalse(f.owner.isAlive() || victim.isAlive(), "The thirtieth held tick ends the body and nearby victim");
                test.assertTrue(survivor.getHealth() < 1000, "Charged strength reaches beyond the normal six-block damage range");
                test.assertValueEqual(f.heads(), 1, "Several real eligible mobs produce at most one native head");
                var deaths = f.events.stream().filter(CombatEvent::lethal)
                        .filter(event -> event.victimId().equals(f.owner.getUUID()) || event.victimId().equals(victim.getUUID())).toList();
                test.assertValueEqual(deaths.size(), 2, "Both player deaths have combat evidence");
                test.assertValueEqual(deaths.get(0).batchId(), deaths.get(1).batchId(), "Explosion victims and self-death share one batch");
                test.assertTrue(f.level.getBlockState(BlockPos.containing(f.center)).isAir(), "The charged blast creates no fire");
                var clouds = f.level.getEntitiesOfClass(AreaEffectCloud.class, f.owner.getBoundingBox().inflate(5));
                test.assertValueEqual(clouds.size(), 1, "An affected exploding body creates one native lingering cloud");
                var cloud = clouds.getFirst();
                test.assertValueEqual(cloud.getRadius(), 2.5f, "The cloud uses the native initial radius");
                test.assertValueEqual(cloud.getWaitTime(), 10, "The cloud uses the native wait time");
                test.assertValueEqual(cloud.getDuration(), 300, "The cloud uses the native lifetime");
                test.assertValueEqual(cloud.getRadiusOnUse(), -.5f, "The cloud shrinks by the native amount per victim");
                var source = MonsterCombatRuntime.source(cloud).orElseThrow();
                var origin = CombatRuntime.originOf(cloud).orElseThrow();
                test.assertValueEqual(origin.kind(), AttackKind.CREEPER, "Cloud damage keeps the Creeper attack kind");
                test.assertTrue(origin.causalParents().contains(CombatRuntime.originOf(model).orElseThrow().originId()),
                        "The cloud is a frozen child of the original native body");
                f.participants.put(f.owner.getUUID(), f.participants.get(f.owner.getUUID())
                        .withRole(ParticipantRole.HUMAN_ACTIVE).withSession("revived-offline", false));
                survivor.teleportTo(f.center.x, f.center.y, f.center.z);
                survivor.damageCooldownTime = 0; survivor.setInvulnerableTime(0);
                for (int tick = 0; tick < 10; tick++) { cloud.tickCount++; cloud.tick(); }
                test.assertTrue(survivor.hasEffect(MobEffects.SLOWNESS), "The native cloud still applies effects after its owner's death and role change");
                test.assertFalse(survivor.hasEffect(MobEffects.NIGHT_VISION), "The body's own night vision never rides the cloud");
                test.assertValueEqual(survivor.getEffect(MobEffects.SLOWNESS).getDuration(), 200,
                        "The native cloud applies one quarter of the copied effect duration");
                test.assertTrue(survivor.getLastDamageSource() != null
                                && survivor.getLastDamageSource().getDirectEntity() == cloud
                                && CombatRuntime.damageOrigin(f.level, survivor.getLastDamageSource()).filter(origin::equals).isPresent(),
                        "Instant cloud damage retains its original actor and Creeper provenance");
                test.assertValueEqual(MonsterCombatRuntime.source(cloud).orElseThrow(), source, "Cloud ownership remains immutable");
                f.round = UUID.randomUUID();
                test.assertTrue(MonsterCombatRuntime.reject(cloud, survivor), "A lingering cloud from an old round loses admission");
                test.assertFalse(survivor.addEffect(new MobEffectInstance(MobEffects.POISON, 200), cloud),
                        "Stale cloud effects are rejected at the native effect boundary");
            } finally {
                f.level.getGameRules().set(GameRules.MOB_DROPS, mobDrops, f.level.getServer());
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, f.level.getServer());
                f.close();
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void mobGriefingDecidesWhetherTheBlastBreaksPlanksAndLeaves(GameTestHelper test) {
        var f = new Fixture(test, 1);
        test.runAfterDelay(80, () -> {
            boolean griefing = f.level.getGameRules().get(GameRules.MOB_GRIEFING);
            try {
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, true, f.level.getServer());
                MonsterRoles.select(f.owner, "creeper");
                var model = (Creeper) MonsterRoles.nativeModel(f.owner);
                var origin = BlockPos.containing(f.center).east(8);
                var nearLeaf = origin.east();
                var nearPlank = origin.east().above();
                f.level.setBlockAndUpdate(nearLeaf, Blocks.OAK_LEAVES.defaultBlockState());
                f.level.setBlockAndUpdate(nearPlank, Blocks.OAK_PLANKS.defaultBlockState());
                var far = origin.east(6);
                placeLeafWall(f, far);
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), Vec3.atCenterOf(origin), 3);
                test.assertTrue(f.level.getBlockState(nearLeaf).isAir() && f.level.getBlockState(nearPlank).isAir(),
                        "Griefing on, a blast breaks nearby leaves and planks");
                test.assertValueEqual(countLeaves(f, far), 15, "Power 3 does not reach a wall six blocks away");
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), Vec3.atCenterOf(origin), 6);
                test.assertTrue(countLeaves(f, far) < 15, "A charged blast reaches further");
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, false, f.level.getServer());
                var sparedLeaf = origin.west();
                var sparedPlank = origin.west().above();
                f.level.setBlockAndUpdate(sparedLeaf, Blocks.OAK_LEAVES.defaultBlockState());
                f.level.setBlockAndUpdate(sparedPlank, Blocks.OAK_PLANKS.defaultBlockState());
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), Vec3.atCenterOf(origin), 6);
                test.assertTrue(f.level.getBlockState(sparedLeaf).is(Blocks.OAK_LEAVES)
                        && f.level.getBlockState(sparedPlank).is(Blocks.OAK_PLANKS), "Griefing off, the blast breaks nothing");
            } finally {
                f.level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, f.level.getServer());
                f.close();
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 200)
    public void aLeafCageTakesTheBlastBeforeThePersonInsideDoes(GameTestHelper test) {
        var f = new Fixture(test, 2);
        test.runAfterDelay(80, () -> {
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "creeper");
                var human = f.players.get(1);
                human.getAbilities().invulnerable = false;
                human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
                human.setHealth(1000);
                var feet = BlockPos.containing(f.center).west(10);
                human.teleportTo(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
                cage(f, feet, Blocks.OAK_LEAVES);
                var boom = Vec3.atCenterOf(feet.east(3).above());
                var model = (Creeper) MonsterRoles.nativeModel(f.owner);
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), boom, 3);
                float caged = 1000 - human.getHealth();
                human.setHealth(1000);
                human.damageCooldownTime = 0;
                human.setInvulnerableTime(0);
                cage(f, feet, Blocks.AIR);
                MonsterRoles.nativeCreeperBlast(model, f.owner.getUUID(), boom, 3);
                float open = 1000 - human.getHealth();
                test.assertTrue(open >= 4 && caged * 3 <= open, "Leaf cage " + caged + " vs open " + open);
            } finally { f.close(); }
            test.succeed();
        });
    }

    private static void placeLeafWall(Fixture f, BlockPos origin) {
        for (int y = 0; y < 3; y++) for (int z = -2; z <= 2; z++)
            f.level.setBlockAndUpdate(origin.offset(0, y, z), Blocks.OAK_LEAVES.defaultBlockState());
    }

    private static int countLeaves(Fixture f, BlockPos origin) {
        int leaves = 0;
        for (int y = 0; y < 3; y++) for (int z = -2; z <= 2; z++)
            if (f.level.getBlockState(origin.offset(0, y, z)).is(Blocks.OAK_LEAVES)) leaves++;
        return leaves;
    }

    private static void cage(Fixture f, BlockPos inside, net.minecraft.world.level.block.Block fill) {
        for (int x = -1; x <= 1; x++) for (int y = 0; y <= 2; y++) for (int z = -1; z <= 1; z++) {
            boolean hollow = fill != Blocks.AIR && x == 0 && z == 0 && y <= 1;
            f.level.setBlockAndUpdate(inside.offset(x, y, z), (hollow ? Blocks.AIR : fill).defaultBlockState());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ServerLevel level;
        final Vec3 center;
        final List<ServerPlayer> players = new ArrayList<>();
        final List<TestClient> clients = new ArrayList<>();
        final TestArenas.Arena arena;
        final List<CombatEvent> events = new ArrayList<>();
        final Map<UUID, Participant> participants = new HashMap<>();
        final ServerPlayer owner;
        UUID round = UUID.randomUUID();

        Fixture(GameTestHelper test, int count) {
            level = test.getLevel();
            // Players stand 24 blocks apart along +x on a smooth stone floor at y = 149. close() discards every
            // non-player entity within 20 blocks of the owner, and blasts and knockback carry drops and players off
            // the floor; 32 blocks of clearance keep all of that inside this arena's ticking chunks and away from
            // every other arena's box.
            arena = TestArenas.claim(test, TestArenas.Arena.Spec.box(-10, count * 24, -10, 10).clearance(32));
            center = arena.center();
            for (int index = 0; index < count; index++) {
                var profile = new GameProfile(UUID.randomUUID(), "HRCreep" + arena.id() + "_" + index);
                var client = new TestClient(level.getServer(), profile); clients.add(client);
                var player = client.place(level);
                player.teleportTo(center.x + index * 24, center.y, center.z);
                player.setGameMode(GameType.SURVIVAL); client.acknowledge();
                players.add(player);
                participants.put(player.getUUID(), TestParticipants.inRole(index == 0 ? ParticipantRole.MONSTER_DEPLOYED : ParticipantRole.HUMAN_ACTIVE,
                        r -> Participant.of(player.getUUID(), profile.name(), d -> {
                            d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                            d.monsterRole = MonsterRole.CREEPER; d.monsterDeploymentSequence = 1;
                        })));
            }
            owner = players.getFirst();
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
            }, events::add);
            return () -> { evidence.close(); combat.close(); };
        }

        void zombie(double x, double z) {
            var mob = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            mob.snapTo(center.add(x, 0, z)); mob.setNoAi(true); mob.setHealth(1);
            level.addFreshEntity(mob);
        }

        int heads() {
            return level.getEntitiesOfClass(ItemEntity.class, owner.getBoundingBox().inflate(12)).stream()
                    .filter(item -> item.getItem().is(Items.ZOMBIE_HEAD) || item.getItem().is(Items.PLAYER_HEAD))
                    .mapToInt(item -> item.getItem().getCount()).sum();
        }

        @Override public void close() {
            // The arena sweeps what the blasts left (drops, clouds, mobs) and releases its chunks when the test ends.
            for (var client : clients) { MonsterRoles.clear(client.player()); client.close(); }
        }
    }

}
