package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.*;
import dev.rushorrot.lobby.*;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.*;
import dev.rushorrot.celebration.CelebrationRuntime;
import dev.rushorrot.record.DeskScreens;
import dev.rushorrot.lobby.ButtonMenu;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;

/** Twenty native embedded connections; protocol/state checks, never graphical/performance acceptance. */
public final class StabilizationGameTest {
    @GameTest(maxTicks=120000)
    public void twentyConnectionsReleaseViewsAndCompleteThreeSpatialRounds(GameTestHelper test) {
        if(!Boolean.getBoolean(TestProperties.STABILIZATION)){test.succeed();return;}
        var f=new LobbyRuntimeGameTest.Fixture(test);
        var scene=new FullFlowGameTest.State(f,test);
        var peers=new ArrayList<LobbyRuntimeGameTest.Fixture.Peer>();
        peers.add(f.monster);peers.add(f.target);
        for(int i=2;i<20;i++)peers.add(f.new Peer("Stabilize"+i));
        var state=new State(f,scene,peers,test);
        test.onEachTick(()->{
            if(f.clock!=null)f.clock.accumulateAndGet(System.nanoTime(),Math::max);
            test.assertFalse(RoundRuntime.sessionState(f.server).filter(s->s==RoundSession.State.FAILED).isPresent(),"Stabilization failed: "+RoundRuntime.status(f.server));
        });
        var seq=test.startSequence().thenWaitUntil(()->f.await(RoundRuntime.sessionState(f.server).filter(s->s==RoundSession.State.OPEN).isPresent(),"Stabilization bootstrap"))
                .thenExecute(f::installClock).thenExecute(()->{
                    try{var field=TenRoundGameTest.class.getDeclaredField("accelerated");field.setAccessible(true);field.set(null,f.clock);}
                    catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
                });
        for(var peer:peers)peer.login(seq);
        seq.thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.WAITING&&!f.session.mutationPending(),"Twenty profiles ready"))
                .thenExecute(()->{
                    test.assertValueEqual(f.server.getPlayerList().getPlayers().size(),20,"Twenty actual native PlayerList connections");
                    state.deskAtOnce();
                }).thenWaitUntil(()->f.await(state.deskAnswered(),"Twenty record desk openings at once are all answered with the records"));
        for(int cycle=0;cycle<8;cycle++)seq.thenExecute(state::projectionAndDeskCycle).thenIdle(2);
        seq.thenWaitUntil(()->f.await(FullFlowGameTest.deskRequests().isEmpty(),"Desk requests of the cycles answered"))
                .thenIdle(3).thenExecute(()->state.assertUiReleased(20));
        for(int index=0;index<3;index++){
            int round=index;
            seq.thenExecute(()->{
                        state.oldWorlds=f.service("WORLDS",RoundWorldBundle.class);
                        for(var peer:peers)if(peer.current()!=null)scene.assembly(peer.player);
                    })
                    .thenWaitUntil(()->f.await(peers.stream().filter(p->p.current()!=null).allMatch(p->p.participant()!=null&&p.participant().ready())&&!f.session.mutationPending(),"All spatial intentions committed for round "+round))
                    .thenExecute(()->f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                    .thenWaitUntil(()->f.await(f.round().phase()==RoundPhase.RUNNING&&!f.session.mutationPending()&&peers.stream().filter(p->p.current()!=null).allMatch(p->!PlayerProfiles.isLocked(p.player)),"All connected humans admitted "+round))
                    .thenExecute(()->{
                        if(round==0){
                            var offline=peers.get(19);offline.player.getInventory().setItem(0,new ItemStack(Items.DIAMOND,13));
                            offline.player.getEnderChestInventory().setItem(0,new ItemStack(Items.EMERALD,7));offline.disconnect();
                        }
                    }).thenWaitUntil(()->f.await(!f.session.mutationPending(),"Offline checkpoint drained "+round));
            if(round==1){
                // One racer falls: a camp monster now, while the others race on.
                var fallen=peers.get(10);
                seq.thenExecute(()->test.assertTrue(fallen.player.hurtServer(fallen.player.level(),fallen.player.damageSources().genericKill(),Float.MAX_VALUE),"Native lethal damage is applied"))
                        .thenWaitUntil(()->{fallen.acknowledge();f.await(fallen.participant().role()==ParticipantRole.MONSTER_LOBBY&&fallen.current()!=null&&fallen.current().isAlive()
                                &&LobbyWorld.isLobby(fallen.current().level())&&!f.session.mutationPending(),"A fallen racer becomes a camp monster");})
                        .thenExecute(()->{
                            fallen.player=fallen.current();fallen.acknowledge();
                            test.assertValueEqual(f.round().phase(),RoundPhase.RUNNING,"The other racers keep the round running");
                            test.assertValueEqual(fallen.participant().lifeSequence(),1,"Becoming a monster creates no human life");
                        });
            }
            // Round 2's fallen racer, a camp monster since, must stay connected through the celebration and the rotation:
            // the checks below that skip disconnected peers must not skip it.
            var fallen=round==1?peers.get(10):null;
            seq.thenExecute(()->scene.prepareDragon(f.target.player,f.monster.player))
                    .thenWaitUntil(()->f.await(scene.dragon()!=null,"Native first dragon fixture "+round))
                    .thenExecute(()->scene.finishDragon(f.target.player))
                    .thenWaitUntil(()->f.await(CelebrationRuntime.arena(f.target.player)&&CelebrationRuntime.arena(f.monster.player)
                            &&(fallen==null||fallen.current()!=null&&CelebrationRuntime.arena(fallen.current()))
                            &&!f.session.mutationPending(),"Everyone gathered around the winner "+round))
                    .thenExecute(()->{
                        if(fallen==null)return;
                        test.assertTrue(fallen.current()!=null,"The fallen racer is still connected at the celebration");
                        test.assertValueEqual(fallen.participant().role(),ParticipantRole.MONSTER_LOBBY,"The fallen racer celebrates as a camp monster");
                    })
                    .thenExecute(()->scene.portal(f.target.player))
                    .thenWaitUntil(()->f.await(f.round().sequence()==round+2&&f.round().phase()==RoundPhase.WAITING&&!f.session.mutationPending()
                            &&peers.stream().filter(p->p.current()!=null).allMatch(p->PlayerProfiles.canMoveInLobby(p.current())),"Safe next round "+round))
                    .thenExecute(()->{
                        if(fallen!=null){
                            test.assertTrue(fallen.current()!=null,"The fallen racer is still connected after the rotation");
                            test.assertTrue(LobbyWorld.isLobby(fallen.current().level())&&PlayerProfiles.canMoveInLobby(fallen.current()),
                                    "The fallen racer is back in the camp, free to move");
                        }
                        state.afterRotation(round+2);
                    });
        }
        peers.get(19).login(seq);
        seq.thenExecute(()->{
                    var offline=peers.get(19);test.assertTrue(offline.player.getInventory().isEmpty()&&offline.player.getEnderChestInventory().isEmpty(),"Offline across three rounds never restores old inventory/ender storage");
                    test.assertFalse(LobbyWorld.open(f.server).presence(offline.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, false).isPresent(),"Returning UUID must actively assemble");
                    test.assertTrue(offline.participant()==null||offline.participant().lifeSequence()==0,"Old participant life never enters current round");
                    // Answers to bodies gone meanwhile are dropped; the desk keeps nothing per player to release.
                    state.deskAtOnce();
                    for(var peer:peers)peer.disconnect();
                    for(var peer:state.asked.keySet())state.left.put(peer,DeskScreens.answers(peer.client.packets()));
                }).thenWaitUntil(()->f.await(state.drain.isDone(),"Desk IO for disconnected peers drained"))
                .thenIdle(6).thenExecute(()->{
                    state.assertUiReleased(0);
                    // Late answers to the openings made just before the disconnects were never sent.
                    for(var entry:state.asked.entrySet())test.assertTrue(state.left.get(entry.getKey()).equals(DeskScreens.answers(entry.getKey().client.packets())),
                            "No desk page after "+entry.getKey().profile.name()+" disconnected");
                    test.assertValueEqual(f.server.getPlayerList().getPlayers().size(),0,"All native peers removed");
                    scene.clearClock();
                    System.out.println("STABILIZATION_PASS connections=20 rounds=3 cycles=8 offlineAcross=3; synthetic projection targets=41; low-health dragon/test clock; no graphics or performance claim");
                }).thenSucceed();
    }

    private static final class State {
        final LobbyRuntimeGameTest.Fixture f;
        final FullFlowGameTest.State scene;
        final List<LobbyRuntimeGameTest.Fixture.Peer> peers;
        final GameTestHelper test;
        java.util.concurrent.CompletableFuture<?> drain;
        RoundWorldBundle oldWorlds;
        final Set<Integer> ids=new HashSet<>();
        final List<LobbyProjections.Target> targets=new ArrayList<>();
        final Map<LobbyRuntimeGameTest.Fixture.Peer,Object> asked=new HashMap<>();
        final Map<LobbyRuntimeGameTest.Fixture.Peer,Object> left=new HashMap<>();
        State(LobbyRuntimeGameTest.Fixture f,FullFlowGameTest.State scene,List<LobbyRuntimeGameTest.Fixture.Peer> peers,GameTestHelper test){
            this.f=f;this.scene=scene;this.peers=peers;this.test=test;
            // Isolated projection stress dataset only, not core participants or played lives.
            for(int i=0;i<41;i++)targets.add(new LobbyProjections.Target(new GameProfile(UUID.randomUUID(),"ModelFixture"+i),1,LobbyProjections.State.AVAILABLE));
        }
        Object field(Object owner,String name){try{var field=owner.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(owner);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
        int size(Object container){return container instanceof Map<?,?> map?map.size():((java.util.Collection<?>)container).size();}
        Object service(Class<?> type,String name){try{var field=type.getDeclaredField(name);field.setAccessible(true);return ((Map<?,?>)field.get(null)).get(f.server);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
        /** Every connected peer right-clicks the record desk in the same tick; each answer is a fresh query. */
        void deskAtOnce(){
            asked.clear();
            for(var peer:peers)if(peer.current()!=null){
                asked.put(peer,DeskScreens.latest(peer.client.packets()));
                scene.desk(peer.player,peer.client.packets());
            }
            drain=f.session.records().history(1,0);
        }
        /** Every peer that asked has a newer answer, and it is the desk's first screen rather than a busy refusal. */
        boolean deskAnswered(){
            for(var entry:asked.entrySet()){
                var packets=entry.getKey().client.packets();
                if(DeskScreens.latest(packets)==entry.getValue())return false;
                test.assertTrue(DeskScreens.page(packets).contains("现任冠军"),"Desk answered with the records: "+DeskScreens.page(packets));
            }
            return true;
        }
        void projectionAndDeskCycle(){
            var router=LobbyInteractions.get(f.server).orElseThrow();var projections=router.projections();
            for(var peer:peers){
                var page=projections.show(peer.player,f.round().roundId(),targets,0,(p,s)->{throw new AssertionError("Stale model selected a replacement target");});
                for(var selected:page.entities())test.assertTrue(ids.add(selected.entityId()),"Never recycle model IDs across observers/generations");
                var old=page.entities().getFirst();
                var next=projections.turn(peer.player,1).orElseThrow();
                for(var selected:next.entities())test.assertTrue(ids.add(selected.entityId()),"Page replacement allocates new IDs");
                peer.player.connection.handleInteract(new ServerboundInteractPacket(old.entityId(),InteractionHand.MAIN_HAND,null,false));
                test.assertValueEqual(router.lastResult(peer.player).orElseThrow(),LobbyInteractions.Result.UNREGISTERED,"Late entity packet is unregistered");
                scene.desk(peer.player,peer.client.packets());
            }
            test.assertValueEqual(((Map<?,?>)field(projections,"pages")).size(),20,"Exactly one page per native observer");
            for(var page:((Map<?,?>)field(projections,"pages")).values())test.assertValueEqual(((Map<?,?>)field(page,"models")).size(),20,"Only current page models retained");
            // Each recording connection receives matching removals; these models never join a native world. Only the
            // projections' own models count: the camp's other figures (the mod author's stand) are mannequins too.
            for(var peer:peers){
                var active=new HashSet<Integer>();
                for(var packet:peer.client.packets()){
                    if(packet instanceof ClientboundAddEntityPacket add&&add.getType()==net.minecraft.world.entity.EntityTypes.MANNEQUIN)active.add(add.getId());
                    if(packet instanceof ClientboundRemoveEntitiesPacket remove)for(int id:remove.entityIds())active.remove(id);
                }
                active.retainAll(ids);
                test.assertValueEqual(active.size(),20,"Wire removals leave exactly one page per observer");
            }
        }
        void assertUiReleased(int online){
            var router=LobbyInteractions.get(f.server).orElseThrow();
            test.assertTrue(FullFlowGameTest.deskRequests().size()<=online,"Desk requests bounded by current connections");
            test.assertTrue(((Map<?,?>)field(router,"hints")).size()<=online,"Hints retain current connections only");
            test.assertTrue(((Map<?,?>)field(router.projections(),"pages")).size()<=online,"Projection owners bounded by current connections");
            var bars=(net.minecraft.server.level.ServerBossEvent)service(PlayerFeedback.class,"BARS");
            if(bars!=null)test.assertTrue(bars.getPlayers().stream().allMatch(p->f.server.getPlayerList().getPlayer(p.getUUID())==p),"Status bar has no stale player bodies");
        }
        void afterRotation(int sequence){
            test.assertValueEqual(oldWorlds.state(),RoundWorldBundle.State.CLOSED,"Old world references closed before new round");
            test.assertValueEqual(f.round().sequence(),(long)sequence,"Exactly one new round");
            for(var peer:peers)if(peer.current()!=null){
                peer.player=peer.current();
                test.assertTrue(LobbyWorld.isLobby(peer.player.level())&&!LobbyWorld.open(f.server).presence(peer.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, false).isPresent(),"New round outside assembly");
                // A past winner's camp honours (#130) are the camp's own elytra and rocket, not a leak.
                test.assertFalse(peer.player.getInventory().contains(s->(s.is(Items.ECHO_SHARD)||s.is(Items.ELYTRA)||s.is(Items.FIREWORK_ROCKET)||s.is(Items.DIAMOND))
                        &&!dev.rushorrot.lobby.CampHonours.is(s)),"No controls/celebration/old inventory leaks");
                test.assertFalse(ButtonMenu.isMenu(peer.player),"Old menu closed on rotation");
            }
            test.assertTrue(f.round().participants().values().stream().noneMatch(Participant::ready),"No inherited preparation");
            var router=LobbyInteractions.get(f.server).orElseThrow();
            test.assertValueEqual(((Map<?,?>)field(router.projections(),"pages")).size(),0,"Round clears all entity mappings");
            var binding=service(dev.rushorrot.lobby.LobbyRuntime.class,"BINDINGS");
            for(var name:List.of("slots","deadAt","displays","channels","searches","pending","refunds","retryAt"))test.assertValueEqual(size(field(binding,name)),0,"Round clears "+name);
            assertUiReleased(19);
        }
    }
}
