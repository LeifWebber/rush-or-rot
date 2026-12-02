package dev.hardrush.gametest;

import dev.hardrush.core.lobby.plan.Landing;
import dev.hardrush.core.lobby.plan.LandingRules;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.round.*;
import dev.hardrush.monster.MonsterRoles;
import dev.hardrush.round.*;
import dev.hardrush.world.*;
import dev.hardrush.book.WrittenBookPort;
import dev.hardrush.celebration.*;
import dev.hardrush.lobby.*;
import dev.hardrush.monster.MonsterRoundRuntime;
import dev.hardrush.player.PlayerProfiles;
import java.util.*;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.phys.*;

/** Own isolated JVM; all player decisions enter native position/block/entity/item/container handlers. */
public final class FullFlowGameTest {
    @GameTest(maxTicks=90000)
    public void commandFreeAssemblyHuntReturnAltarRescueCelebrationAndLibrary(GameTestHelper test) {
        if(!Boolean.getBoolean(TestProperties.FULL_FLOW)){test.succeed();return;}
        var f=new LobbyRuntimeGameTest.Fixture(test);
        var visitor=f.new Peer("LibraryVisitor");
        var state=new State(f,test);
        test.onEachTick(()->{
            if(f.clock!=null)f.clock.accumulateAndGet(System.nanoTime(),Math::max);
            test.assertFalse(!state.expectedFailure && RoundRuntime.sessionState(f.server).filter(s->s==RoundSession.State.FAILED).isPresent(),"Full flow failed: "+RoundRuntime.status(f.server));
        });
        var seq=test.startSequence().thenWaitUntil(()->f.await(RoundRuntime.sessionState(f.server).filter(s->s==RoundSession.State.OPEN).isPresent(),"Full-flow bootstrap"))
                .thenExecute(f::installClock).thenExecute(()->{
                    try { var clock=TenRoundGameTest.class.getDeclaredField("accelerated");clock.setAccessible(true);clock.set(null,f.clock); }
                    catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
                });
        f.monster.login(seq); f.target.login(seq); visitor.login(seq);
        seq.thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.WAITING&&!f.session.mutationPending(),"Camp ready"))
                .thenExecute(()->state.assembly(f.monster.player))
                .thenWaitUntil(()->f.await(f.monster.participant()!=null&&f.monster.participant().ready()&&!f.session.mutationPending(),"First spatial readiness"))
                .thenExecute(()->state.assembly(f.target.player))
                .thenWaitUntil(()->f.await(f.target.participant()!=null&&f.target.participant().ready()&&!f.session.mutationPending(),"Second spatial readiness"))
                .thenExecute(()->f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(()->f.await(f.humansReady(),"Two admitted human lives"))
                .thenExecute(() -> {
                    f.prepareArena();
                    // This combat fixture runs after the first-dusk grace period, at midnight for the zombie body.
                    var daylight = f.level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                            .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
                    f.level.clockManager().setTotalTicks(daylight, dev.hardrush.core.combat.DuskPact.DUSK_TICKS + 5_000);
                })
                .thenWaitUntil(()->f.await(f.arenaTicking(),"Bounded fixture arena ticking"))
                .thenExecute(()->{
                    f.target.move(f.anchor);f.monster.move(f.anchor.add(10,0,0));
                    f.monster.player.getInventory().setItem(0,new ItemStack(Items.DIAMOND,3));
                    f.monster.player.getEnderChestInventory().setItem(0,new ItemStack(Items.EMERALD,6));
                    f.humanDrops=new AABB(f.monster.player.blockPosition()).inflate(5);
                    f.killMonsterPeer(false);
                })
                .thenWaitUntil(()->f.await(f.monsterReady(true),"Hardcore death in camp"))
                .thenExecute(()->{f.monster.player=f.monster.current();HuntInputFixtures.role(f.monster.player,"zombie");})
                .thenWaitUntil(()->f.await(!f.session.mutationPending(),"Role saved"))
                .thenExecute(state::withdrawalShortcut)
                .thenExecute(()->f.clock.addAndGet(TimeUnit.SECONDS.toNanos(46)))
                .thenExecute(()->HuntInputFixtures.hunt(f.monster.client,f.target.profile.id()))
                .thenWaitUntil(()->f.await(f.deployed(1),"Model right click safely deployed"))
                .thenExecute(state::withdrawalShortcut)
                .thenIdle(5)
                .thenExecute(()->{
                    state.use(f.monster.player,7);state.use(f.monster.player,7);
                    test.assertTrue(LobbyRuntime.channeling(f.monster.player),"Return item starts once and repeated right click does not interrupt itself");
                }).thenIdle(8)
                .thenExecute(()->{
                    test.assertTrue(f.monster.player.getInventory().getItem(7).is(Items.ECHO_SHARD),"Tick repair preserves fixed return control");
                })
                // The echo shard's held hint states the rule; the channel's countdown outranks it on the action bar.
                .thenWaitUntil(()->f.await(state.actionBar(f.monster.client.packets(),"正在返回营地"),"Return progress shows on the action bar"))
                .thenExecute(()->{
                    test.assertTrue(LobbyRuntime.channeling(f.monster.player),"Progress action bar appears while the return is still channeling");
                    f.monster.keys(true);
                }).thenIdle(2)
                // Walking never breaks a return (docs/plan/击败锁定与怪物平衡.md §3). Left alone, the channel would finish
                // and its commit would carry the monster to camp in the middle of the click checks below.
                .thenExecute(()->{
                    test.assertTrue(LobbyRuntime.channeling(f.monster.player),"Walking keeps the return channel");
                    f.monster.keys(false);
                    f.monster.player.connection.handlePunch(ServerboundPunchPacket.INSTANCE);
                    test.assertFalse(LobbyRuntime.channeling(f.monster.player),"A punch ends the channel before it can return");
                    test.assertTrue(f.monster.player.getOffhandItem().isEmpty(),"Native click fixture models an empty off hand");
                    state.clickBlock(f.monster.player,7,f.monster.player.blockPosition().below());
                    test.assertTrue(LobbyRuntime.channeling(f.monster.player),"Right-clicking a block starts return; the off-hand packets of that click do not break it");
                    f.monster.player.connection.handlePunch(ServerboundPunchPacket.INSTANCE);
                }).thenIdle(2)
                .thenExecute(()->{
                    var p=f.monster.player;
                    var pig=net.minecraft.world.entity.EntityTypes.PIG.create(p.level(),net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                    pig.snapTo(p.getX()+1.5,p.getY(),p.getZ(),0,0);pig.setNoAi(true);p.level().addFreshEntity(pig);
                    state.clickEntity(p,7,pig.getId());
                    test.assertTrue(LobbyRuntime.channeling(p),"Right-clicking a creature starts return; the off-hand packets of that click do not break it");
                    pig.discard();
                    p.connection.handlePunch(ServerboundPunchPacket.INSTANCE);
                }).thenIdle(2)
                .thenExecute(()->{
                    state.use(f.monster.player,7); f.monster.player.connection.handlePunch(ServerboundPunchPacket.INSTANCE);
                    test.assertFalse(LobbyRuntime.channeling(f.monster.player),"Punch cancels return");
                    state.use(f.monster.player,7); state.use(f.monster.player,2);
                    test.assertFalse(LobbyRuntime.channeling(f.monster.player),"Ordinary item attempt cancels return");
                    state.use(f.monster.player,7); f.monster.player.setInvulnerableTime(0);
                    f.monster.player.hurtServer(f.level,f.monster.player.damageSources().generic(),1);
                    test.assertFalse(LobbyRuntime.channeling(f.monster.player),"Damage cancels return");
                    state.use(f.monster.player,7); state.use(f.monster.player,1);
                    test.assertFalse(LobbyRuntime.channeling(f.monster.player),"Skill input cancels return before casting");
                })
                .thenWaitUntil(()->f.await(!MonsterRoundRuntime.casting(f.monster.player)&&!f.session.mutationPending(),"Skill durable reservation drained"))
                .thenExecute(()->{
                    var left=f.target.player;
                    f.target.disconnect();
                    // The socket closed on its network thread; the leave is still handled, and the old body released.
                    test.assertFalse(f.service("PROFILES",dev.hardrush.player.PlayerProfiles.class).manages(left),"A real-socket disconnect releases the profile entry");
                })
                .thenWaitUntil(()->f.await(!f.target.participant().online()&&!f.session.mutationPending(),"Only human offline commits"))
                .thenExecute(()->{
                    test.assertValueEqual(f.round().phase(),RoundPhase.RESCUE,"The last human leaving starts a rescue instead of idling forever");
                    test.assertTrue(f.round().awaitingReconnect(),"The rescue waits for the offline human to reconnect");
                    test.assertTrue(MonsterRoundRuntime.canAct(f.monster.player),"A monster out hunting still acts in the rescue: skills, pickups, a floor revival totem");
                    test.assertValueEqual(f.target.participant().role(),ParticipantRole.HUMAN_ACTIVE,"Offline human retains eligibility without a wipe");
                });
        f.target.login(seq);
        seq.thenWaitUntil(()->f.await(f.target.participant().online()&&!dev.hardrush.player.PlayerProfiles.isLocked(f.target.player)&&!f.session.mutationPending(),"Human reconnect restores same life"))
                .thenExecute(()->test.assertValueEqual(f.round().phase(),RoundPhase.RUNNING,"The reconnect ends the rescue"))
                .thenExecute(()->{
                    f.monster.move(f.target.player.position().add(1,0,0)); f.target.player.removeAllEffects();f.target.player.setAbsorptionAmount(0);f.target.player.setHealth(1);f.target.player.setInvulnerableTime(0);
                    f.monster.player.connection.handleAttack(new ServerboundAttackPacket(f.target.player.getId()));
                })
                .thenWaitUntil(()->{
                    if(f.target.player.isAlive()){
                        f.monster.client.acknowledge();
                        f.monster.player.connection.handleAttack(new ServerboundAttackPacket(f.target.player.getId()));
                        if(++state.attacks>200)throw new IllegalStateException("Packet melee stalled: monster="+f.monster.player.position()+" target="+f.target.player.position()+" health="+f.target.player.getHealth()+" canAct="+MonsterRoundRuntime.canAct(f.monster.player)+" clientLoaded="+f.monster.player.connection.hasClientLoaded()+" legal="+MonsterRoles.legalTarget(f.monster.profile.id(),f.level,f.target.player)+" line="+f.monster.player.hasLineOfSight(f.target.player)+" nativeRange="+MonsterRoles.nativeModel(f.monster.player).isWithinMeleeAttackRange(f.target.player)+" targetInvul="+f.target.player.getAbilities().invulnerable+" targetLocked="+dev.hardrush.player.PlayerProfiles.isLocked(f.target.player)+" lookup="+f.level.getEntity(f.target.player.getId())+" body="+MonsterRoles.status(f.monster.player));
                    }
                    f.await(f.round().phase()==RoundPhase.RESCUE&&f.monster.participant().revivalEntitled()&&!f.session.mutationPending(),"Death batch grants entitlement then starts rescue");})
                .thenExecute(()->{
                    test.assertValueEqual(f.session.view().orElseThrow().remainingPhaseMillis(),60000L,"Rescue starts at sixty seconds under controlled clock");
                    test.assertValueEqual(f.monster.participant().role(),dev.hardrush.core.round.ParticipantRole.MONSTER_LOBBY,"The kill's revival sends the hunter straight back to the camp");
                })
                .thenWaitUntil(()->f.await(f.monsterReady(false),"Recalled hunter is in the camp with a deployment cooldown"));
        if (System.getProperty(TestProperties.FULL_FLOW_FAULT,"none").equals("revival")) {
            seq.thenExecute(state::revivalFault)
                    .thenWaitUntil(()->f.await(state.io.isDone(),"Real SQLite revival fault installed"))
                    .thenExecute(()->{state.io.join();state.expectedFailure=true;state.altar(f.monster.player);})
                    .thenWaitUntil(()->f.await(f.session.state()==RoundSession.State.FAILED,"Revival write rejection enters isolation"))
                    .thenExecute(()->{
                        test.assertTrue(f.monster.participant().revivalEntitled(),"Failed transaction does not consume qualification");
                        test.assertValueEqual(f.monster.participant().lifeSequence(),1,"No new human life published");
                        test.assertValueEqual(f.monster.participant().role(),ParticipantRole.MONSTER_LOBBY,"Monster remains quarantined in camp");
                        System.out.println("FULL_FLOW_REVIVAL_FAULT_PASS qualification/life retained; real SQLite abort; no admission");
                        f.monster.disconnect();f.target.player=f.target.current();f.target.disconnect();visitor.disconnect();state.clearClock();
                    }).thenSucceed();
            return;
        }
        seq.thenExecute(()->{
                    test.assertTrue(f.monster.participant().monsterCooldownNanos()>0,"Return starts sortie cooldown");
                    f.monster.player=f.monster.current();
                    if(dev.hardrush.core.round.MonsterCoins.enabled(f.round().rules())){
                        var plan=LobbyPlanFixtures.plan(f.server);var feet=f.monster.player.blockPosition();
                        test.assertTrue(LandingRules.scatterAllowed(plan,Landing.ALTAR,LandingRules.candidates(plan,Landing.ALTAR).getFirst(),feet.getX(),feet.getY(),feet.getZ()),"A revival-earning kill summons the hunter to the altar steps");
                    }
                    test.assertFalse(dev.hardrush.lobby.RevivalAltar.channeling(f.monster.player),"Arriving at the steps starts no rite");
                    state.altar(f.monster.player);
                })
                .thenIdle(40)
                .thenExecute(()->{
                    test.assertTrue(dev.hardrush.lobby.RevivalAltar.channeling(f.monster.player),"Standing on the gold pad starts the rite");
                    state.offAltar(f.monster.player);
                })
                .thenIdle(2)
                .thenExecute(()->{
                    test.assertFalse(dev.hardrush.lobby.RevivalAltar.channeling(f.monster.player),"Stepping off cancels the rite");
                    test.assertTrue(f.monster.participant().revivalEntitled()&&f.monster.participant().role()==ParticipantRole.MONSTER_LOBBY,"A cancelled rite consumes nothing");
                    state.altar(f.monster.player);
                })
                .thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.RUNNING&&f.monster.participant().role()==ParticipantRole.HUMAN_ACTIVE&&f.monster.participant().online()
                        && !dev.hardrush.player.PlayerProfiles.isLocked(f.monster.player)&&!f.session.mutationPending(),"Altar restores challenge and one empty life during cooldown"))
                .thenExecute(()->{
                    test.assertValueEqual(f.monster.participant().lifeSequence(),2,"Exactly one qualification was consumed");
                    var inv=f.monster.player.getInventory();
                    test.assertTrue(java.util.stream.IntStream.range(0,inv.getContainerSize()).allMatch(i->inv.getItem(i).isEmpty()||dev.hardrush.revival.FallenCompass.is(inv.getItem(i))||inv.getItem(i).is(net.minecraft.world.item.Items.PLAYER_HEAD)),"Control and return items removed from human inventory; only the 遗落之地 compass and the killed human's head remain");
                    var heads=java.util.stream.IntStream.range(0,inv.getContainerSize()).mapToObj(inv::getItem).filter(stack->stack.is(net.minecraft.world.item.Items.PLAYER_HEAD)).toList();
                    test.assertTrue(heads.size()==1&&heads.getFirst().getCount()==1&&!heads.getFirst().has(net.minecraft.core.component.DataComponents.CUSTOM_DATA)
                            &&heads.getFirst().has(net.minecraft.core.component.DataComponents.EQUIPPABLE),"The altar revival brings the one killed human's head along as a plain vanilla head: "+heads);
                    test.assertValueEqual((int)java.util.stream.IntStream.range(0,inv.getContainerSize()).filter(i->dev.hardrush.revival.FallenCompass.is(inv.getItem(i))).count(),1,"The altar revival after a human death lands with exactly one 遗落之地 compass");
                    // Moved here from the lobby runtime cycle, whose deaths are monster kills and so leave no compass now.
                    int compass=java.util.stream.IntStream.range(0,9).filter(i->dev.hardrush.revival.FallenCompass.is(inv.getItem(i))).findFirst().orElse(-1);
                    test.assertTrue(compass>=0,"The 遗落之地 compass lands in the hotbar");
                    var at=dev.hardrush.revival.FallenCompass.target(inv.getItem(compass)).orElseThrow();
                    test.assertValueEqual(inv.getItem(compass).get(DataComponents.LODESTONE_TRACKER),new net.minecraft.world.item.component.LodestoneTracker(Optional.of(at),false),
                            "A vanilla lodestone needle bound to no lodestone points anyone holding it at the spot");
                    inv.setSelectedSlot(compass);
                    var hint=dev.hardrush.lobby.HeldItemHints.of(f.monster.player).orElse("");
                    test.assertTrue(hint.contains(at.pos().getX()+" "+at.pos().getY()+" "+at.pos().getZ()),"Held, the compass names the coordinates: "+hint);
                    if(f.monster.player.level().dimension()==at.dimension()){
                        f.monster.move(net.minecraft.world.phys.Vec3.atBottomCenterOf(at.pos()).add(3,0,0));
                        dev.hardrush.revival.FallenCompass.tick(f.server,f.round());
                        test.assertTrue(dev.hardrush.revival.FallenCompass.is(inv.getItem(compass)),"Reaching the spot keeps the compass like any item");
                    }
                    // An ordinary item: thrown, it lies on the floor, and it can be picked up again.
                    var thrown=f.monster.player.drop(inv.removeItem(compass,1),true,net.minecraft.util.Prediction.PREDICTED);
                    test.assertTrue(thrown!=null&&!thrown.isRemoved()&&dev.hardrush.revival.FallenCompass.is(thrown.getItem()),"A thrown compass lands as a floor stack");
                    thrown.setNoPickUpDelay();thrown.playerTouch(f.monster.player);
                    test.assertTrue(thrown.isRemoved(),"The floor stack can be picked up");
                    test.assertTrue(java.util.stream.IntStream.range(0,inv.getContainerSize()).anyMatch(i->dev.hardrush.revival.FallenCompass.target(inv.getItem(i)).equals(Optional.of(at))),
                            "Picked up, it still points at the spot");
                    f.monster.move(f.anchor);
                })
                .thenWaitUntil(() -> f.await(f.target.current() != null && PlayerProfiles.verifiedLobbyBody(f.target.current())
                        && !RevivalAltar.arriving(f.server, f.monster.profile.id()), "Creeper hunter and revived quarry both ready"));
        LobbyRuntimeGameTest.preparePaidCreeper(seq, () -> f.session, f.target.profile.id(), f.monster.profile.id(), f::await);
        seq.thenExecute(() -> {
                    f.target.player = f.target.current();
                    HuntInputFixtures.role(f.target.player, "creeper");
                })
                .thenWaitUntil(() -> f.await(f.target.participant().monsterRole() == MonsterRole.CREEPER
                        && f.target.participant().wallet().creeperTicket().unlocked() && CampTransferFixtures.actionsReady(f.session), "Paid creeper booth saved"))
                .thenExecute(() -> f.clock.addAndGet(RoundEngine.deployCooldownNanos(f.round().rules())))
                .thenWaitUntil(() -> f.await(f.target.participant().monsterCooldownNanos() == 0
                        && CampTransferFixtures.actionsReady(f.session), "Creeper deployment cooldown elapsed"))
                .thenExecute(() -> HuntInputFixtures.hunt(f.target.client, f.monster.profile.id()))
                .thenWaitUntil(()->f.await(f.target.participant().role()==ParticipantRole.MONSTER_DEPLOYED&&MonsterRoles.isMonster(f.target.player)&&!f.session.mutationPending(),"Creeper deployed via model"))
                .thenExecute(()->{
                    test.assertValueEqual(f.target.participant().sortie().tier(), 3, "The creeper hunts the revived three-star life");
                    f.target.move(f.monster.player.position().add(1,0,0)); f.monster.player.setHealth(1); f.monster.player.setInvulnerableTime(0);
                    state.use(f.target.player,0);test.assertTrue(MonsterRoles.isIgniting(f.target.player),"Held igniter starts native creeper swelling");
                    state.use(f.target.player,7);test.assertFalse(LobbyRuntime.channeling(f.target.player),"Swelling creeper cannot channel return");
                    test.assertFalse(f.target.player.isUsingItem(),"Changing the held slot releases the igniter input");
                    state.use(f.target.player,0);
                    test.assertTrue(f.target.player.isUsingItem() && MonsterRoles.isIgniting(f.target.player),"Holding the igniter again sustains swelling until explosion");
                })
                .thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.RESCUE&&f.target.participant().revivalEntitled()
                        && f.target.participant().role()==ParticipantRole.MONSTER_LOBBY&&f.target.current().isAlive()&&!f.session.mutationPending(),"Explosion award and self return precede wipe adjudication"))
                .thenExecute(()->{
                    f.monster.player=f.monster.current();f.target.player=f.target.current();
                    state.assembly(visitor.player);
                })
                .thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.RUNNING&&visitor.participant()!=null&&visitor.participant().online()
                        &&!dev.hardrush.player.PlayerProfiles.isLocked(visitor.player)&&!f.session.mutationPending(),"Standing in the circle independently rescues challenge"))
                .thenExecute(()->state.altar(f.target.player))
                .thenWaitUntil(()->f.await(f.target.participant().role()==ParticipantRole.HUMAN_ACTIVE&&f.target.participant().online()
                        &&!dev.hardrush.player.PlayerProfiles.isLocked(f.target.player)&&!f.session.mutationPending(),"Second altar consumes entitlement once"))
                .thenWaitUntil(()->f.await(f.monster.current()!=null&&f.monster.current().isAlive()&&f.profiles.isReady(f.monster.profile.id(),f.round()),"Other dead human replacement verified"))
                .thenExecute(() -> {
                    f.monster.player = f.monster.current();
                    f.target.move(f.anchor);
                    f.clock.addAndGet(RoundEngine.deployCooldownNanos(f.round().rules()));
                })
                .thenWaitUntil(() -> f.await(f.monster.participant().monsterCooldownNanos() == 0
                        && !RevivalAltar.arriving(f.server, f.target.profile.id())
                        && CampTransferFixtures.actionsReady(f.session), "Post-blast deployment cooldown elapsed"))
                .thenExecute(() -> HuntInputFixtures.hunt(f.monster.client, f.target.profile.id()))
                .thenWaitUntil(()->f.await(f.monster.participant().role()==ParticipantRole.MONSTER_DEPLOYED&&MonsterRoles.isMonster(f.monster.player)&&!f.session.mutationPending(),"Monster ready for ceremony roster"))
                .thenExecute(()->state.prepareDragon(f.target.player,f.monster.player))
                .thenWaitUntil(()->f.await(state.dragon()!=null,"Low-health native first dragon fixture"))
                .thenExecute(()->state.finishDragon(f.target.player))
                .thenWaitUntil(()->f.await(CelebrationRuntime.arena(f.target.player)&&CelebrationRuntime.arena(f.monster.player)
                        &&CelebrationRuntime.arena(visitor.player)&&!f.session.mutationPending(),"Everyone gathered around the winner"))
                .thenExecute(()->{
                    state.oldRound=f.round().roundId();state.oldWorlds=f.service("WORLDS",RoundWorldBundle.class);
                    test.assertTrue(f.target.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA),"Winner ceremony elytra");
                    test.assertFalse(f.monster.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA),"Only the winner receives an elytra");
                    var end=(ServerLevel)f.target.player.level();
                    var blast=new net.minecraft.world.damagesource.DamageSource(end.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE).getOrThrow(net.minecraft.world.damagesource.DamageTypes.FIREWORKS));
                    float health=f.target.player.getHealth();
                    f.target.player.setInvulnerableTime(0);
                    test.assertFalse(f.target.player.hurtServer(end,blast,7),"The winner's own celebration rocket cannot hurt them");
                    test.assertValueEqual(f.target.player.getHealth(),health,"Celebration firework damage changes no health");
                    test.assertTrue(MonsterRoles.isMonster(f.monster.player),"Gathered monster keeps its form");
                    state.portal(f.monster.player);
                })
                .thenExecute(()->{
                    test.assertTrue(f.round().roundId().equals(state.oldRound)&&CelebrationRuntime.arena(f.monster.player),"A monster in the pool goes nowhere and ends nothing");
                    state.portal(f.target.player);
                })
                .thenWaitUntil(()->f.await(f.round().sequence()==2&&f.round().phase()==RoundPhase.WAITING&&f.profiles.isReady(visitor.profile.id(),f.round())&&!f.session.mutationPending(),"Everyone returned; safe release and one next round"))
                .thenExecute(()->{
                    test.assertValueEqual(state.oldWorlds.state(),RoundWorldBundle.State.CLOSED,"Old native worlds closed before next assembly");
                    test.assertFalse(LobbyWorld.open(f.server).inAssembly(visitor.player,false),"Next round lands outside assembly");
                    test.assertTrue(f.round().participants().values().stream().noneMatch(Participant::ready),"Next round requires a fresh spatial intention");
                    test.assertFalse(visitor.player.getInventory().contains(s->s.is(Items.ECHO_SHARD)||s.is(Items.ELYTRA)||s.is(Items.FIREWORK_ROCKET)),"No controls or ceremony gear cross rounds");
                    state.facility(visitor.player,LobbyFunction.HISTORY);
                })
                .thenWaitUntil(()->f.await(state.has(visitor.player,"第 1 轮"),"Library loads terminal round"))
                .thenExecute(()->state.click(visitor.player,"第 1 轮"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"参赛名单"),"History details loaded without UUID input"))
                .thenExecute(()->state.click(visitor.player,"参赛名单"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"LobbyMonster"),"Participants page from shared query service"))
                .thenExecute(()->state.click(visitor.player,"返回本轮详情"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取其他卷"),"Book selection ready"))
                .thenExecute(()->state.click(visitor.player,"领取其他卷"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"轮 · 共"),"Volume catalog loaded"))
                .thenExecute(()->state.click(visitor.player,"领取第 1 卷"))
                .thenWaitUntil(()->f.await(visitor.player.getInventory().contains(WrittenBookPort::isHistoryBook),"Actual written history book delivered"))
                .thenExecute(()->{
                    var item=java.util.stream.IntStream.range(0,36).mapToObj(i->visitor.player.getInventory().getItem(i)).filter(WrittenBookPort::isHistoryBook).findFirst().orElseThrow();
                    test.assertFalse(item.get(DataComponents.WRITTEN_BOOK_CONTENT).pages().stream().anyMatch(p->p.raw().getString().contains("/hardrush")),"Book instructions use the library entrance");
                    System.out.println("FULL_FLOW_PASS round="+state.oldRound+" next="+f.round().roundId()+"; real packet decisions, fixture terrain/clock/health only");
                }).thenExecute(state::seedHistory)
                .thenWaitUntil(()->f.await(state.io.isDone(),"Synthetic history pagination dataset committed"))
                .thenExecute(()->{state.io.join();state.facility(visitor.player,LobbyFunction.HISTORY);})
                .thenWaitUntil(()->f.await(state.has(visitor.player,"下一批轮次"),"More than twenty terminal rounds exposes history next page"))
                .thenExecute(()->state.click(visitor.player,"下一批轮次"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"上一批轮次"),"History second page is independently reachable"))
                .thenExecute(()->state.facility(visitor.player,LobbyFunction.HISTORY))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"第 121 轮"),"Synthetic newest terminal record available"))
                .thenExecute(()->state.click(visitor.player,"第 121 轮"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"参赛名单"),"Synthetic detail"))
                .thenExecute(()->state.click(visitor.player,"参赛名单"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"下一批名单"),"Forty-two participants have bounded pagination"))
                .thenExecute(()->state.click(visitor.player,"下一批名单"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"上一批名单"),"Native participant page two"))
                .thenExecute(()->state.click(visitor.player,"返回本轮详情"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取其他卷"),"Return to selected round"))
                .thenExecute(()->state.click(visitor.player,"领取其他卷"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取第 2 卷"),"Second volume is offered"))
                .thenExecute(()->{
                    for(int slot=0;slot<36;slot++)visitor.player.getInventory().setItem(slot,new ItemStack(Items.DIAMOND,64));
                    state.clearBookRate(visitor.profile.id());state.click(visitor.player,"领取第 2 卷");
                }).thenIdle(25)
                // The claim's answer closes the library, since a chest screen would cover the action bar.
                .thenWaitUntil(()->f.await(state.actionBar(visitor.client.packets(),"背包满了")&&!LobbyMenus.isMenu(visitor.player),"Full inventory explicitly retains claim opportunity"))
                .thenExecute(()->{
                    state.assertBookClaim(visitor.profile.id(),false);
                    test.assertTrue(java.util.stream.IntStream.range(0,36).allMatch(i->visitor.player.getInventory().getItem(i).is(Items.DIAMOND)&&visitor.player.getInventory().getItem(i).getCount()==64),"Full inventory never overwritten or dropped");
                    state.clearBookRate(visitor.profile.id());state.facility(visitor.player,LobbyFunction.HISTORY);
                })
                .thenWaitUntil(()->f.await(state.has(visitor.player,"第 121 轮"),"Library reopened with the inventory still full"))
                .thenExecute(()->state.click(visitor.player,"第 121 轮"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取其他卷"),"Selected round with the inventory still full"))
                .thenExecute(()->state.click(visitor.player,"领取其他卷"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取第 2 卷"),"Second volume offered with the inventory still full"))
                .thenExecute(()->{
                    // Reopen the library while the claim is in flight: the refusal must neither close it nor be lost behind it.
                    state.refusals=state.sounds(visitor.client.packets(),net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BASS.value());
                    state.click(visitor.player,"领取第 2 卷");state.facility(visitor.player,LobbyFunction.HISTORY);
                })
                .thenWaitUntil(()->f.await(state.sounds(visitor.client.packets(),net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BASS.value())>state.refusals,"Refusal behind the reopened library still sounds"))
                // The first refusal's line may still be lit from before; count from the answer that replaced it.
                .thenExecute(()->state.fullBars=state.actionBars(visitor.client.packets(),"背包满了"))
                .thenIdle(10)
                .thenExecute(()->{
                    test.assertTrue(LobbyMenus.isMenu(visitor.player),"Refusal leaves the library opened since the click alone");
                    test.assertTrue(state.actionBars(visitor.client.packets(),"背包满了")==state.fullBars,"Refusal waits while the library covers the action bar");
                    visitor.player.closeContainer();
                })
                .thenWaitUntil(()->f.await(state.actionBars(visitor.client.packets(),"背包满了")>state.fullBars,"Refusal shows once the library is closed"))
                .thenExecute(()->{
                    visitor.player.getInventory().setItem(35,ItemStack.EMPTY);state.clearBookRate(visitor.profile.id());
                    state.facility(visitor.player,LobbyFunction.HISTORY);
                })
                .thenWaitUntil(()->f.await(state.has(visitor.player,"第 121 轮"),"Library reopened after the refusal"))
                .thenExecute(()->state.click(visitor.player,"第 121 轮"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取其他卷"),"Selected round again"))
                .thenExecute(()->state.click(visitor.player,"领取其他卷"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"领取第 2 卷"),"Second volume offered again"))
                .thenExecute(()->{
                    // Reopen the library while the claim is still in flight: its answer must not close a menu opened since.
                    state.pageTurns=state.sounds(visitor.client.packets(),net.minecraft.sounds.SoundEvents.BOOK_PAGE_TURN);
                    state.click(visitor.player,"领取第 2 卷");state.facility(visitor.player,LobbyFunction.HISTORY);
                })
                .thenWaitUntil(()->f.await(WrittenBookPort.isHistoryBook(visitor.player.getInventory().getItem(35)),"Selected second volume succeeds on retry"))
                .thenWaitUntil(()->state.assertBookClaim(visitor.profile.id(),true))
                .thenWaitUntil(()->f.await(state.sounds(visitor.client.packets(),net.minecraft.sounds.SoundEvents.BOOK_PAGE_TURN)>state.pageTurns,"Claim answer landed"))
                .thenExecute(()->test.assertTrue(LobbyMenus.isMenu(visitor.player)&&state.has(visitor.player,"阅读背包里的战绩书"),
                        "Claim answer leaves the library opened since the click alone"))
                .thenExecute(()->state.click(visitor.player,"阅读背包里的战绩书"))
                .thenWaitUntil(()->f.await(visitor.client.packets().stream().anyMatch(ClientboundOpenBookPacket.class::isInstance),"Library reads a book from inventory slot 35 via native open-book packet"))
                .thenExecute(()->{
                    state.facility(visitor.player,LobbyFunction.HISTORY);
                }).thenWaitUntil(()->f.await(state.has(visitor.player,"普通模式排行榜"),"Mode leaderboards available"))
                .thenExecute(()->state.click(visitor.player,"普通模式排行榜"))
                .thenWaitUntil(()->f.await(state.has(visitor.player,"还没有通关成绩"),"Normal board excludes hardcore victory and synthetic aborted rounds"))
                .thenExecute(()->{
                    System.out.println("FULL_FLOW_LIBRARY_PASS 22 synthetic terminal rounds / 42 entrants; history and roster pages; volume2; full inventory; separate normal board");
                    f.monster.disconnect();f.target.disconnect();visitor.disconnect();state.clearClock();
                }).thenSucceed();
    }

    static final class State {
        final LobbyRuntimeGameTest.Fixture f; final GameTestHelper test;
        int attacks; long pageTurns, refusals, fullBars; boolean expectedFailure; java.util.concurrent.CompletableFuture<Void> io;
        EnderDragonFight fight; UUID oldRound; RoundWorldBundle oldWorlds;
        State(LobbyRuntimeGameTest.Fixture f,GameTestHelper test){this.f=f;this.test=test;}
        void clearClock(){try{var field=TenRoundGameTest.class.getDeclaredField("accelerated");field.setAccessible(true);field.set(null,null);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
        void clearBookRate(UUID player){
            try{var books=f.service("BOOKS",dev.hardrush.core.book.HistoryBookService.class);var field=books.getClass().getDeclaredField("manualTimes");field.setAccessible(true);((Map<?,?>)field.get(books)).remove(player);}
            catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
        }
        void revivalFault(){
            var db=f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.hardrush.storage.RoundStoragePaths.DATABASE);
            io=java.util.concurrent.CompletableFuture.runAsync(()->{
                try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+db);var sql=connection.createStatement()){
                    sql.execute("CREATE TRIGGER full_flow_revival_failure BEFORE INSERT ON store_events WHEN NEW.event_type='REVIVAL' BEGIN SELECT RAISE(ABORT,'controlled altar SQLite failure'); END");
                }catch(Exception error){throw new IllegalStateException(error);}
            });
        }
        void assertBookClaim(UUID player,boolean delivered){
            var db=f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.hardrush.storage.RoundStoragePaths.DATABASE);
            try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+db);var statement=connection.prepareStatement(
                    "SELECT delivery.volume,delivery.delivered FROM book_deliveries delivery JOIN history_rounds history USING(round_id) WHERE history.round_sequence=121 AND delivery.player_id=? AND delivery.volume=2")){
                statement.setString(1,player.toString());
                try(var rows=statement.executeQuery()){
                    test.assertTrue(rows.next(),"The selected volume has a durable pending ledger row");
                    test.assertValueEqual(rows.getInt(1),2,"Persisted pending key is the selected volume");
                    test.assertValueEqual(rows.getBoolean(2),delivered,"Actual SQLite pending/ACK matches the inventory outcome");
                }
            }catch(java.sql.SQLException error){throw new IllegalStateException(error);}
        }
        void seedHistory(){
            var db=f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.hardrush.storage.RoundStoragePaths.DATABASE);
            var rules=f.round().rules();
            io=java.util.concurrent.CompletableFuture.runAsync(()->{
                try(var store=new dev.hardrush.persistence.SqliteRoundStore(db, "gametest")){
                    for(int index=0;index<22;index++){
                        var id=UUID.randomUUID();var participants=new LinkedHashMap<UUID,Participant>();
                        for(int n=0;n<42;n++){var p=new Participant(UUID.randomUUID(),"PageFixture"+n,ParticipantRole.HUMAN_ACTIVE,false,false,0,0,1,false);participants.put(p.id(),p);}
                        var start=new RoundSnapshot(id,100+index,42,0,rules.withMode(index%2==0?dev.hardrush.core.config.GameMode.NORMAL:dev.hardrush.core.config.GameMode.HARDCORE),RoundPhase.RUNNING,PauseReason.NO_ONLINE_HUMANS,0,0,participants,false,false,null);
                        store.commit(new dev.hardrush.persistence.SnapshotWrite(id,-1,0,RoundSnapshotCodec.encode(start),UUID.randomUUID(),"ROUND_CREATED"));
                        var ended=new RoundSnapshot(id,start.sequence(),42,1,start.rules(),RoundPhase.SETTLING,PauseReason.SETTLED,0,0,participants,false,false,new RoundResult(RoundResult.Kind.ABORTED,null,"synthetic pagination fixture; not a played round"));
                        store.commit(new dev.hardrush.persistence.SnapshotWrite(id,0,1,RoundSnapshotCodec.encode(ended),UUID.randomUUID(),"FINISH"));
                    }
                }catch(Exception error){throw new IllegalStateException(error);}
            });
        }
        void assembly(ServerPlayer p){var l=LobbyWorld.open(f.server);move(p,l.holdingLevel(),LobbyPlanFixtures.inAssembly(f.server));}
        static void move(ServerPlayer p,ServerLevel level,Vec3 point){p.teleportTo(level,point.x,point.y,point.z,Set.of(),0,0,true);}
        void withdrawalShortcut() {
            var p = f.monster.player;
            var participant = f.monster.participant();
            var main = p.getMainHandItem().copy(); var offhand = p.getOffhandItem().copy();
            ParticipationExitGameTest.shortcut(p, true);
            test.assertTrue(LobbyMenus.isMenu(p), "Lobby and deployed monsters can open withdrawal confirmation through fixed inventory locks");
            p.connection.handleContainerClose(new ServerboundContainerClosePacket(p.containerMenu.containerId));
            ParticipationExitGameTest.sneak(p, false);
            test.assertTrue(ItemStack.matches(main, p.getMainHandItem()) && ItemStack.matches(offhand, p.getOffhandItem()), "Shortcut preserves monster loadout");
            test.assertTrue(f.monster.participant().equals(participant) && !f.session.mutationPending(), "Opening and closing never commits a monster exit");
        }
        void use(ServerPlayer p,int slot){p.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(slot));p.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND,1,0,0));}
        /** One vanilla right-click on a block with nothing in the off hand: main hand on the block, main-hand item, off hand on the block. */
        void clickBlock(ServerPlayer p,int slot,BlockPos pos){
            p.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(slot));
            var hit=new BlockHitResult(Vec3.atCenterOf(pos).add(0,.5,0),Direction.UP,pos,false);
            p.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,hit,1));
            p.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND,2,0,0));
            p.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.OFF_HAND,hit,3));
        }
        /** The same click aimed at a creature: one interaction per hand, with the main-hand item between them. */
        void clickEntity(ServerPlayer p,int slot,int entity){
            p.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(slot));
            HuntInputFixtures.click(p,entity,InteractionHand.MAIN_HAND);
            p.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND,4,0,0));
            HuntInputFixtures.click(p,entity,InteractionHand.OFF_HAND);
        }
        /** Stand on the altar's north-west gold cell; the rite itself runs on server ticks. */
        void altar(ServerPlayer p){var l=LobbyWorld.open(f.server);move(p,l.holdingLevel(),LobbyPlanFixtures.onAltar(f.server));}
        void offAltar(ServerPlayer p){var l=LobbyWorld.open(f.server);move(p,l.holdingLevel(),LobbyPlanFixtures.offAltar(f.server));}
        void facility(ServerPlayer p,LobbyFunction facility){var l=LobbyWorld.open(f.server);var pos=LobbyPlanFixtures.block(f.server,facility);move(p,l.holdingLevel(),LobbyPlanFixtures.before(pos));p.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,new BlockHitResult(Vec3.atCenterOf(pos),Direction.UP,pos,false),2));test.assertTrue(LobbyMenus.isMenu(p),"Physical facility opened "+facility);}
        long sounds(List<net.minecraft.network.protocol.Packet<?>> packets,net.minecraft.sounds.SoundEvent event){return packets.stream().filter(p->p instanceof ClientboundSoundPacket sound&&sound.getSound().value()==event).count();}
        long actionBars(List<net.minecraft.network.protocol.Packet<?>> packets,String text){return packets.stream().filter(p->p instanceof ClientboundSetActionBarTextPacket bar&&bar.text().getString().contains(text)).count();}
        boolean has(ServerPlayer p,String label){for(int n=0;n<45&&n<p.containerMenu.slots.size();n++)if(p.containerMenu.getSlot(n).getItem().getHoverName().getString().contains(label))return true;return false;}
        void click(ServerPlayer p,String label){java.util.concurrent.locks.LockSupport.parkNanos(ButtonMenu.BUTTON_COOLDOWN_NANOS+1_000_000);test.assertTrue(clickIfPresent(p,label),"Expected native menu action: "+label);}
        boolean clickIfPresent(ServerPlayer p,String label){for(short n=0;n<45&&n<p.containerMenu.slots.size();n++)if(p.containerMenu.getSlot(n).getItem().getHoverName().getString().contains(label)){var m=p.containerMenu;p.connection.handleContainerClick(new ServerboundContainerClickPacket(m.containerId,m.getStateId(),n,(byte)0,ContainerInput.PICKUP,new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),HashedStack.EMPTY));return true;}return false;}
        boolean actionBar(List<net.minecraft.network.protocol.Packet<?>> packets,String text){return packets.stream().filter(ClientboundSetActionBarTextPacket.class::isInstance).map(ClientboundSetActionBarTextPacket.class::cast).anyMatch(p->p.text().getString().contains(text));}
        void prepareDragon(ServerPlayer human,ServerPlayer monster){var worlds=f.service("WORLDS",RoundWorldBundle.class);var end=worlds.level(Level.END);move(human,end,new Vec3(.5,128,.5));move(monster,end,new Vec3(3.5,128,.5));fight=new EnderDragonFight(false,false,false,Optional.empty(),0,Optional.empty(),Optional.of(new BlockPos(0,64,0)),List.of(),List.of());fight.init(end,end.getSeed(),BlockPos.ZERO);fight.skipArenaLoadedCheck();end.setDragonFight(fight);end.getChunkSource().addTicketWithRadius(TicketType.PORTAL,new ChunkPos(0,0),3);}
        EnderDragon dragon(){var end=f.service("WORLDS",RoundWorldBundle.class).level(Level.END);return fight.dragonUUID()!=null&&end.getEntity(fight.dragonUUID()) instanceof EnderDragon d?d:null;}
        void finishDragon(ServerPlayer p){var d=dragon();d.snapTo(.5,68,.5,0,0);d.setNoAi(true);d.getPhaseManager().setPhase(EnderDragonPhase.SITTING_SCANNING);d.setHealth(.1f);move(p,(ServerLevel)d.level(),d.head.position().add(0,0,1));p.setItemSlot(EquipmentSlot.MAINHAND,new ItemStack(Items.DIAMOND_SWORD));p.connection.handleAttack(new ServerboundAttackPacket(d.head.getId()));}
        void portal(ServerPlayer p){var dest=((net.minecraft.world.level.block.EndPortalBlock)Blocks.END_PORTAL).getPortalDestination(p.level(),p,p.blockPosition());test.assertTrue(dest==null,"Native dragon portal never moves anyone during the celebration");}
    }
}
