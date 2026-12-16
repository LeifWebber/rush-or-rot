package dev.rushorrot.gametest;

import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.monster.MonsterBow;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.monster.MonsterItems;
import dev.rushorrot.monster.MonsterCompanions;
import dev.rushorrot.monster.MonsterForm;
import java.util.List;
import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Exercises real role hooks/packets and native combat; transport is simulated. */
public final class MonsterRoleGameTest {
    private static final java.util.Map<java.util.UUID,TestClient> CLIENTS=new java.util.HashMap<>();
    /** A 13 × 13 smooth stone floor at y = 149; the actor stands on it at y = 150. */
    private static final TestArenas.Arena.Spec ACTOR_ARENA=TestArenas.Arena.Spec.square(6);

    @GameTest(maxTicks=20)
    public void slainMonsterBookIsANamedNativeEnchantedBookFromRandomLoot(GameTestHelper test) {
        var level = test.getLevel();
        for (int cost : new int[] {15, 30}) {
            var book = dev.rushorrot.monster.MonsterWorthRewards.signedBook(level, "Hunter", level.getRandom(), cost);
            test.assertTrue(book.is(Items.ENCHANTED_BOOK), "Vanilla enchantItem turns the book into an enchanted book");
            var stored = book.get(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS);
            test.assertTrue(stored != null && !stored.isEmpty(), "A level " + cost + " roll always stores an enchantment");
            for (var enchantment : stored.keySet()) {
                test.assertTrue(enchantment.is(net.minecraft.tags.EnchantmentTags.ON_RANDOM_LOOT),
                        "Every enchantment comes from #on_random_loot");
            }
            test.assertValueEqual(book.getHoverName().getString(), "从 Hunter 身上找到的书", "The book names whose body it came from");
            test.assertFalse(book.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME), "The name is the item name, not an italic rename");
        }
        test.succeed();
    }

    /**
     * Issue #106: a slain monster player rolls its current form's native loot table as a player kill. Fixed seeds keep
     * it deterministic; every item must come from that form's table, and a death with no player in it never rolls the
     * zombie's player-kill rarities.
     */
    @GameTest(maxTicks=40)
    public void slainMonsterRollsItsFormsNativeLootAsAPlayerKill(GameTestHelper test) {
        var monster=actor(test);
        var human=actor(test);
        var level=test.getLevel();
        try {
            var byHuman=level.damageSources().playerAttack(human);
            var zombieRare=java.util.Set.of(Items.IRON_INGOT,Items.CARROT,Items.POTATO,Items.BAKED_POTATO);
            var zombie=java.util.Set.of(Items.ROTTEN_FLESH,Items.IRON_INGOT,Items.CARROT,Items.POTATO,Items.BAKED_POTATO);
            var skeleton=java.util.Set.of(Items.ARROW,Items.BONE);
            var stray=java.util.Set.of(Items.ARROW,Items.BONE,Items.TIPPED_ARROW);
            MonsterRoles.select(monster,"zombie");
            assertNativeLoot(test,monster,MonsterForm.ZOMBIE,byHuman,human,zombie,Items.ROTTEN_FLESH);
            for(long seed=1;seed<=200;seed++) {
                for(var stack:dev.rushorrot.monster.MonsterNativeLoot.roll(level,monster,MonsterRoles.nativeModel(monster),
                        level.damageSources().generic(),null,seed)) {
                    test.assertFalse(zombieRare.contains(stack.getItem()),"Without a player kill the zombie never drops "+stack+" (seed "+seed+")");
                }
            }
            MonsterRoles.convert(monster,MonsterForm.DROWNED);
            assertNativeLoot(test,monster,MonsterForm.DROWNED,byHuman,human,java.util.Set.of(Items.ROTTEN_FLESH,Items.COPPER_INGOT),Items.ROTTEN_FLESH);
            MonsterRoles.select(monster,"skeleton");
            assertNativeLoot(test,monster,MonsterForm.SKELETON,byHuman,human,skeleton,Items.BONE);
            MonsterRoles.convert(monster,MonsterForm.STRAY);
            assertNativeLoot(test,monster,MonsterForm.STRAY,byHuman,human,stray,Items.BONE);
            MonsterRoles.select(monster,"creeper");
            assertNativeLoot(test,monster,MonsterForm.CREEPER,byHuman,human,java.util.Set.of(Items.GUNPOWDER),Items.GUNPOWDER);
        } finally { remove(monster); remove(human); }
        test.succeed();
    }

    /** The real death path: a skeleton player another player recently hurt drops its native loot where it stands. */
    @GameTest(maxTicks=200)
    public void slainMonsterDropsNativeLootOnlyAfterAnotherPlayersHit(GameTestHelper test) {
        var hit=actor(test);
        var unhurt=actor(test);
        var human=actor(test);
        var level=test.getLevel();
        // In a full batch a fresh arena may not tick entities yet: drops added there could not be found, and the
        // control group would pass for nothing.
        test.startSequence().thenWaitUntil(()->test.assertTrue(level.isPositionEntityTicking(hit.blockPosition())
                && level.isPositionEntityTicking(unhurt.blockPosition()),"Both arenas tick entities")).thenExecute(()->{
        try {
            MonsterRoles.select(hit,"skeleton");
            MonsterRoles.select(unhurt,"skeleton");
            hit.setLastHurtByPlayer(human.getUUID(),100);
            test.assertTrue(MonsterRoles.recentlyHurtByOtherPlayer(hit) && !MonsterRoles.recentlyHurtByOtherPlayer(unhurt),
                "Only one skeleton was hurt by another player");
            var source=level.damageSources().playerAttack(human);
            // Items another test left nearby must not count as this body's loot.
            for(var body:List.of(hit,unhurt))
                for(var item:level.getEntitiesOfClass(ItemEntity.class,body.getBoundingBox().inflate(3)))item.discard();
            // Without a round worth, slain only rolls the native loot: 20 rolls of 0–2 arrows and 0–2 bones.
            for(int i=0;i<20;i++)dev.rushorrot.monster.MonsterWorthRewards.slain(hit,source);
            var dropped=level.getEntitiesOfClass(ItemEntity.class,hit.getBoundingBox().inflate(3));
            test.assertFalse(dropped.isEmpty(),"The slain skeleton drops native loot");
            for(var item:dropped)test.assertTrue(item.getItem().is(Items.ARROW)||item.getItem().is(Items.BONE),
                "Only the skeleton's native loot drops, not "+item.getItem());
            dropped.forEach(ItemEntity::discard);
            for(int i=0;i<20;i++)dev.rushorrot.monster.MonsterWorthRewards.slain(unhurt,level.damageSources().fall());
            test.assertTrue(level.getEntitiesOfClass(ItemEntity.class,unhurt.getBoundingBox().inflate(3)).isEmpty(),
                "A death no other player took part in drops nothing");
        } finally {
            for(var body:List.of(hit,unhurt))
                for(var item:level.getEntitiesOfClass(ItemEntity.class,body.getBoundingBox().inflate(3)))item.discard();
            remove(hit); remove(unhurt); remove(human);
        }
        }).thenSucceed();
    }

    /** Issue #106: known spoils leave exactly their iron as one stack at the body, and no book below its level. */
    @GameTest(maxTicks=200)
    public void spoilsLeaveTheirIronAtTheBody(GameTestHelper test) {
        var body=actor(test);
        var level=test.getLevel();
        // Spoils only ever leave a monster's body.
        MonsterRoles.select(body,"zombie");
        // In a full batch the fresh arena may not tick entities yet, and items added there cannot be found.
        test.startSequence().thenWaitUntil(()->test.assertTrue(level.isPositionEntityTicking(body.blockPosition()),"The arena ticks entities"))
            .thenExecute(()->{
                try {
                    for(var item:level.getEntitiesOfClass(ItemEntity.class,body.getBoundingBox().inflate(3)))item.discard();
                    dev.rushorrot.monster.MonsterWorthRewards.leave(level,body,new dev.rushorrot.core.round.MonsterSpoils.Spoils(0,0,4));
                    var dropped=level.getEntitiesOfClass(ItemEntity.class,body.getBoundingBox().inflate(3));
                    test.assertValueEqual(dropped.size(),1,"Nothing else drops: no book below its level, one stack of iron");
                    test.assertTrue(dropped.getFirst().getItem().is(Items.IRON_INGOT)&&dropped.getFirst().getItem().getCount()==4,
                            "The spoils' iron drops as one stack");
                    dropped.forEach(ItemEntity::discard);
                } finally { remove(body); }
            }).thenSucceed();
    }

    private static void assertNativeLoot(GameTestHelper test,ServerPlayer monster,MonsterForm form,net.minecraft.world.damagesource.DamageSource source,
            Player killer,java.util.Set<net.minecraft.world.item.Item> allowed,net.minecraft.world.item.Item main) {
        test.assertValueEqual(MonsterRoles.currentForm(monster),form,"The body has taken the form under test");
        MonsterRoles.syncNativeContext(monster);
        var model=MonsterRoles.nativeModel(monster);
        test.assertTrue(model!=null,"The "+form+" has a native model");
        boolean sawMain=false;
        for(long seed=1;seed<=200;seed++) {
            for(var stack:dev.rushorrot.monster.MonsterNativeLoot.roll(test.getLevel(),monster,model,source,killer,seed)) {
                test.assertTrue(allowed.contains(stack.getItem()),"The "+form+" drops only its native loot, not "+stack+" (seed "+seed+")");
                sawMain|=stack.is(main);
            }
        }
        test.assertTrue(sawMain,"Some of 200 seeds roll the "+form+"'s main drop");
    }

    @GameTest(maxTicks=200)
    public void nativeStatsBoundBirthItemsAndHumanRestoration(GameTestHelper test) {
        var player=actor(test);
        player.getInventory().setItem(0,new ItemStack(Items.DIAMOND_SWORD));
        player.setItemSlot(EquipmentSlot.HEAD,new ItemStack(Items.DIAMOND_HELMET));
        player.setHealth(17); player.getFoodData().setFoodLevel(13);
        double originalSpeed=player.getAttribute(Attributes.MOVEMENT_SPEED).getBaseValue();
        try {
            for (String kind:List.of("zombie","skeleton","creeper")) {
                MonsterRoles.select(player,kind);
                var model=MonsterRoles.nativeModel(player);
                test.assertValueEqual(player.getMaxHealth(),model.getMaxHealth(),"Health is from native species");
                test.assertValueEqual(player.getHealth(),model.getMaxHealth(),"Role starts with native health");
                test.assertValueEqual(player.getAttribute(Attributes.ARMOR).getBaseValue(),model.getAttribute(Attributes.ARMOR).getBaseValue(),"Intrinsic armor is native, separate from equipment");
                for (int slot=0;slot<player.getInventory().getContainerSize();slot++) {
                    var item=player.getInventory().getItem(slot);
                    test.assertTrue(item.isEmpty() || MonsterItems.owned(player,item),"Every generated item is bound to this body");
                }
                boolean endless=MonsterItems.matches(player,player.getInventory().getItem(MonsterBow.ENDLESS_ARROW_SLOT),MonsterBow.ENDLESS_ARROW);
                test.assertValueEqual(endless,kind.equals("skeleton"),"Only a skeleton lands with the endless arrow: "+kind);
                double speed=model.getAttributeValue(Attributes.MOVEMENT_SPEED);
                test.assertTrue(Math.abs(player.getAttributeValue(Attributes.MOVEMENT_SPEED)-speed*speed)<.00001,"Native AI movement is translated to player input");
                test.assertValueEqual(player.gameMode.getGameModeForPlayer(),GameType.ADVENTURE,"Role cannot use creative player abilities");
                player.getInventory().setItem(0,new ItemStack(Items.ENDER_PEARL));
                UseItemCallback.EVENT.invoker().interact(player,player.level(),InteractionHand.MAIN_HAND);
                test.assertTrue(player.getMainHandItem().is(Items.ENDER_PEARL) && !player.isUsingItem(),"World items remain in inventory without granting human item-use abilities");
                player.stopUsingItem();
            }
            player.setHealth(7);
            MonsterRoles.onDisconnect(player);
            MonsterRoles.onJoin(player);
            test.assertValueEqual(player.getHealth(),7f,"Reconnect does not heal a monster by restoring human escrow health");
            MonsterRoles.clear(player);
            test.assertTrue(player.getMainHandItem().is(Items.DIAMOND_SWORD) && player.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET),"Probe clear restores escrowed human equipment");
            test.assertValueEqual(player.getAttribute(Attributes.MOVEMENT_SPEED).getBaseValue(),originalSpeed,"Human movement restored");
            test.assertValueEqual(player.getHealth(),17f,"Human health restored");
            test.assertValueEqual(player.getFoodData().getFoodLevel(),13,"Human food restored");
            test.assertTrue(!MonsterRoles.isMonster(player),"Role identity cleared");
        } finally { remove(player); }
        test.succeed();
    }

    /** The lobby is peaceful: vanilla refuses to create monsters there, but templates never enter a level. */
    @GameTest(maxTicks=100)
    public void peacefulDifficultyStillBindsMonsterTemplates(GameTestHelper test) {
        var player=actor(test);
        var server=test.getLevel().getServer();
        var difficulty=server.getWorldData().getDifficulty();
        try {
            server.setDifficulty(net.minecraft.world.Difficulty.PEACEFUL,true);
            for(String kind:new String[]{"zombie","skeleton","creeper"}) {
                MonsterRoles.select(player,kind);
                test.assertTrue(MonsterRoles.isMonster(player),"Peaceful difficulty still binds role: "+kind);
                test.assertTrue(MonsterDisguise.status(player).contains("disguise="+kind),"Peaceful difficulty still binds disguise: "+kind);
            }
            MonsterDisguise.onJoin(player);
            MonsterDisguise.tick(server);
            test.assertTrue(MonsterDisguise.status(player).contains("disguise=creeper"),"Peaceful rebind keeps the disguise");
        } finally { server.setDifficulty(difficulty,true); remove(player); }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void inventoryPacketsKeepBoundEggsAndAllowWorldPickupButNoContainers(GameTestHelper test) {
        var player=actor(test);
        var floor=player.blockPosition().below();
        ItemEntity item=null;
        try {
            MonsterRoles.select(player,"zombie");
            var egg=player.getInventory().getItem(1).copy();
            for(var action:List.of(ServerboundPlayerActionPacket.Action.DROP_ITEM,ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS,
                    ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK)) {
                player.getInventory().setSelectedSlot(1);
                player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(action,floor,Direction.UP,0));
                test.assertTrue(ItemStack.matches(player.getInventory().getItem(1),egg),"Bound birth eggs cannot be dropped");
                test.assertTrue(player.level().getBlockState(floor).is(Blocks.SMOOTH_STONE),"Role cannot destroy floor");
            }
            player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,floor,Direction.UP,0));
            test.assertTrue(ItemStack.matches(player.getOffhandItem(),egg),"Bound controls can move to the offhand");
            player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,floor,Direction.UP,0));
            player.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(36,new ItemStack(Items.BOW)));
            test.assertTrue(ItemStack.matches(player.getMainHandItem(),egg),"Creative slot packet cannot inject a bow");
            item=new ItemEntity(player.level(),player.getX(),player.getY(),player.getZ(),new ItemStack(Items.DIAMOND));
            player.level().addFreshEntity(item); item.setNoPickUpDelay(); item.playerTouch(player);
            test.assertTrue(item.isRemoved(),"World items enter the real inventory");
            player.getInventory().setSelectedSlot(0);
            var chest=player.blockPosition().offset(2,0,0);
            player.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);
            for(var block:List.of(Blocks.CHEST,Blocks.BARREL,Blocks.DISPENSER,Blocks.HOPPER,Blocks.ENDER_CHEST,Blocks.CRAFTING_TABLE)) {
                player.level().setBlockAndUpdate(chest,block.defaultBlockState());
                var interaction=player.gameMode.useItemOn(player,player.level(),player.getMainHandItem(),InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(chest),Direction.UP,chest,false));
                test.assertTrue(!interaction.consumesAction() && player.containerMenu==player.inventoryMenu,
                    "Like a native monster, the role opens no container: "+block);
            }
            player.level().setBlockAndUpdate(chest,Blocks.AIR.defaultBlockState());
            var floorHit=new BlockHitResult(Vec3.atCenterOf(floor).add(0,.5,0),Direction.UP,floor,false);
            for(var held:List.of(Items.WATER_BUCKET,Items.LAVA_BUCKET,Items.BUCKET,Items.CHEST,Items.DISPENSER)) {
                player.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(held));
                player.gameMode.useItemOn(player,player.level(),player.getMainHandItem(),InteractionHand.MAIN_HAND,floorHit);
                player.gameMode.useItem(player,player.level(),player.getMainHandItem(),InteractionHand.MAIN_HAND);
                test.assertTrue(player.level().getBlockState(floor.above()).isAir() && player.getMainHandItem().is(held),
                    "Human tools and blocks stay unused in a monster's hand: "+held);
            }
            player.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);
            test.assertTrue(player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(10)).isEmpty(),"Zombie has no ordinary bow path");
        } finally { if(item!=null)item.discard(); remove(player); }
        test.succeed();
    }

    @GameTest(maxTicks=300)
    public void nativeMeleeHasOneTargetAndUsesSelectedRealWeapon(GameTestHelper test) {
        var zombie=actor(test); var human=actor(test);var expectedTarget=actor(test);
        human.teleportTo(zombie.getX(),zombie.getY(),zombie.getZ()+1.0);
        MonsterRoles.select(zombie,"zombie");
        drop(zombie,new ItemStack(Items.DIAMOND_SWORD)).playerTouch(zombie);
        zombie.getInventory().setItem(4,take(zombie,Items.DIAMOND_SWORD));
        zombie.getInventory().setSelectedSlot(4);
        MonsterRoles.syncNativeContext(zombie);
        expectedTarget.teleportTo(zombie.getX()-1,zombie.getY(),zombie.getZ());
        human.setGameMode(GameType.SURVIVAL);
        test.runAfterDelay(80,()->{
            try {
                float before=human.getHealth();
                var model=MonsterRoles.nativeModel(zombie);
                model.doHurtTarget(zombie.level(),expectedTarget);
                test.assertTrue(MonsterRoles.attack(zombie,human),"Native zombie melee damages a human");
                test.assertTrue(human.getHealth()<before,"Exactly the native attack is applied");
                test.assertValueEqual(human.getHealth(),expectedTarget.getHealth(),"Selected real weapon matches native mob damage");
                float after=human.getHealth();
                test.assertTrue(!MonsterRoles.attack(zombie,human) && human.getHealth()==after,"Native 20-tick melee interval prevents spam");
                var pig=EntityTypes.PIG.create(zombie.level(),net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                pig.snapTo(zombie.position().add(0,0,1)); zombie.level().addFreshEntity(pig);
                test.assertTrue(MonsterRoles.legalTarget(zombie.getUUID(),zombie.level(),pig),"Native animals are legal player-monster targets");
                test.assertTrue(!MonsterRoles.attack(zombie,pig),"Changing to an animal target cannot bypass the melee cooldown"); pig.discard();
                MonsterRoles.select(zombie,"creeper");
                test.assertTrue(!MonsterRoles.attack(zombie,human),"Creeper cannot perform player melee");
            } finally {
                remove(zombie);remove(human);remove(expectedTarget);
                for(var item:zombie.level().getEntitiesOfClass(ItemEntity.class,zombie.getBoundingBox().inflate(5)))item.discard();
            }
            test.succeed();
        });
    }

    /**
     * A skeleton swings with its bow in hand, as a player does with a bow: the blow is the native skeleton's melee
     * (the same damage its model deals), the bow stays in hand and no arrow leaves.
     */
    @GameTest(maxTicks=300)
    public void bowHoldingSkeletonMeleesNatively(GameTestHelper test) {
        var skeleton=actor(test); var human=actor(test); var expectedTarget=actor(test);
        TestTeardown.atEnd(test,()->{ remove(skeleton); remove(human); remove(expectedTarget); });
        whenArenaTicking(test,skeleton,()->{
            cleanArena(skeleton);
            MonsterRoles.select(skeleton,"skeleton"); skeleton.getInventory().setSelectedSlot(0);
            human.teleportTo(skeleton.getX(),skeleton.getY(),skeleton.getZ()+1.0);
            expectedTarget.teleportTo(skeleton.getX()-1,skeleton.getY(),skeleton.getZ());
            human.setGameMode(GameType.SURVIVAL); expectedTarget.setGameMode(GameType.SURVIVAL);
            var bow=skeleton.getMainHandItem().copy();
            test.assertTrue(bow.is(Items.BOW),"The skeleton holds its bow: "+bow);
            MonsterRoles.syncNativeContext(skeleton);
            MonsterRoles.nativeModel(skeleton).doHurtTarget(skeleton.level(),expectedTarget);
            float before=human.getHealth();
            test.assertTrue(MonsterRoles.attack(skeleton,human),"A bow-holding skeleton melees a human");
            test.assertTrue(human.getHealth()<before,"The swing hurts the human");
            test.assertValueEqual(human.getHealth(),expectedTarget.getHealth(),"The swing is the native skeleton's melee");
            test.assertTrue(ItemStack.matches(skeleton.getMainHandItem(),bow),"The bow stays in hand, unworn: "+skeleton.getMainHandItem());
            test.assertTrue(skeleton.level().getEntitiesOfClass(AbstractArrow.class,skeleton.getBoundingBox().inflate(10)).isEmpty(),
                    "A swing looses no arrow");
            test.succeed();
        });
    }

    @GameTest(maxTicks=200)
    public void consumedEggsRemainConsumedWhenTheSameBodyReconnects(GameTestHelper test) {
        var owner=actor(test);
        MonsterRoles.select(owner,"zombie");
        withEggs(owner);
        var children=new java.util.ArrayList<Zombie>();
        test.runAfterDelay(10,()->{
        cleanArena(owner);
        try {
            owner.getInventory().setSelectedSlot(1);
            var floor=owner.blockPosition().offset(2,-1,0);
            test.assertTrue(MonsterCompanions.useOn(owner,InteractionHand.MAIN_HAND,new BlockHitResult(Vec3.atCenterOf(floor),Direction.UP,floor,false)),"One selected baby egg creates one native mob");
            for(var child:owner.level().getEntitiesOfClass(Zombie.class,owner.getBoundingBox().inflate(8))) {
                if(owner.getUUID().equals(MonsterRoles.summonOwner(child))) children.add(child);
            }
            test.assertValueEqual(children.size(),1,"Exactly one baby from one egg");
            for(var child:children) {
                test.assertTrue(child.isBaby() && !child.canPickUpLoot(),"Native baby, no equipment pickup");
                test.assertValueEqual(child.getMaxHealth(),20f,"Native zombie health, not old custom 12HP");
                child.setTarget(owner); test.assertTrue(child.getTarget()==null,"Cannot attack summoner");
            }
            test.assertTrue(owner.getInventory().getItem(1).isEmpty(),"The successful egg is consumed");
            var adult=owner.getInventory().getItem(2).copy();
            MonsterRoles.onDisconnect(owner); MonsterRoles.onJoin(owner);
            test.assertTrue(owner.getInventory().getItem(1).isEmpty(),"Reconnect cannot refill a consumed egg");
            test.assertTrue(ItemStack.matches(owner.getInventory().getItem(2),adult),"Reconnect preserves the remaining adult egg");
            test.assertTrue(children.stream().allMatch(child->!child.isAlive()),"Disconnect dismisses the old body's companions");
        } finally { children.forEach(Entity::discard); remove(owner); }
        test.succeed();
        });
    }

    @GameTest(maxTicks=300)
    public void skeletonArrowsAreNativeUnpickableArrows(GameTestHelper test) {
        var player=actor(test);
        MonsterRoles.select(player,"skeleton");
        Runnable cleanup=()->{
            for(var arrow:player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(80))) if(arrow.getOwner()==player)arrow.discard();
            remove(player);
        };
        whenArenaTicking(test,player,()->{
        try {
            test.assertTrue(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"The skeleton draws its bow");
        } catch (RuntimeException | AssertionError error) { cleanup.run(); throw error; }
        test.runAfterDelay(25,()->{
            try {
                MonsterBow.release(player);
                test.assertTrue(MonsterRoles.status(player).contains("arrowsFired=1"),"One release looses one arrow: "+MonsterRoles.status(player));
                var arrows=player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(50)).stream()
                    .filter(a->a.getOwner()==player).toList();
                test.assertValueEqual(arrows.size(),1,"The arrow is in the world");
                var arrow=arrows.getFirst();
                test.assertValueEqual(arrow.pickup,AbstractArrow.Pickup.DISALLOWED,"Cannot farm arrows");
                test.assertTrue(!arrow.isCritArrow(),"Uses native mob arrow, no player full-draw critical");
                var source=MonsterRoles.nativeArrowShooter(arrow,player);
                test.assertTrue(!(source instanceof Player),"Difficulty source remains a native skeleton");
            } finally { cleanup.run(); }
            test.succeed();
        });
        });
    }

    @GameTest(maxTicks=200)
    public void movementUsesNativeMobAccelerationRatherThanRawAttribute(GameTestHelper test) {
        var player=actor(test);
        try {
            for(String kind:List.of("zombie","skeleton","creeper")) {
                MonsterRoles.select(player,kind);
                var mob=MonsterRoles.nativeModel(player);
                mob.setYRot(0); player.setYRot(0);
                mob.setDeltaMovement(Vec3.ZERO); player.setDeltaMovement(Vec3.ZERO);
                mob.setSpeed((float)mob.getAttributeValue(Attributes.MOVEMENT_SPEED));
                player.setSpeed((float)player.getAttributeValue(Attributes.MOVEMENT_SPEED));
                mob.moveRelative(mob.getSpeed(),new Vec3(0,0,mob.zza));
                player.moveRelative(player.getSpeed(),new Vec3(0,0,1));
                test.assertTrue(mob.getDeltaMovement().distanceTo(player.getDeltaMovement())<.000001,
                    "Actual native movement accelerator agrees for AI and player input");
            }
        } finally { remove(player); }
        test.succeed();
    }

    /**
     * The skeleton's bow follows a player's bow curve (docs/plan/骷髅专武.md §3): two ticks loose nothing and rest
     * nothing, ten ticks a weak arrow at that power's speed; the endless arrow is never spent. The rest after a shot is
     * the vanilla bow cooldown, during which a draw is refused and the owner's client told to stop its predicted draw.
     */
    @GameTest(maxTicks=400)
    public void skeletonBowLoosesWeakArrowsAndRestsAsAVanillaCooldown(GameTestHelper test) {
        var player=actor(test);
        var client=CLIENTS.get(player.getUUID());
        var server=player.level().getServer();
        var drawn=new int[1];
        var shot=new AbstractArrow[1];
        Runnable cleanup=()->{
            for(var arrow:player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(80))) if(arrow.getOwner()==player)arrow.discard();
            remove(player);
        };
        TestTeardown.atEnd(test,cleanup);
        whenArenaTicking(test,player,()->{
            cleanArena(player);
            MonsterRoles.select(player,"skeleton"); player.getInventory().setSelectedSlot(0);
            player.setYRot(0); player.setXRot(0);
            test.assertTrue(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"Role bow starts drawing");
            drawn[0]=server.getTickCount();
            test.startSequence().thenWaitUntil(()->test.assertTrue(server.getTickCount()-drawn[0]>=2,"Drawing"))
                .thenExecute(()->{
                    test.assertValueEqual(server.getTickCount()-drawn[0],2,"Released after two ticks");
                    player.releaseUsingItem();
                    test.assertTrue(MonsterRoles.status(player).contains("arrowsFired=0"),"Two ticks are too weak to loose an arrow");
                    test.assertFalse(player.getCooldowns().isOnCooldown(player.getMainHandItem()),"and the bow does not rest");
                    test.assertTrue(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"Bow can be drawn again at once");
                    drawn[0]=server.getTickCount();
                })
                .thenWaitUntil(()->test.assertTrue(server.getTickCount()-drawn[0]>=10,"Drawing"))
                .thenExecute(()->{
                    int held=server.getTickCount()-drawn[0];
                    player.setKnownMovement(Vec3.ZERO);
                    player.releaseUsingItem();
                    test.assertTrue(MonsterRoles.status(player).contains("arrowsFired=1"),"A ten-tick draw looses one arrow");
                    var arrows=player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(3)).stream()
                        .filter(a->a.getOwner()==player).toList();
                    test.assertValueEqual(arrows.size(),1,"One weak arrow");
                    shot[0]=arrows.getFirst();
                    // Speed is the full draw's 1.6 times this draw's power; the native spread tilts the direction a little
                    // and so changes the length by at most a few tenths whatever the difficulty.
                    double power=dev.rushorrot.core.round.BowProfile.base(20,20,0).power(held);
                    double speed=shot[0].getDeltaMovement().length(), expected=1.6*power;
                    test.assertTrue(speed>expected*.6 && speed<expected*1.45,"A weak draw's arrow is slow: "+speed+" for "+expected);
                    test.assertTrue(speed<1.6*.6,"Far slower than a full draw's: "+speed);
                    var endless=player.getInventory().getItem(MonsterBow.ENDLESS_ARROW_SLOT);
                    test.assertTrue(MonsterItems.matches(player,endless,MonsterBow.ENDLESS_ARROW) && endless.getCount()==1,"The endless arrow is not spent");
                    test.assertTrue(shot[0].getPickupItemStackOrigin().is(Items.ARROW) && !MonsterItems.bound(shot[0].getPickupItemStackOrigin()),
                        "The loosed arrow is a plain native arrow");
                    test.assertTrue(player.getCooldowns().isOnCooldown(player.getMainHandItem()),"The bow rests as a vanilla cooldown");
                    client.clearPackets();
                    test.assertFalse(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"A resting bow does not draw");
                    var flags=dev.rushorrot.monster.mixin.MonsterLivingAccessor.ror$livingFlags();
                    test.assertTrue(client.packets(net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket.class).stream()
                        .filter(data->data.id()==player.getId()).flatMap(data->data.packedItems().stream())
                        .anyMatch(value->value.id()==flags.id() && value.value() instanceof Byte bits && (bits & 1)==0),
                        "The refusal tells the owner's client it is not using its bow");
                    drawn[0]=server.getTickCount();
                })
                .thenWaitUntil(()->test.assertFalse(player.getCooldowns().isOnCooldown(player.getMainHandItem()),"Resting"))
                .thenExecute(()->{
                    var model=(dev.rushorrot.monster.mixin.MonsterSkeletonAccessor)MonsterRoles.nativeModel(player);
                    int rest=player.level().getDifficulty()==net.minecraft.world.Difficulty.HARD?model.ror$getHardAttackInterval():model.ror$getAttackInterval();
                    test.assertTrue(server.getTickCount()-drawn[0]>=rest-1,"The rest is the native interval: "+(server.getTickCount()-drawn[0])+" of "+rest);
                    test.assertTrue(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"Then it draws again");
                    player.releaseUsingItem();
                })
                .thenSucceed();
        });
    }

    /**
     * An arrow leaves from the player's own eyes, 0.1 below them as a player's bow (AbstractArrow's owner constructor),
     * lower when sneaking, and carries the shooter's horizontal motion ({@code Projectile.shootFromRotation}).
     */
    @GameTest(maxTicks=400)
    public void skeletonArrowLeavesFromThePlayersEyesWithItsMotion(GameTestHelper test) {
        var standing=actor(test); var sneaking=actor(test);
        TestTeardown.atEnd(test,()->{
            for(var player:List.of(standing,sneaking)) {
                for(var arrow:player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(80))) if(arrow.getOwner()==player)arrow.discard();
                remove(player);
            }
        });
        whenArenaTicking(test,standing,()->whenArenaTicking(test,sneaking,()->{
            for(var player:List.of(standing,sneaking)) {
                cleanArena(player);
                MonsterRoles.select(player,"skeleton"); player.getInventory().setSelectedSlot(0);
                player.setYRot(0); player.setXRot(0);
                test.assertTrue(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"The bow draws");
            }
            test.startSequence().thenIdle(21).thenExecute(()->{
                standing.setKnownMovement(new Vec3(1,0,0));
                standing.releaseUsingItem();
                var arrow=arrowOf(test,standing);
                test.assertTrue(Math.abs(arrow.getY()-(standing.getEyeY()-.1F))<1e-6,"A standing shot leaves 0.1 below the player's eyes: "+arrow.getY()+" for eyes at "+standing.getEyeY());
                // Aimed along +z: without the motion the arrow would drift sideways by the native spread alone.
                test.assertTrue(arrow.getDeltaMovement().x>.5,"The arrow carries the shooter's sideways motion: "+arrow.getDeltaMovement());

                // The crouching pose lowers the eyes; the sneak key itself is left up, as only the pose matters here.
                sneaking.setKnownMovement(Vec3.ZERO);
                sneaking.setPose(net.minecraft.world.entity.Pose.CROUCHING);
                sneaking.releaseUsingItem();
                var low=arrowOf(test,sneaking);
                test.assertTrue(Math.abs(low.getY()-(sneaking.getEyeY()-.1F))<1e-6,"A sneaking shot leaves 0.1 below the lowered eyes: "+low.getY()+" for eyes at "+sneaking.getEyeY());
                test.assertTrue(low.getY()<MonsterRoles.nativeModel(sneaking).getEyeY()-.4,"far below a native skeleton's eyes");
            }).thenSucceed();
        }));
    }

    /** The one arrow {@code player} has just loosed. */
    private static AbstractArrow arrowOf(GameTestHelper test,ServerPlayer player) {
        var arrows=player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(3)).stream()
            .filter(a->a.getOwner()==player).toList();
        test.assertValueEqual(arrows.size(),1,"One arrow");
        return arrows.getFirst();
    }

    @GameTest(maxTicks=1200)
    public void creeperUsesNativeBlastThatBreaksBlocksAndSparesIllegalVictims(GameTestHelper test) {
        var creeper=actor(test); var human=actor(test);
        human.teleportTo(creeper.getX()+1.5,creeper.getY(),creeper.getZ());
        var pig=EntityTypes.PIG.create(creeper.level(),net.minecraft.world.entity.EntitySpawnReason.COMMAND);
        pig.setNoAi(true); pig.snapTo(creeper.position().add(-1.5,0,0)); creeper.level().addFreshEntity(pig);
        float pigHealth=pig.getHealth();
        MonsterRoles.select(creeper,"creeper");
        test.runAfterDelay(80,()->{
            var level=creeper.level(); var rules=level.getGameRules();
            boolean griefing=rules.get(net.minecraft.world.level.gamerules.GameRules.MOB_GRIEFING);
            var planks=List.of(creeper.blockPosition().north(2),creeper.blockPosition().north(2).above(),creeper.blockPosition().south(2));
            try {
                rules.set(net.minecraft.world.level.gamerules.GameRules.MOB_GRIEFING,true,level.getServer());
                for(var pos:planks)level.setBlockAndUpdate(pos,Blocks.OAK_PLANKS.defaultBlockState());
                double walkingSpeed=creeper.getAttributeValue(Attributes.MOVEMENT_SPEED);
                // A human's earlier hit would make any other death a player kill; the creeper's own blast still pays nothing.
                creeper.setLastHurtByPlayer(human.getUUID(),100);
                test.assertTrue(MonsterRoles.ignite(creeper),"Native creeper fuse starts");
                test.assertTrue(MonsterRoles.ignite(creeper),"Repeated held input keeps the same native fuse active");
                test.assertTrue(walkingSpeed>0,"Creeper walking speed is positive");
                test.assertValueEqual(creeper.getAttributeValue(Attributes.MOVEMENT_SPEED),walkingSpeed,"Priming and repeated ignition preserve normal walking speed");
                // The held fuse runs to its blast inside this callback, so no other test can flip mobGriefing mid-fuse.
                for(int tick=0;tick<40&&creeper.isAlive();tick++)dev.rushorrot.monster.MonsterCreeper.tick(creeper);
                test.assertFalse(creeper.isAlive(),"Blast ends the prototype body");
                for(var pos:planks)test.assertTrue(level.getBlockState(pos).isAir(),"The native blast breaks nearby planks: "+pos);
                test.assertTrue(human.getHealth()<20 || !human.isAlive(),"Legal human receives native blast damage");
                test.assertTrue(pig.getHealth()<pigHealth,"Native animals receive the native blast damage");
                var loot=level.getEntitiesOfClass(ItemEntity.class,creeper.getBoundingBox().inflate(5));
                test.assertTrue(loot.stream().noneMatch(item -> item.getItem().is(Items.FLINT_AND_STEEL)),"Bound role controls do not drop as loot");
                // Gunpowder rolls 0–2, so this catches a lost self-detonation gate on about two runs in three; outside a
                // round there is no worth, so experience and spoils cannot be observed here.
                test.assertTrue(loot.stream().noneMatch(item -> item.getItem().is(Items.GUNPOWDER)),"A creeper's own blast leaves no native loot");
            } finally {
                rules.set(net.minecraft.world.level.gamerules.GameRules.MOB_GRIEFING,griefing,level.getServer());
                pig.discard(); remove(creeper); remove(human);
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks=200)
    public void realEquipmentMovesInternallyAndConservesWorldItems(GameTestHelper test) {
        var player=actor(test); var observer=actor(test);
        var items=new java.util.ArrayList<ItemEntity>();
        whenArenaTicking(test,player,()->{
        cleanArena(player);
        try {
            MonsterRoles.select(player,"zombie");
            var sword=drop(player,new ItemStack(Items.DIAMOND_SWORD));items.add(sword);sword.playerTouch(player);
            test.assertTrue(sword.isRemoved(),"Accepted world weapon is consumed once");
            player.getInventory().setItem(4,take(player,Items.DIAMOND_SWORD)); player.getInventory().setSelectedSlot(4);
            MonsterRoles.repairLoadout(player);
            test.assertTrue(MonsterRoles.actualEquipment(player,EquipmentSlot.MAINHAND).is(Items.DIAMOND_SWORD),"Selected inventory weapon is the actual equipment");
            test.assertTrue(MonsterRoles.nativeModel(player).getAttributeValue(Attributes.ATTACK_DAMAGE)>3,"Native weapon modifiers apply to combat model");
            test.assertTrue(Math.abs(player.getAttributeValue(Attributes.ATTACK_SPEED)-1)<.00001,"Weapon modifiers cannot freeze melee indicator");
            var helmet=drop(player,new ItemStack(Items.IRON_HELMET));items.add(helmet);helmet.playerTouch(player);
            player.setItemSlot(EquipmentSlot.HEAD,take(player,Items.IRON_HELMET)); MonsterRoles.repairLoadout(player);
            test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),"Explicitly equipped armor supplies physical protection");
            var worse=drop(player,new ItemStack(Items.LEATHER_HELMET));items.add(worse);worse.playerTouch(player);
            test.assertTrue(worse.isRemoved() && player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),"Picking up weaker armor stores it without changing the equipped helmet");
            player.getInventory().setSelectedSlot(1);
            var packet=new net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket(player.getId(),List.of(
                com.mojang.datafixers.util.Pair.of(EquipmentSlot.MAINHAND,player.getMainHandItem())));
            MonsterRoles.repairLoadout(player);
            test.assertTrue(Math.abs(player.getAttributeValue(Attributes.ATTACK_SPEED)-1)<.00001,"Skill control preserves melee indicator");
            var rewritten=(net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket)MonsterDisguise.rewrite(observer,packet);
            test.assertTrue(rewritten.getSlots().stream().anyMatch(pair->pair.getFirst()==EquipmentSlot.MAINHAND && ItemStack.matches(pair.getSecond(),player.getMainHandItem())),"Observer sees the selected real item including a moved control");
            player.getInventory().setSelectedSlot(4); MonsterRoles.repairLoadout(player);
            MonsterRoles.onDisconnect(player);MonsterRoles.onJoin(player);
            player.getInventory().setSelectedSlot(4);MonsterRoles.repairLoadout(player);
            test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET) && MonsterRoles.actualEquipment(player,EquipmentSlot.MAINHAND).is(Items.DIAMOND_SWORD),"Gear survives model rebinding");
            MonsterRoles.dropRoleEquipment(player,true);MonsterRoles.dropRoleEquipment(player,true);
            var returned=player.level().getEntitiesOfClass(ItemEntity.class,player.getBoundingBox().inflate(2));
            test.assertValueEqual(returned.stream().filter(e->e.getItem().is(Items.DIAMOND_SWORD)).mapToInt(e->e.getItem().getCount()).sum(),1,"World sword returns once");
            test.assertValueEqual(returned.stream().filter(e->e.getItem().is(Items.IRON_HELMET)).mapToInt(e->e.getItem().getCount()).sum(),1,"World helmet returns once");
        } finally {
            items.forEach(Entity::discard);
            remove(player);remove(observer);
            for(var item:player.level().getEntitiesOfClass(ItemEntity.class,player.getBoundingBox().inflate(5)))item.discard();
        }
        test.succeed();
        });
    }

    @GameTest(maxTicks=300)
    public void skeletonStoresWorldWeaponsAndShootsSelectedEnchantedBowAsItIs(GameTestHelper test) {
        var player=actor(test);var items=new java.util.ArrayList<ItemEntity>();
        MonsterRoles.select(player,"skeleton");
        var expectedBow=new ItemStack(Items.BOW);
        Runnable cleanup=()->{
            items.forEach(Entity::discard);
            for(var e:player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(20)))if(e.getOwner()==player)e.discard();
            remove(player);
            for(var e:player.level().getEntitiesOfClass(ItemEntity.class,player.getBoundingBox().inflate(5)))e.discard();
        };
        whenArenaTicking(test,player,()->{
        cleanArena(player);
        try {
            var sword=drop(player,new ItemStack(Items.NETHERITE_SWORD));items.add(sword);sword.playerTouch(player);
            test.assertTrue(sword.isRemoved() && MonsterRoles.actualEquipment(player,EquipmentSlot.MAINHAND).is(Items.BOW),"Picking up a sword stores it and preserves the selected bow");
            var ownBow=player.getMainHandItem().copy();
            test.assertTrue(MonsterBow.sortieBow(player,ownBow),"The born bow is the sortie's own");
            expectedBow.enchant(player.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.POWER),3);
            var enchanted=drop(player,expectedBow.copy());items.add(enchanted);enchanted.playerTouch(player);
            test.assertTrue(enchanted.isRemoved(),"The world bow enters the real inventory");
            int worldSlot=-1;
            for(int slot=0;slot<36;slot++) if (ItemStack.matches(player.getInventory().getItem(slot),expectedBow)) worldSlot=slot;
            player.getInventory().setSelectedSlot(worldSlot);
            MonsterRoles.repairLoadout(player);
            test.assertFalse(MonsterBow.sortieBow(player,player.getMainHandItem()),"A picked-up world bow is not the sortie's own");
            var shown=((net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket)dev.rushorrot.monster.MonsterBowDisplay.rewrite(player,
                new net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket(worldSlot,player.getMainHandItem()))).contents();
            test.assertTrue(ItemStack.matches(shown,expectedBow),"The owner sees the world bow exactly as it is, never renamed or barred");
            player.setShiftKeyDown(true);
            test.assertTrue(MonsterRoles.useControl(player,InteractionHand.MAIN_HAND),"The world bow draws natively");
        } catch (RuntimeException | AssertionError error) { cleanup.run(); throw error; }
        test.runAfterDelay(25,()->{
            try {
                MonsterBow.release(player);
                var arrows=player.level().getEntitiesOfClass(AbstractArrow.class,player.getBoundingBox().inflate(3)).stream()
                    .filter(a->a.getOwner()==player).toList();
                test.assertValueEqual(arrows.size(),1,"A sneaking release with a world bow is one ordinary arrow");
                test.assertTrue(ItemStack.matches(arrows.getFirst().getWeaponItem(),expectedBow),"Native arrow carries real enchanted weapon");
                test.assertTrue(MonsterRoles.status(player).contains("reserveArrowsFired=0"),"No reserve arrow is loosed");
                player.getInventory().setSelectedSlot(0);
                test.assertTrue(MonsterBow.sortieBow(player,player.getMainHandItem()),"The skeleton's own bow is still its sortie bow");
                MonsterRoles.dropRoleEquipment(player,true);
                test.assertValueEqual(player.level().getEntitiesOfClass(ItemEntity.class,player.getBoundingBox().inflate(3)).stream()
                    .filter(e->e.getItem().is(Items.BOW)).count(),1L,"Only world bow returns; generated bow never drops");
            } finally { cleanup.run(); }
            test.succeed();
        });
        });
    }

    @GameTest(maxTicks=200)
    public void undeadBreathingEffectsAndSmiteUseNativeSpecies(GameTestHelper test) {
        var player=actor(test);var human=actor(test);
        try {
            var sword=new ItemStack(Items.IRON_SWORD);
            sword.enchant(player.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.SMITE),2);
            for(String kind:List.of("zombie","skeleton","creeper")) {
                MonsterRoles.select(player,kind);
                var mob=MonsterRoles.nativeModel(player);
                test.assertValueEqual(player.canBreatheUnderwater(),mob.canBreatheUnderwater(),"Breathing matches native species");
                for(var effect:List.of(net.minecraft.world.effect.MobEffects.POISON,net.minecraft.world.effect.MobEffects.REGENERATION)) {
                    var potion=new net.minecraft.world.effect.MobEffectInstance(effect,200);
                    test.assertValueEqual(player.canBeAffected(potion),mob.canBeAffected(potion),"Potion immunity matches native species");
                }
                var source=player.damageSources().playerAttack(human);
                float nativeDamage=net.minecraft.world.item.enchantment.EnchantmentHelper.modifyDamage(player.level(),sword,mob,source,7);
                float roleDamage=net.minecraft.world.item.enchantment.EnchantmentHelper.modifyDamage(player.level(),sword,player,source,7);
                test.assertValueEqual(roleDamage,nativeDamage,"Smite predicates use role species");
                test.assertValueEqual(roleDamage,kind.equals("creeper")?7f:12f,"Smite bonus applies to undead roles only");
            }
            MonsterRoles.clear(player);test.assertTrue(!player.canBreatheUnderwater(),"Human breathing restores after clear");
        } finally { remove(player);remove(human); }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void daylightNeverIgnitesPlayerRolesOrWearsTheirHelmets(GameTestHelper test) {
        var player=actor(test);
        var clock=player.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
            .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
        long daytime=player.level().clockManager().getInstance(clock).totalTicks();
        var weather=player.level().getWeatherData();
        boolean raining=weather.isRaining(),thundering=weather.isThundering();
        int clearTime=weather.getClearWeatherTime(),rainTime=weather.getRainTime(),thunderTime=weather.getThunderTime();
        weather.setClearWeatherTime(6000);weather.setRaining(false);weather.setThundering(false);
        player.level().setBlockAndUpdate(player.blockPosition().above(3),Blocks.AIR.defaultBlockState());
        player.level().clockManager().setTotalTicks(clock,6000);
        whenArenaTicking(test,player,()->{
          cleanArena(player);
          try {
            test.assertTrue(player.level().canSeeSky(player.blockPosition()), "The daylight control is exposed to the sky");
            for(String kind:List.of("zombie","skeleton","creeper")) {
                MonsterRoles.select(player,kind);
                for(var slot:List.of(EquipmentSlot.HEAD,EquipmentSlot.CHEST,EquipmentSlot.LEGS,EquipmentSlot.FEET))player.setItemSlot(slot,ItemStack.EMPTY);
                player.clearFire();
                for(int i=0;i<500;i++)MonsterRoles.updateEnvironment(player);
                test.assertTrue(!player.isOnFire(), "Bareheaded player role never ignites in sunlight: "+kind);
                if(!kind.equals("creeper")) {
                    var stack=new ItemStack(Items.IRON_HELMET);
                    stack.setDamageValue(stack.getMaxDamage()-1);
                    int originalDamage=stack.getDamageValue();
                    var helmet=drop(player,stack);
                    try {
                        helmet.playerTouch(player);
                        player.setItemSlot(EquipmentSlot.HEAD,take(player,Items.IRON_HELMET));
                        test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET), "Control helmet is equipped");
                        for(int i=0;i<1500;i++)MonsterRoles.updateEnvironment(player);
                        var equipped=player.getItemBySlot(EquipmentSlot.HEAD);
                        test.assertTrue(equipped.is(Items.IRON_HELMET) && equipped.getDamageValue()==originalDamage,
                                "Sunlight neither wears nor breaks a player monster's helmet: "+kind);
                    } finally { helmet.discard(); }
                }
                player.setRemainingFireTicks(100);
                MonsterRoles.updateEnvironment(player);
                test.assertTrue(player.getRemainingFireTicks()==100, "Existing environmental fire is preserved: "+kind);
                player.setInvulnerableTime(0);
                player.damageCooldownTime=0;
                float health=player.getHealth();
                player.hurtServer(player.level(),player.damageSources().onFire(),1);
                test.assertTrue(player.getHealth()<health, "Disabling daylight ignition grants no fire-damage immunity: "+kind);
                player.damageCooldownTime=0;
                health=player.getHealth();
                player.hurtServer(player.level(),player.damageSources().lava(),4);
                test.assertTrue(player.getHealth()<health, "Lava damage still applies to every player role: "+kind);
                player.clearFire();
            }
          } finally {
            player.level().clockManager().setTotalTicks(clock,daytime);
            weather.setClearWeatherTime(clearTime);weather.setRainTime(rainTime);weather.setThunderTime(thunderTime);
            weather.setRaining(raining);weather.setThundering(thundering);
            remove(player);
          }
          test.succeed();
        });
    }


    @GameTest(maxTicks=200)
    public void armorProtectsWithoutPlayerWearAndGearDoesNotGrantHumanAbilities(GameTestHelper test) {
        var player=actor(test);var human=actor(test);
        MonsterRoles.select(player,"zombie");
        test.runAfterDelay(80,()->{
            cleanArena(player);
            try {
                drop(player,new ItemStack(Items.IRON_HELMET)).playerTouch(player);
                player.setItemSlot(EquipmentSlot.HEAD,take(player,Items.IRON_HELMET));
                test.assertTrue(player.getAttributeValue(Attributes.ARMOR)>=2,"Native intrinsic armor remains");
                // Equipment synchronization is normally performed by the next
                // entity tick; let native Player update its physical attributes.
                test.runAfterDelay(2,()->{
                    try {
                        test.assertTrue(player.getAttributeValue(Attributes.ARMOR)>2,"World helmet adds real physical armor");
                        int wear=player.getItemBySlot(EquipmentSlot.HEAD).getDamageValue();
                        float before=player.getHealth();
                        player.hurtServer(player.level(),player.damageSources().playerAttack(human),6);
                        test.assertTrue(player.getHealth()<before && player.getHealth()>before-6,"Actual vanilla armor reduces damage");
                        test.assertValueEqual(player.getItemBySlot(EquipmentSlot.HEAD).getDamageValue(),wear,"Mob armor avoids player impact wear");
                        drop(player,new ItemStack(Items.ELYTRA)).playerTouch(player);
                        player.setItemSlot(EquipmentSlot.CHEST,take(player,Items.ELYTRA));
                        test.assertTrue(player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA),"Native zombie can wear elytra as gear");
                        player.setOnGround(false);player.setDeltaMovement(0,-.5,0);
                        test.assertTrue(!player.tryToStartFallFlying(),"Equipping elytra does not grant monster flight");
                        var sword=new ItemStack(Items.DIAMOND_SWORD);
                        sword.enchant(player.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                            .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.VANISHING_CURSE),1);
                        drop(player,sword).playerTouch(player);
                        MonsterRoles.dropRoleEquipment(player,true);
                        test.assertTrue(player.level().getEntitiesOfClass(ItemEntity.class,player.getBoundingBox().inflate(3)).stream()
                            .noneMatch(e->e.getItem().is(Items.DIAMOND_SWORD)),"Vanishing applies to world gear on death");
                        MonsterRoles.clear(player);
                        player.setItemSlot(EquipmentSlot.CHEST,new ItemStack(Items.ELYTRA));
                        player.setOnGround(false);player.setDeltaMovement(0,-.5,0);
                        test.assertTrue(player.tryToStartFallFlying(),"Human gliding remains available after role clear");
                    } finally {
                        remove(player);remove(human);
                        for(var item:player.level().getEntitiesOfClass(ItemEntity.class,player.getBoundingBox().inflate(5)))item.discard();
                    }
                    test.succeed();
                });
            } catch(RuntimeException error) { remove(player);remove(human);throw error; }
        });
    }

    private static void cleanArena(ServerPlayer player) {
        // The GameTest run directory can retain these private arenas across
        // processes. Clear old projectiles/items/mobs after entity loading.
        for(var entity:player.level().getEntitiesOfClass(Entity.class,player.getBoundingBox().inflate(8)))
            if(!(entity instanceof ServerPlayer))entity.discard();
    }

    private static ItemEntity drop(ServerPlayer player,ItemStack stack) {
        var item=new ItemEntity(player.level(),player.getX(),player.getY(),player.getZ(),stack);
        item.setNoPickUpDelay();player.level().addFreshEntity(item);return item;
    }

    private static ItemStack take(ServerPlayer player,net.minecraft.world.item.Item item) {
        for(int slot=0;slot<36;slot++) if(player.getInventory().getItem(slot).is(item) && !MonsterItems.bound(player.getInventory().getItem(slot)))
            return player.getInventory().removeItemNoUpdate(slot);
        throw new IllegalStateException("Missing picked-up item "+item);
    }

    /** Forced arena chunks load asynchronously; item-entity queries skip sections that are not yet accessible. */
    public static void whenArenaTicking(GameTestHelper test, ServerPlayer player, Runnable action) {
        var level=player.level();var center=player.blockPosition();
        test.startSequence().thenIdle(10).thenWaitUntil(()->{
            for(int dx=-8;dx<=8;dx+=16)for(int dz=-8;dz<=8;dz+=16)
                test.assertTrue(level.isPositionEntityTicking(center.offset(dx,0,dz)),"Actor arena entities are ticking");
        }).thenExecute(action);
    }

    /**
     * Random birth gear may put a spear in a zombie's hand (a bow for skeletons), whose native inputs have their
     * own suites and refuse plain melee; a melee test holds an empty hotbar slot instead.
     */
    /**
     * A role outside a formal sortie reads as one star and brings no eggs of its own (docs/plan/悬赏分档与追猎强度.md §5.2):
     * tests of egg mechanics hand it one baby egg in slot 1 and one adult egg in slot 2, the way a zombie used to start.
     */
    public static void withEggs(ServerPlayer player) {
        player.getInventory().setItem(1, dev.rushorrot.monster.MonsterCompanions.egg(player, true, MonsterForm.ZOMBIE));
        player.getInventory().setItem(2, dev.rushorrot.monster.MonsterCompanions.egg(player, false, MonsterForm.ZOMBIE));
    }

    public static void emptyHanded(ServerPlayer player) {
        player.getInventory().setItem(8,ItemStack.EMPTY);
        player.getInventory().setSelectedSlot(8);
        MonsterRoles.repairLoadout(player);
    }

    /** A player in an arena of its own ({@link TestArenas}), released when the test ends. */
    public static ServerPlayer actor(GameTestHelper test) { return actor(test,ACTOR_ARENA,""); }
    /**
     * An actor with 36 blocks of clearance around its arena: for fixtures whose mobs answer calls from 35 blocks
     * around (zombified piglins), which at the default clearance would hear the neighbouring tests' calls.
     */
    public static ServerPlayer secludedActor(GameTestHelper test) { return actor(test,ACTOR_ARENA.clearance(36),"s"); }
    private static ServerPlayer actor(GameTestHelper test,TestArenas.Arena.Spec spec,String suffix) {
        var server=test.getLevel().getServer();
        var arena=TestArenas.claim(test,spec);
        var profile=new GameProfile(java.util.UUID.randomUUID(),"HRRole"+arena.id()+suffix);
        var client=new TestClient(server,profile);
        var player=client.place(test.getLevel());
        CLIENTS.put(player.getUUID(),client);
        var center=arena.center();
        player.teleportTo(center.x,center.y,center.z);
        test.getLevel().setBlockAndUpdate(player.blockPosition().above(3),Blocks.BARRIER.defaultBlockState());
        player.setGameMode(GameType.SURVIVAL);
        client.acknowledge();
        return player;
    }
    /** The fixture client behind an {@link #actor}: the packets the server sent that player. */
    public static TestClient client(ServerPlayer player) { return CLIENTS.get(player.getUUID()); }
    public static void remove(ServerPlayer player) {
        MonsterRoles.clear(player); MonsterDisguise.clear(player);
        var client=CLIENTS.remove(player.getUUID());
        if(client!=null)client.close();else player.level().getServer().getPlayerList().remove(player);
    }
}
