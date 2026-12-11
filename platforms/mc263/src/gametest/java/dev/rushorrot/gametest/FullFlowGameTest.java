package dev.rushorrot.gametest;

import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.*;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.round.*;
import dev.rushorrot.world.*;
import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.record.DeskScreens;
import dev.rushorrot.celebration.*;
import dev.rushorrot.lobby.*;
import dev.rushorrot.monster.MonsterRoundRuntime;
import dev.rushorrot.player.PlayerProfiles;
import java.util.*;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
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
        // Issue #156: every moment the round tells, from the camp's wait to the dragon, in the order told.
        var moments=new ArrayList<RoundMoments.Moment>();
        TestTeardown.atEnd(test,RoundMoments.listen(moments::add));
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
                    f.level.clockManager().setTotalTicks(daylight, dev.rushorrot.core.combat.DuskPact.DUSK_TICKS + 5_000);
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
                .thenExecute(()->f.clock.addAndGet(TimeUnit.SECONDS.toNanos(46)))
                .thenExecute(()->HuntInputFixtures.hunt(f.monster.client,f.target.profile.id()))
                .thenWaitUntil(()->f.await(f.deployed(1),"Model right click safely deployed"))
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
                    test.assertFalse(f.service("PROFILES",dev.rushorrot.player.PlayerProfiles.class).manages(left),"A real-socket disconnect releases the profile entry");
                })
                .thenWaitUntil(()->f.await(!f.target.participant().online()&&!f.session.mutationPending(),"Only human offline commits"))
                .thenExecute(()->{
                    test.assertValueEqual(f.round().phase(),RoundPhase.RESCUE,"The last human leaving starts a rescue instead of idling forever");
                    test.assertTrue(f.round().awaitingReconnect(),"The rescue waits for the offline human to reconnect");
                    test.assertTrue(MonsterRoundRuntime.canAct(f.monster.player),"A monster out hunting still acts in the rescue: skills, pickups, a floor revival totem");
                    test.assertValueEqual(f.target.participant().role(),ParticipantRole.HUMAN_ACTIVE,"Offline human retains eligibility without a wipe");
                });
        f.target.login(seq);
        seq.thenWaitUntil(()->f.await(f.target.participant().online()&&!dev.rushorrot.player.PlayerProfiles.isLocked(f.target.player)&&!f.session.mutationPending(),"Human reconnect restores same life"))
                .thenExecute(()->test.assertValueEqual(f.round().phase(),RoundPhase.RUNNING,"The reconnect ends the rescue"))
                .thenExecute(()->{
                    f.monster.move(f.target.player.position().add(1,0,0)); f.target.player.removeAllEffects();f.target.player.setAbsorptionAmount(0);f.target.player.setHealth(1);f.target.player.setInvulnerableTime(0);
                    f.monster.player.connection.handleAttack(new ServerboundAttackPacket(f.target.player.getId()));
                })
                .thenWaitUntil(()->{
                    if(f.target.player.isAlive()){
                        f.monster.client.acknowledge();
                        f.monster.player.connection.handleAttack(new ServerboundAttackPacket(f.target.player.getId()));
                        if(++state.attacks>200)throw new IllegalStateException("Packet melee stalled: monster="+f.monster.player.position()+" target="+f.target.player.position()+" health="+f.target.player.getHealth()+" canAct="+MonsterRoundRuntime.canAct(f.monster.player)+" clientLoaded="+f.monster.player.connection.hasClientLoaded()+" legal="+MonsterRoles.legalTarget(f.monster.profile.id(),f.level,f.target.player)+" line="+f.monster.player.hasLineOfSight(f.target.player)+" nativeRange="+MonsterRoles.nativeModel(f.monster.player).isWithinMeleeAttackRange(f.target.player)+" targetInvul="+f.target.player.getAbilities().invulnerable+" targetLocked="+dev.rushorrot.player.PlayerProfiles.isLocked(f.target.player)+" lookup="+f.level.getEntity(f.target.player.getId())+" body="+MonsterRoles.status(f.monster.player));
                    }
                    f.await(f.round().phase()==RoundPhase.RESCUE&&f.monster.participant().revivalEntitled()&&!f.session.mutationPending(),"Death batch grants entitlement then starts rescue");})
                .thenExecute(()->{
                    test.assertValueEqual(f.session.view().orElseThrow().remainingPhaseMillis(),RoundEngine.rescueMillis(f.round().rules()),"Rescue starts at the full rescue time under controlled clock");
                    test.assertValueEqual(f.monster.participant().role(),dev.rushorrot.core.round.ParticipantRole.MONSTER_LOBBY,"The kill's revival sends the hunter straight back to the camp");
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
                    if(dev.rushorrot.core.round.MonsterCoins.enabled(f.round().rules())){
                        var plan=LobbyPlanFixtures.plan(f.server);
                        test.assertTrue(LobbyPlanFixtures.atLanding(plan,Landing.ALTAR,f.monster.player.position()),"A revival-earning kill summons the hunter exactly onto an altar landing: "+f.monster.player.position());
                    }
                    test.assertFalse(dev.rushorrot.lobby.RevivalAltar.channeling(f.monster.player),"Arriving at the steps starts no rite");
                    state.altar(f.monster.player);
                })
                .thenIdle(40)
                .thenExecute(()->{
                    test.assertTrue(dev.rushorrot.lobby.RevivalAltar.channeling(f.monster.player),"Standing on the gold pad starts the rite");
                    state.offAltar(f.monster.player);
                })
                .thenIdle(2)
                .thenExecute(()->{
                    test.assertFalse(dev.rushorrot.lobby.RevivalAltar.channeling(f.monster.player),"Stepping off cancels the rite");
                    test.assertTrue(f.monster.participant().revivalEntitled()&&f.monster.participant().role()==ParticipantRole.MONSTER_LOBBY,"A cancelled rite consumes nothing");
                    state.desk(f.monster.player,f.monster.client.packets());
                })
                .thenWaitUntil(()->f.await(state.showing(f.monster.client.packets(),"现任冠军"),"A monster waiting in the camp opens the record desk"))
                .thenExecute(()->{
                    state.press(f.monster.player,f.monster.client.packets(),"关闭");
                    state.altar(f.monster.player);
                })
                .thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.RUNNING&&f.monster.participant().role()==ParticipantRole.HUMAN_ACTIVE&&f.monster.participant().online()
                        && !dev.rushorrot.player.PlayerProfiles.isLocked(f.monster.player)&&!f.session.mutationPending(),"Altar restores challenge and one empty life during cooldown"))
                .thenExecute(()->{
                    test.assertValueEqual(f.monster.participant().lifeSequence(),2,"Exactly one qualification was consumed");
                    var inv=f.monster.player.getInventory();
                    test.assertTrue(java.util.stream.IntStream.range(0,inv.getContainerSize()).allMatch(i->inv.getItem(i).isEmpty()||dev.rushorrot.revival.WaypointCompass.is(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,inv.getItem(i))||inv.getItem(i).is(net.minecraft.world.item.Items.PLAYER_HEAD)),"Control and return items removed from human inventory; only the 遗落之地 compass and the killed human's head remain");
                    var heads=java.util.stream.IntStream.range(0,inv.getContainerSize()).mapToObj(inv::getItem).filter(stack->stack.is(net.minecraft.world.item.Items.PLAYER_HEAD)).toList();
                    test.assertTrue(heads.size()==1&&heads.getFirst().getCount()==1&&!heads.getFirst().has(net.minecraft.core.component.DataComponents.CUSTOM_DATA)
                            &&heads.getFirst().has(net.minecraft.core.component.DataComponents.EQUIPPABLE),"The altar revival brings the one killed human's head along as a plain vanilla head: "+heads);
                    test.assertValueEqual((int)java.util.stream.IntStream.range(0,inv.getContainerSize()).filter(i->dev.rushorrot.revival.WaypointCompass.is(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,inv.getItem(i))).count(),1,"The altar revival after a human death lands with exactly one 遗落之地 compass");
                    // Moved here from the lobby runtime cycle, whose deaths are monster kills and so leave no compass now.
                    int compass=java.util.stream.IntStream.range(0,9).filter(i->dev.rushorrot.revival.WaypointCompass.is(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,inv.getItem(i))).findFirst().orElse(-1);
                    test.assertTrue(compass>=0,"The 遗落之地 compass lands in the hotbar");
                    var at=dev.rushorrot.revival.WaypointCompass.target(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,inv.getItem(compass)).orElseThrow();
                    test.assertValueEqual(inv.getItem(compass).get(DataComponents.LODESTONE_TRACKER),new net.minecraft.world.item.component.LodestoneTracker(Optional.of(at),false),
                            "A vanilla lodestone needle bound to no lodestone points anyone holding it at the spot");
                    inv.setSelectedSlot(compass);
                    var hint=dev.rushorrot.lobby.HeldItemHints.of(f.monster.player).orElse("");
                    test.assertTrue(hint.contains(at.pos().getX()+" "+at.pos().getY()+" "+at.pos().getZ()),"Held, the compass names the coordinates: "+hint);
                    if(f.monster.player.level().dimension()==at.dimension()){
                        f.monster.move(net.minecraft.world.phys.Vec3.atBottomCenterOf(at.pos()).add(3,0,0));
                        test.assertTrue(dev.rushorrot.revival.WaypointCompass.is(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,inv.getItem(compass)),"Reaching the spot keeps the compass like any item");
                    }
                    // An ordinary item: thrown, it lies on the floor, and it can be picked up again.
                    var thrown=f.monster.player.drop(inv.removeItem(compass,1),true,net.minecraft.util.Prediction.PREDICTED);
                    test.assertTrue(thrown!=null&&!thrown.isRemoved()&&dev.rushorrot.revival.WaypointCompass.is(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,thrown.getItem()),"A thrown compass lands as a floor stack");
                    thrown.setNoPickUpDelay();thrown.playerTouch(f.monster.player);
                    test.assertTrue(thrown.isRemoved(),"The floor stack can be picked up");
                    test.assertTrue(java.util.stream.IntStream.range(0,inv.getContainerSize()).anyMatch(i->dev.rushorrot.revival.WaypointCompass.target(dev.rushorrot.revival.WaypointCompass.Kind.FALLEN,inv.getItem(i)).equals(Optional.of(at))),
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
                        &&!dev.rushorrot.player.PlayerProfiles.isLocked(visitor.player)&&!f.session.mutationPending(),"Standing in the circle independently rescues challenge"))
                .thenExecute(()->{
                    long shown=state.dialogs(visitor.client.packets());
                    state.forge(visitor.player,visitor.client.packets(),"front");
                    test.assertTrue(state.cleared(visitor.client.packets())&&state.dialogs(visitor.client.packets())==shown,"Out in the round world a desk click is cleared");
                })
                .thenExecute(()->state.altar(f.target.player))
                .thenWaitUntil(()->f.await(f.target.participant().role()==ParticipantRole.HUMAN_ACTIVE&&f.target.participant().online()
                        &&!dev.rushorrot.player.PlayerProfiles.isLocked(f.target.player)&&!f.session.mutationPending(),"Second altar consumes entitlement once"))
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
                .thenExecute(()->assertMoments(test,moments,f.monster.profile.id(),f.target.profile.id()))
                .thenExecute(()->{
                    state.oldRound=f.round().roundId();state.oldMillis=f.round().challengeMillis();state.oldWorlds=f.service("WORLDS",RoundWorldBundle.class);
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
                    test.assertFalse(LobbyWorld.open(f.server).presence(visitor.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, false).isPresent(),"Next round lands outside assembly");
                    test.assertTrue(f.round().participants().values().stream().noneMatch(Participant::ready),"Next round requires a fresh spatial intention");
                    test.assertFalse(visitor.player.getInventory().contains(s->s.is(Items.ECHO_SHARD)||s.is(Items.ELYTRA)||s.is(Items.FIREWORK_ROCKET)),"No controls or ceremony gear cross rounds");
                })
                // The default camp's podium reads the champion from the settled round itself, not from a stand-in.
                .thenWaitUntil(()->f.await(state.crowned(visitor,f.target.profile.id()),"The podium shows the first round's winner"))
                // From afar the plaque reads only the name; in front of the podium the record shows under it.
                .thenExecute(()->state.approachChampion(visitor,f.target))
                .thenWaitUntil(()->f.await(state.recordShown(visitor,f.target),"Close by, the plaque shows the winning round and time"))
                .thenExecute(()->state.clickChampion(visitor,f.target))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"第 1 轮成绩")&&state.showing(visitor.client.packets(),"LobbyTarget"),
                        "Right-clicking the champion opens that round's real score card"))
                .thenExecute(()->state.desk(visitor.player,visitor.client.packets()))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"第 1 轮夺冠")&&state.showing(visitor.client.packets(),"LobbyTarget"),
                        "Record desk opens as a dialog headed by the first round's champion"))
                .thenExecute(()->{
                    test.assertFalse(ButtonMenu.isMenu(visitor.player),"The desk is a dialog, never a chest");
                    test.assertTrue(state.showing(visitor.client.packets(),"纪录保持者"),"The champion's clear heads the board");
                    state.press(visitor.player,visitor.client.packets(),"历届轮次");
                })
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"第 1 轮 · 成功"),"Round list loads the terminal round"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"第 1 轮"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"第 1 轮成绩"),"Score card without UUID input"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"全员名单"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"LobbyMonster"),"Roster page from the shared query service"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"返回成绩卡"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"领取这一轮的战报"),"Back on the card"))
                .thenExecute(()->{state.clearBookRate(visitor.profile.id());state.press(visitor.player,visitor.client.packets(),"领取这一轮的战报");})
                .thenWaitUntil(()->f.await(visitor.player.getInventory().contains(WrittenBookPort::isHistoryBook)&&state.cleared(visitor.client.packets()),
                        "The card's button delivers an actual written history book and closes the desk"))
                .thenExecute(()->{
                    var item=java.util.stream.IntStream.range(0,36).mapToObj(i->visitor.player.getInventory().getItem(i)).filter(WrittenBookPort::isHistoryBook).findFirst().orElseThrow();
                    test.assertFalse(item.get(DataComponents.WRITTEN_BOOK_CONTENT).pages().stream().anyMatch(p->p.raw().getString().contains("/ror")),"Book instructions use the record desk");
                    test.assertTrue(item.get(DataComponents.WRITTEN_BOOK_CONTENT).pages().size()<=4,"A round report has at most four pages");
                    System.out.println("FULL_FLOW_PASS round="+state.oldRound+" next="+f.round().roundId()+"; real packet decisions, fixture terrain/clock/health only");
                }).thenExecute(state::seedHistory)
                .thenWaitUntil(()->f.await(state.io.isDone(),"Synthetic history pagination dataset committed"))
                .thenExecute(()->{state.io.join();state.desk(visitor.player,visitor.client.packets());})
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"历届轮次"),"Desk reopened"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"历届轮次"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"第 121 轮 · 中止")&&state.showing(visitor.client.packets(),"下一页"),
                        "More terminal rounds than a page exposes the next page, newest first"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"下一页"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"历届轮次 · 第 2 页")&&state.showing(visitor.client.packets(),"上一页"),
                        "History second page is independently reachable"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"上一页"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"第 121 轮 · 中止"),"Back to the first page"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"第 121 轮"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"参赛 42 人"),"Synthetic card"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"全员名单"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"PageFixture")&&state.showing(visitor.client.packets(),"下一页"),
                        "Forty-two participants have bounded pagination"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"下一页"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"全员名单 · 第 2 页")&&state.showing(visitor.client.packets(),"上一页"),"Roster page two"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"返回成绩卡"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"参赛 42 人"),"Return to the selected round"))
                .thenExecute(()->{
                    for(int slot=0;slot<36;slot++)visitor.player.getInventory().setItem(slot,new ItemStack(Items.DIAMOND,64));
                    state.clearBookRate(visitor.profile.id());state.press(visitor.player,visitor.client.packets(),"领取这一轮的战报");
                })
                // A refusal reopens the card with the reason on top, so it is read where the click was made.
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"背包满了")&&state.showing(visitor.client.packets(),"参赛 42 人"),
                        "Full inventory is explained on the card and retains the claim opportunity"))
                .thenExecute(()->{
                    state.assertNoBookClaim(visitor.profile.id());
                    test.assertTrue(java.util.stream.IntStream.range(0,36).allMatch(i->visitor.player.getInventory().getItem(i).is(Items.DIAMOND)&&visitor.player.getInventory().getItem(i).getCount()==64),"Full inventory never overwritten or dropped");
                    visitor.player.getInventory().setItem(35,ItemStack.EMPTY);state.clearBookRate(visitor.profile.id());
                    state.pageTurns=state.sounds(visitor.client.packets(),net.minecraft.sounds.SoundEvents.BOOK_PAGE_TURN);
                    state.bookPath=DeskScreens.path(DeskScreens.showing(visitor.client.packets()).orElseThrow(),"领取这一轮的战报");
                    state.press(visitor.player,visitor.client.packets(),"领取这一轮的战报");
                })
                .thenWaitUntil(()->f.await(WrittenBookPort.isHistoryBook(visitor.player.getInventory().getItem(35)),"The claim succeeds once a slot is free"))
                .thenWaitUntil(()->f.await(state.sounds(visitor.client.packets(),net.minecraft.sounds.SoundEvents.BOOK_PAGE_TURN)>state.pageTurns
                        &&state.cleared(visitor.client.packets())&&state.actionBar(visitor.client.packets(),"这一轮的 战报 放进了你的背包"),"Claim answer closes the desk and says where the book went"))
                .thenExecute(()->{
                    test.assertFalse(WrittenBookPort.isAutomaticReport(visitor.player.getInventory().getItem(35)),"A desk copy is never an automatic report");
                    state.assertNoBookClaim(visitor.profile.id());
                })
                // Straight away again, without clearing the claim rate: refused, and the reason reads as on the action bar.
                .thenExecute(()->state.forge(visitor.player,visitor.client.packets(),state.bookPath))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"领得太快了"),"A claim too soon reopens the card with the reason"))
                .thenExecute(()->test.assertFalse(DeskScreens.page(visitor.client.packets()).contains("**"),"No markup shows on the card: "+DeskScreens.page(visitor.client.packets())))
                .thenExecute(()->state.forge(visitor.player,visitor.client.packets(),"card/"+f.round().roundId()+"/1"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"这一轮还没有结束"),"The round in progress has no card"))
                .thenExecute(()->state.forge(visitor.player,visitor.client.packets(),"roster/"+f.round().roundId()+"/1/1"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"这一轮还没有结束"),"Nor a roster"))
                .thenExecute(()->{
                    state.clearBookRate(visitor.profile.id());
                    state.books=java.util.stream.IntStream.range(0,36).filter(i->WrittenBookPort.isHistoryBook(visitor.player.getInventory().getItem(i))).count();
                    state.forge(visitor.player,visitor.client.packets(),"book/"+f.round().roundId()+"/1");
                })
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"这一轮还没有结束")&&state.actionBar(visitor.client.packets(),"这一轮还没有战绩"),"Nor a book"))
                .thenExecute(()->{
                    test.assertValueEqual(java.util.stream.IntStream.range(0,36).filter(i->WrittenBookPort.isHistoryBook(visitor.player.getInventory().getItem(i))).count(),state.books,"No book for a round in progress");
                    // Forged paths are answered with a clear at once and never reach a query.
                    for(var forged:List.of("card/not-a-uuid/1","board/0","board/-1","board/99999999999","rounds/10001","card/"+state.oldRound,
                            "roster/"+state.oldRound+"/1","book/"+state.oldRound+"/1/1","book/"+state.oldRound+"/0","book/"+state.oldRound,"volumes/"+state.oldRound+"/1/1",
                            "career/","front/extra","unknown","")){
                        long shown=state.dialogs(visitor.client.packets());
                        state.forge(visitor.player,visitor.client.packets(),forged);
                        test.assertTrue(state.cleared(visitor.client.packets())&&state.dialogs(visitor.client.packets())==shown,"Forged desk path is cleared: '"+forged+"'");
                    }
                    state.shown=state.dialogs(visitor.client.packets());
                    state.targetSeen=DeskScreens.answers(f.target.client.packets());
                    // One player clicking as fast as a client can send holds one query; another player is served as usual.
                    for(int i=0;i<6;i++)state.forge(visitor.player,visitor.client.packets(),"front");
                    DeskScreens.send(f.target.current(),"front");
                })
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"现任冠军")&&DeskScreens.answers(f.target.client.packets())>state.targetSeen
                        &&DeskScreens.page(f.target.client.packets()).contains("现任冠军"),"A burst is answered once; the other player still gets the first screen"))
                .thenIdle(5)
                .thenExecute(()->test.assertValueEqual(state.dialogs(visitor.client.packets()),state.shown+1,"Six clicks at once, one query and one page"))
                .thenExecute(()->state.desk(visitor.player,visitor.client.packets()))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"完整榜单"),"Desk reopened for the board"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"完整榜单"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"最快通关榜 · 第 1 页"),"Full board loaded"))
                .thenExecute(()->{
                    test.assertTrue(state.showing(visitor.client.packets(),"1.  LobbyTarget")&&!state.showing(visitor.client.packets(),"PageFixture")
                            &&!state.showing(visitor.client.packets(),"下一页"),"One board: the hardcore clear alone, aborted rounds never ranked");
                    state.press(visitor.player,visitor.client.packets(),"返回首屏");
                })
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"我的生涯"),"Back on the first screen"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"我的生涯"))
                .thenWaitUntil(()->f.await(state.showing(visitor.client.packets(),"LibraryVisitor"),"My career opens on the viewer"))
                .thenExecute(()->state.press(visitor.player,visitor.client.packets(),"关闭"))
                .thenWaitUntil(()->f.await(state.cleared(visitor.client.packets()),"Closing is answered with a clear"))
                .thenExecute(()->{
                    // A query in flight when its player disconnects is never answered.
                    long before=DeskScreens.answers(f.target.client.packets());
                    DeskScreens.send(f.target.current(),"front");
                    test.assertTrue(deskRequests().containsKey(f.target.profile.id())&&DeskScreens.answers(f.target.client.packets())==before,
                            "The click is a query in flight: "+DeskScreens.page(f.target.client.packets()));
                    f.target.disconnect();
                    state.targetSeen=DeskScreens.answers(f.target.client.packets());
                    // One in flight when its player no longer qualifies (here: no longer alive) is answered with a clear.
                    state.forge(visitor.player,visitor.client.packets(),"front");
                    visitor.player.setHealth(0);
                })
                .thenWaitUntil(()->f.await(state.cleared(visitor.client.packets()),"No longer at the desk while loading: the page goes"))
                .thenExecute(()->{
                    long shown=state.dialogs(visitor.client.packets());
                    state.forge(visitor.player,visitor.client.packets(),"board/1");
                    test.assertTrue(state.cleared(visitor.client.packets())&&state.dialogs(visitor.client.packets())==shown,"A click while not qualifying is cleared");
                    visitor.player.setHealth(visitor.player.getMaxHealth());
                })
                .thenIdle(5)
                .thenExecute(()->{
                    test.assertTrue(DeskScreens.answers(f.target.client.packets())==state.targetSeen,"Nothing is sent after the disconnect");
                    test.assertTrue(deskRequests().isEmpty(),"No desk request left behind");
                    System.out.println("FULL_FLOW_LIBRARY_PASS 22 synthetic terminal rounds / 42 entrants; record desk dialogs: rounds and roster pages, card, report copy, full inventory, refusals, forged paths, burst, one board, career, leave and disconnect");
                    f.monster.disconnect();visitor.disconnect();state.clearClock();
                }).thenSucceed();
    }

    /**
     * The round told each of its moments once, in order (issue #156): its start; the monster peer's death, sortie as a
     * zombie, kill of the target and revival; the target's death, sortie as a creeper whose blast felled the revived
     * monster peer, and revival; the monster peer's second sortie; the target's dragon and the round's end. Neither the
     * target's reconnect nor the visitor's mid-round entry tells anything.
     */
    static void assertMoments(GameTestHelper test,List<RoundMoments.Moment> moments,UUID monster,UUID target){
        test.assertTrue(!moments.isEmpty()&&moments.getFirst() instanceof RoundMoments.RoundStarted,"The round's first moment is its start: "+moments);
        test.assertValueEqual(moments.stream().filter(m->m instanceof RoundMoments.RoundStarted).count(),1L,"The start is told once: "+moments);
        test.assertTrue(moments.getLast() instanceof RoundMoments.RoundEnded ended&&ended.result().kind()==RoundResult.Kind.COMPLETED,"The round's last moment is its completion: "+moments);
        test.assertValueEqual(moments.stream().filter(m->m instanceof RoundMoments.RoundEnded).count(),1L,"The end is told once: "+moments);
        var slain=moments.stream().filter(m->m instanceof RoundMoments.DragonSlain).map(m->(RoundMoments.DragonSlain)m).toList();
        test.assertTrue(slain.size()==1&&slain.getFirst().slayer().map(RoundMoments.Actor::id).equals(Optional.of(target))
                &&slain.getFirst().spot().isPresent(),"The target's dragon is told once, where the winner stood: "+slain);
        test.assertValueEqual(ids(moments,RoundMoments.HumanFell.class),List.of(monster,target,monster),"Each human death that made a monster is told once, in order");
        test.assertValueEqual(ids(moments,RoundMoments.Revived.class),List.of(monster,target),"Each altar revival is told once, in order");
        test.assertValueEqual(ids(moments,RoundMoments.MonsterDeployed.class),List.of(monster,target,monster),"Each sortie is told once, as its body lands");
        var sorties=moments.stream().filter(m->m instanceof RoundMoments.MonsterDeployed).map(m->(RoundMoments.MonsterDeployed)m).toList();
        test.assertTrue(sorties.get(0).form().zombie()&&sorties.get(1).form()==dev.rushorrot.monster.MonsterForm.CREEPER&&sorties.get(2).form().zombie(),
                "Each sortie lands in the form of the role chosen in the camp: "+sorties);
        test.assertTrue(sorties.stream().allMatch(m->m.spot().isPresent()),"A sortie is told where it landed");
        var kills=moments.stream().filter(m->m instanceof RoundMoments.MonsterKill).map(m->(RoundMoments.MonsterKill)m).toList();
        test.assertTrue(!kills.isEmpty()&&kills.getFirst().victim().id().equals(target)&&kills.getFirst().killer().id().equals(monster)
                &&!kills.getFirst().deathMessage().getString().isBlank(),"The zombie's kill of the target is told with its death message: "+kills);
        // The blast's credit may or may not name the creeper, which died in it; either way no kill is told twice.
        test.assertTrue(kills.size()==1||kills.size()==2&&kills.get(1).victim().id().equals(monster)&&kills.get(1).killer().id().equals(target),
                "No other monster kill is told, and none twice: "+kills);
        System.out.println("FULL_FLOW_MOMENTS_PASS "+moments.size()+" round moments, each told once");
    }

    private static List<UUID> ids(List<RoundMoments.Moment> moments,Class<? extends RoundMoments.Moment> kind){
        return moments.stream().filter(kind::isInstance).map(m->m.transformed().orElseThrow().id()).toList();
    }

    /** The record desk's requests still in flight, by player. */
    static Map<?,?> deskRequests(){
        try{var field=dev.rushorrot.record.RecordDesk.class.getDeclaredField("IN_FLIGHT");field.setAccessible(true);return (Map<?,?>)field.get(null);}
        catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }

    static final class State {
        final LobbyRuntimeGameTest.Fixture f; final GameTestHelper test;
        int attacks; long pageTurns, books, shown, targetSeen; String bookPath; boolean expectedFailure; java.util.concurrent.CompletableFuture<Void> io;
        EnderDragonFight fight; UUID oldRound; long oldMillis; RoundWorldBundle oldWorlds;
        State(LobbyRuntimeGameTest.Fixture f,GameTestHelper test){this.f=f;this.test=test;}
        /** The default camp's one podium point. */
        dev.rushorrot.core.lobby.plan.Point podium(){
            var points=LobbyWorld.open(f.server).plan().points(LobbyFunction.PODIUM);
            test.assertValueEqual(points.size(),1,"The default camp has one podium");
            return points.getFirst();
        }
        /** The peer is shown {@code champion}'s model on the podium. */
        boolean crowned(LobbyRuntimeGameTest.Fixture.Peer peer,UUID champion){
            return PodiumPackets.models(peer.player,peer.client).stream().anyMatch(m->PodiumPackets.profile(peer.client,m.getId()).equals(Optional.of(champion)));
        }
        /** The peer steps in front of the podium, where its plaque shows the record under the name. */
        void approachChampion(LobbyRuntimeGameTest.Fixture.Peer peer,LobbyRuntimeGameTest.Fixture.Peer winner){
            move(peer.player,LobbyWorld.open(f.server).holdingLevel(),LobbyWorld.position(podium()).add(0,-1,-2));
            peer.client.acknowledge();
        }
        boolean recordShown(LobbyRuntimeGameTest.Fixture.Peer peer,LobbyRuntimeGameTest.Fixture.Peer winner){
            return PodiumPackets.texts(peer.player,peer.client,winner.profile.id()).size()==2;
        }
        /**
         * The winner stands on the podium as they won: their skin, their name over "第 1 轮 · time", the sword of the
         * winning blow in hand. The peer, in front of it, right-clicks it like a vanilla client.
         */
        void clickChampion(LobbyRuntimeGameTest.Fixture.Peer peer,LobbyRuntimeGameTest.Fixture.Peer winner){
            var at=LobbyWorld.position(podium());
            var models=PodiumPackets.models(peer.player,peer.client);
            test.assertValueEqual(models.size(),1,"One model on the one podium");
            var model=models.getFirst();
            test.assertTrue(new Vec3(model.getX(),model.getY(),model.getZ()).distanceToSqr(at)<1e-6,"The model stands on the podium point");
            test.assertValueEqual(PodiumPackets.profile(peer.client,model.getId()),Optional.of(winner.profile.id()),"Wearing the winner's skin");
            var texts=PodiumPackets.texts(peer.player,peer.client,winner.profile.id());
            var subtitle="第 1 轮 · "+dev.rushorrot.core.record.RecordText.clock(oldMillis);
            test.assertTrue(texts.equals(List.of(winner.profile.name(),subtitle)),
                    "The winner's name over the round and its time ("+subtitle+"): "+texts);
            test.assertTrue(PodiumPackets.worn(peer.client,model.getId()).stream().anyMatch(p->p.getFirst()==EquipmentSlot.MAINHAND&&p.getSecond().is(Items.DIAMOND_SWORD)),
                    "The sword of the winning blow in hand");
            lastDialog=DeskScreens.answers(peer.client.packets());
            peer.player.connection.handleInteract(new ServerboundInteractPacket(model.getId(),InteractionHand.MAIN_HAND,new Vec3(0,1,0),false));
            test.assertValueEqual(LobbyInteractions.get(f.server).orElseThrow().lastResult(peer.player).orElseThrow(),LobbyInteractions.Result.ACCEPTED,"The podium takes the right click");
        }
        void clearClock(){try{var field=TenRoundGameTest.class.getDeclaredField("accelerated");field.setAccessible(true);field.set(null,null);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
        void clearBookRate(UUID player){
            try{var books=f.service("BOOKS",dev.rushorrot.core.book.HistoryBookService.class);var field=books.getClass().getDeclaredField("manualTimes");field.setAccessible(true);((Map<?,?>)field.get(books)).remove(player);}
            catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
        }
        void revivalFault(){
            // The faulted round itself is inspected below: keep it, as an owner who turned the automatic void off would.
            System.setProperty(dev.rushorrot.RushOrRotProperties.RECOVERY_AUTO_VOID,"false");
            var db=f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE);
            io=java.util.concurrent.CompletableFuture.runAsync(()->{
                try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+db);var sql=connection.createStatement()){
                    sql.execute("CREATE TRIGGER full_flow_revival_failure BEFORE INSERT ON store_events WHEN NEW.event_type='REVIVAL' BEGIN SELECT RAISE(ABORT,'controlled altar SQLite failure'); END");
                }catch(Exception error){throw new IllegalStateException(error);}
            });
        }
        /** The automatic ledger never records a desk copy, refused or delivered. */
        void assertNoBookClaim(UUID player){
            var db=f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE);
            try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+db);var statement=connection.prepareStatement(
                    "SELECT COUNT(*) FROM book_deliveries delivery JOIN history_rounds history USING(round_id) WHERE history.round_sequence=121 AND delivery.player_id=?")){
                statement.setString(1,player.toString());
                try(var rows=statement.executeQuery()){
                    rows.next();
                    test.assertValueEqual(rows.getInt(1),0,"A desk copy leaves the automatic ledger alone");
                }
            }catch(java.sql.SQLException error){throw new IllegalStateException(error);}
        }
        void seedHistory(){
            var db=f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE);
            var rules=f.round().rules();
            io=java.util.concurrent.CompletableFuture.runAsync(()->{
                try(var store=new dev.rushorrot.persistence.SqliteRoundStore(db, "gametest")){
                    for(int index=0;index<22;index++){
                        var id=UUID.randomUUID();var participants=new LinkedHashMap<UUID,Participant>();
                        for(int n=0;n<42;n++){var p=new Participant(UUID.randomUUID(),"PageFixture"+n,ParticipantRole.HUMAN_ACTIVE,false,false,0,0,1,false);participants.put(p.id(),p);}
                        var start=new RoundSnapshot(id,100+index,42,0,rules.withMode(index%2==0?dev.rushorrot.core.config.GameMode.NORMAL:dev.rushorrot.core.config.GameMode.HARDCORE),RoundPhase.RUNNING,PauseReason.NO_ONLINE_HUMANS,0,0,participants,false,false,null);
                        store.commit(new dev.rushorrot.persistence.SnapshotWrite(id,-1,0,RoundSnapshotCodec.encode(start),UUID.randomUUID(),"ROUND_CREATED"));
                        var ended=new RoundSnapshot(id,start.sequence(),42,1,start.rules(),RoundPhase.SETTLING,PauseReason.SETTLED,0,0,participants,false,false,new RoundResult(RoundResult.Kind.ABORTED,null,"synthetic pagination fixture; not a played round"));
                        store.commit(new dev.rushorrot.persistence.SnapshotWrite(id,0,1,RoundSnapshotCodec.encode(ended),UUID.randomUUID(),"FINISH"));
                    }
                }catch(Exception error){throw new IllegalStateException(error);}
            });
        }
        void assembly(ServerPlayer p){var l=LobbyWorld.open(f.server);move(p,l.holdingLevel(),LobbyPlanFixtures.inAssembly(f.server));}
        static void move(ServerPlayer p,ServerLevel level,Vec3 point){p.teleportTo(level,point.x,point.y,point.z,Set.of(),0,0,true);}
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
        /** Dialog packets received when the last click was made: {@link #showing} waits for a newer one. */
        long lastDialog;
        /** Right-click the record desk (the history facility) like a vanilla client; its answer arrives as a dialog. */
        void desk(ServerPlayer p,List<net.minecraft.network.protocol.Packet<?>> packets){
            lastDialog=DeskScreens.answers(packets);
            var l=LobbyWorld.open(f.server);var pos=LobbyPlanFixtures.block(f.server,LobbyFunction.HISTORY);move(p,l.holdingLevel(),LobbyPlanFixtures.before(pos));
            p.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,new BlockHitResult(Vec3.atCenterOf(pos),Direction.UP,pos,false),2));
        }
        /** A desk answer newer than the last click is on screen and reads {@code text}. */
        boolean showing(List<net.minecraft.network.protocol.Packet<?>> packets,String text){return DeskScreens.answers(packets)>lastDialog&&DeskScreens.page(packets).contains(text);}
        /** A desk answer newer than the last click closed the dialog. */
        boolean cleared(List<net.minecraft.network.protocol.Packet<?>> packets){return DeskScreens.answers(packets)>lastDialog&&DeskScreens.latest(packets) instanceof net.minecraft.network.protocol.common.ClientboundClearDialogPacket;}
        /** Click the on-screen dialog's button as a vanilla client sends it. */
        void press(ServerPlayer p,List<net.minecraft.network.protocol.Packet<?>> packets,String label){lastDialog=DeskScreens.answers(packets);DeskScreens.press(p,packets,label);}
        /** Send any desk path, as a modified client could. */
        void forge(ServerPlayer p,List<net.minecraft.network.protocol.Packet<?>> packets,String path){lastDialog=DeskScreens.answers(packets);DeskScreens.send(p,path);}
        long dialogs(List<net.minecraft.network.protocol.Packet<?>> packets){return packets.stream().filter(net.minecraft.network.protocol.common.ClientboundShowDialogPacket.class::isInstance).count();}
        long sounds(List<net.minecraft.network.protocol.Packet<?>> packets,net.minecraft.sounds.SoundEvent event){return packets.stream().filter(p->p instanceof ClientboundSoundPacket sound&&sound.getSound().value()==event).count();}
        boolean actionBar(List<net.minecraft.network.protocol.Packet<?>> packets,String text){return packets.stream().filter(ClientboundSetActionBarTextPacket.class::isInstance).map(ClientboundSetActionBarTextPacket.class::cast).anyMatch(p->p.text().getString().contains(text));}
        void prepareDragon(ServerPlayer human,ServerPlayer monster){var worlds=f.service("WORLDS",RoundWorldBundle.class);var end=worlds.level(Level.END);move(human,end,new Vec3(.5,128,.5));move(monster,end,new Vec3(3.5,128,.5));fight=new EnderDragonFight(false,false,false,Optional.empty(),0,Optional.empty(),Optional.of(new BlockPos(0,64,0)),List.of(),List.of());fight.init(end,end.getSeed(),BlockPos.ZERO);fight.skipArenaLoadedCheck();end.setDragonFight(fight);end.getChunkSource().addTicketWithRadius(TicketType.PORTAL,new ChunkPos(0,0),3);}
        EnderDragon dragon(){var end=f.service("WORLDS",RoundWorldBundle.class).level(Level.END);return fight.dragonUUID()!=null&&end.getEntity(fight.dragonUUID()) instanceof EnderDragon d?d:null;}
        void finishDragon(ServerPlayer p){var d=dragon();d.snapTo(.5,68,.5,0,0);d.setNoAi(true);d.getPhaseManager().setPhase(EnderDragonPhase.SITTING_SCANNING);d.setHealth(.1f);move(p,(ServerLevel)d.level(),d.head.position().add(0,0,1));p.setItemSlot(EquipmentSlot.MAINHAND,new ItemStack(Items.DIAMOND_SWORD));p.connection.handleAttack(new ServerboundAttackPacket(d.head.getId()));}
        void portal(ServerPlayer p){var dest=((net.minecraft.world.level.block.EndPortalBlock)Blocks.END_PORTAL).getPortalDestination(p.level(),p,p.blockPosition());test.assertTrue(dest==null,"Native dragon portal never moves anyone during the celebration");}
    }
}
