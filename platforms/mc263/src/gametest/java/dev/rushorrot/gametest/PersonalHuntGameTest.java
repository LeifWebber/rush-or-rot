package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.round.*;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.observe.Observation;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.protection.ProtectionRuntime;
import java.util.*;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/** Four native embedded connections, real SQLite/profile IO, test arenas and controlled clocks. */
public final class PersonalHuntGameTest {
    @GameTest(maxTicks = 60000)
    public void personalModelsDimensionsBudgetsAndCommitRaces(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.PERSONAL_HUNT)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.onEachTick(f::tick);
        var s = test.startSequence().thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server)
                .filter(v -> v == RoundSession.State.OPEN).isPresent() && LobbyWorld.open(f.server).ready(), "bootstrap"))
                .thenExecute(f::bind);
        for (var p : f.peers) p.login(s);
        s.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "worlds ready"))
                .thenExecute(() -> f.peers.forEach(p -> SpatialInputFixtures.enterAssembly(p.player)))
                .thenWaitUntil(() -> f.await(f.peers.stream().allMatch(p -> p.participant() != null && p.participant().ready()) && f.idle(), "four spatial ready"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(31)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && f.peers.stream().allMatch(p -> !PlayerProfiles.isLocked(p.player)), "four admitted humans"))
                .thenExecute(f::arenas)
                .thenWaitUntil(() -> f.await(f.arenasTicking(), "three arenas ticking"))
                // C and D fall in the empty End arena: each natural death leaves an unclaimed totem where it fell
                // (docs/plan/复生图腾守恒.md 1.1), which a human standing there would pick up.
                .thenExecute(() -> { f.move(f.a, 0); f.move(f.b, 1); f.move(f.c, 2); f.move(f.d, 2); f.kill(f.c); })
                .thenWaitUntil(() -> f.await(f.lobby(f.c), "C hardcore death lobby"))
                .thenExecute(() -> f.kill(f.d))
                .thenWaitUntil(() -> f.await(f.lobby(f.d), "D hardcore death lobby"))
                .thenExecute(() -> {
                    // The rest of the hunt needs monsters without revivals, so nobody may ever collect these two.
                    f.clearOpeningDrops();
                    f.c.player = f.c.current(); f.d.player = f.d.current();
                    f.refresh(); f.assertModels();
                    f.c.hunt(f.a); test.assertTrue(f.searches().isEmpty(), "Cooldown click cannot reserve automatic departure");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(46));
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0, "cooldown elapsed without automatic request"))
                .thenExecute(() -> {
                    test.assertTrue(f.searches().isEmpty(), "Cooldown zero never auto-deploys");
                    f.c.role("skeleton");
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterRole() == MonsterRole.SKELETON, "physical role booth"))
                .thenExecute(() -> {
                    var selected = HuntInputFixtures.model(f.c.client, f.a.id());
                    HuntInputFixtures.click(f.c.player, selected.entityId(), InteractionHand.OFF_HAND);
                    test.assertTrue(f.searches().isEmpty(), "Offhand model packet cannot start search");
                    HuntInputFixtures.click(f.c.player, selected.entityId(), InteractionHand.MAIN_HAND);
                    for (int i = 0; i < 8; i++) HuntInputFixtures.click(f.c.player, selected.entityId(), InteractionHand.MAIN_HAND);
                    test.assertValueEqual(f.searches().size(), 1, "Rapid model clicks have exactly one request");
                    f.d.hunt(f.b);
                    test.assertValueEqual(f.searches().size()+f.pending().size(), 2, "Different monsters independently select different humans, including already submitted searches");
                })
                .thenWaitUntil(() -> f.await(f.deployed(f.c, 0) && f.deployed(f.d, 1), "independent overworld and nether deployments"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.c.participant().monsterDeploymentSequence(), 1, "No duplicate sortie");
                    f.move(f.a, 2);
                    test.assertTrue(f.c.player.level() == f.levels[0], "Deployed monster never follows target dimension changes");
                    f.kill(f.c); f.kill(f.d);
                })
                .thenWaitUntil(() -> f.await(f.lobby(f.c) && f.lobby(f.d), "both defeated back in camp"))
                .thenExecute(() -> {
                    // Each fell on its sortie: a one-star quarry stays wary of it for 120 seconds (docs/plan/悬赏分档与追猎强度.md §4).
                    f.c.player = f.c.current(); f.d.player = f.d.current(); f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121));
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0 && f.d.participant().monsterCooldownNanos() == 0
                        && f.c.participant().huntLocks().isEmpty() && f.d.participant().huntLocks().isEmpty(), "second cooldown"))
                .thenExecute(() -> {
                    // C walks up to A's courtyard model and stands on a slab there, as on the slabs, stairs, paths and
                    // carpets camp builds are full of; a landing check once sent such a body to a camp landing instead.
                    var selection = HuntInputFixtures.model(f.c.client, f.a.id());
                    var camp = LobbyWorld.open(f.server).holdingLevel();
                    var feet = BlockPos.containing(f.c.player.position());
                    var replaced = camp.getBlockState(feet);
                    test.assertTrue(replaced.isAir(), "The walk-up spot has room for a slab");
                    ProtectionRuntime.ownedWrite(camp, () -> camp.setBlockAndUpdate(feet, Blocks.SMOOTH_STONE_SLAB.defaultBlockState()));
                    var home = new Vec3(f.c.player.getX(), feet.getY() + .5, f.c.player.getZ());
                    f.c.player.teleportTo(camp, home.x, home.y, home.z, Set.of(), 37, 21, true);
                    f.c.client.acknowledge();
                    // A left-click and its sneak inside one tick window: the body visits the End and is back in the camp
                    // before any tick could see it leave, but the client still dropped every courtyard model on the way.
                    f.c.player.connection.handleAttack(new ServerboundAttackPacket(selection.entityId()));
                    f.c.client.acknowledge();
                    test.assertTrue(f.c.player.level() == f.levels[2], "The quick watch did cross into the End");
                    f.c.input(new Input(false, false, false, false, false, true, false));
                    f.c.input(new Input(false, false, false, false, false, false, false));
                    test.assertTrue(!Observation.observing(f.c.player) && LobbyWorld.isLobby(f.c.player.level()), "The sneak returned to the camp");
                    test.assertTrue(f.c.player.position().distanceToSqr(home) < 1.0E-4 && f.c.player.getYRot() == 37 && f.c.player.getXRot() == 21,
                            "The sneak stands the body back on its slab, looking the same way, not on a camp landing");
                    ProtectionRuntime.ownedWrite(camp, () -> camp.setBlockAndUpdate(feet, replaced));
                    f.c.player.teleportTo(camp, home.x, feet.getY(), home.z, Set.of(), 0, 0, true);
                })
                .thenWaitUntil(() -> f.await(f.campVisible(f.c), "courtyard models resent after a watch shorter than a tick"))
                .thenExecute(() -> {
                    // C left-clicks A's courtyard model and rides A's camera from the camp into the End.
                    var camp = f.c.player.position();
                    f.c.watch(f.a);
                    test.assertTrue(Observation.observing(f.c.player) && f.c.player.getCamera() == f.a.player
                            && f.c.player.level() == f.levels[2] && f.c.player.isSpectator(), "Left-click rides the human's camera across worlds");
                    test.assertTrue(dev.rushorrot.player.SealedCommands.refusal(f.c.player, "tell " + f.d.player.getGameProfile().name() + " hi").isEmpty(),
                            "A watching camp monster can still whisper (#86)");
                    f.c.input(new Input(false, false, false, true, false, false, false));
                    test.assertTrue(f.c.player.getCamera() == f.b.player && f.c.player.level() == f.levels[1], "D moves the camera to the next human");
                    f.c.input(new Input(false, false, true, false, false, false, false));
                    test.assertTrue(f.c.player.getCamera() == f.a.player && f.c.player.level() == f.levels[2], "A moves back");
                    f.c.input(new Input(false, false, false, false, false, false, false));
                    f.c.player.connection.handleTeleportToEntityPacket(new ServerboundTeleportToEntityPacket(f.d.id()));
                    test.assertTrue(f.c.player.getCamera() == f.a.player, "A camp monster cannot pick a monster from the spectator menu");
                    test.assertFalse(f.c.player.position().closerThan(camp, 1), "The camp body went with the camera");
                })
                .thenWaitUntil(() -> f.await(Observation.audience(f.a.player) == 1 && f.a.client.packets().stream()
                        .anyMatch(packet -> packet instanceof ClientboundSoundPacket sound && sound.getSound().value() == net.minecraft.sounds.SoundEvents.SPYGLASS_USE),
                        "the watched human counts one camera and hears a spyglass"))
                .thenExecute(() -> {
                    new dev.rushorrot.record.TabListRuntime().refresh(f.server, RoundRuntime.snapshot(f.server).orElseThrow(), 0, null,
                            OptionalLong.empty(), true);
                    var footer = f.a.client.packets().stream().filter(ClientboundTabListPacket.class::isInstance)
                            .map(ClientboundTabListPacket.class::cast).reduce((first, last) -> last).orElseThrow().footer().getString();
                    test.assertTrue(footer.contains("正在被 1 名玩家观看"), "The watched human's TAB shows the audience");
                })
                .thenExecute(() -> { f.c.input(new Input(false, false, false, false, true, false, false)); f.d.hunt(f.a); })
                .thenIdle(5)
                .thenExecute(() -> test.assertFalse(f.searches().containsKey(f.c.id()), "Jump held under a second never hunts"))
                .thenWaitUntil(() -> f.await(f.searches().containsKey(f.c.id()) || f.pending().containsKey(f.c.id()) || f.deployed(f.c, 2),
                        "holding jump for a second hunts the watched human"))
                // Entering the End scored A ten points: two stars, so two monsters may hunt it at once (docs/plan/悬赏分档与追猎强度.md §3).
                .thenWaitUntil(() -> f.await(f.deployed(f.c, 2) && f.deployed(f.d, 2) && !Observation.observing(f.c.player)
                        && f.c.player.getCamera() == f.c.player, "both select the same two-star End human; C lands straight from the camera"))
                .thenExecute(() -> test.assertValueEqual(dev.rushorrot.core.round.Bounty.standing(f.round().rules(), f.round().participants(), f.a.id()).stars(), 2,
                        "A two-star human takes two hunters"))
                .thenExecute(() -> f.c.input(new Input(false, false, false, false, false, false, false)))
                .thenExecute(() -> { f.kill(f.c); f.kill(f.d); })
                .thenWaitUntil(() -> f.await(f.lobby(f.c) && f.lobby(f.d), "budget case camp"))
                .thenExecute(() -> {
                    f.c.player = f.c.current(); f.d.player = f.d.current(); f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121));
                    f.useSearchClock(); f.moveVoid(f.a, 1);
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0, "budget cooldown"))
                .thenExecute(() -> {
                    f.c.hunt(f.a); f.refresh();
                    var request = f.searches().get(f.c.id()); f.originalAttempt = request;
                    f.started = (long)f.field(request, "started");
                    test.assertTrue(request != null, "A quarry over the void keeps the hunt waiting instead of failing");
                    f.moveVoid(f.a, 0); f.refresh();
                    test.assertTrue(f.searches().get(f.c.id()) == request, "Dimension switch keeps the exact request");
                    test.assertTrue((long)f.field(request, "started") == f.started, "Dimension switch keeps the original minute");
                    f.searchClock.addAndGet(dev.rushorrot.hunt.SafeDeployment.DEPLOY_WAIT_NANOS); f.refresh();
                    test.assertTrue(f.searches().isEmpty(), "All dimensions share one sixty-second wait");
                    f.c.hunt(f.b); test.assertTrue(f.searches().isEmpty(), "Changing target cannot bypass UUID retry wait");
                    f.move(f.a, 0); f.searchClock.addAndGet(3_000_000_000L);
                });
        s.thenExecute(() -> {
            f.moveVoid(f.a,1); f.c.hunt(f.a); var request=f.searches().get(f.c.id());
            test.assertTrue(request != null, "Waiting hunt started");
            f.c.hunt(f.a); test.assertTrue(f.searches().get(f.c.id()) == request, "A held right-click repeat never cancels");
            f.searchClock.addAndGet(1_000_000_000L); f.c.hunt(f.a);
            test.assertTrue(f.searches().isEmpty(), "A deliberate second click on the same model cancels");
            f.c.hunt(f.a); var again=f.searches().get(f.c.id());
            test.assertTrue(again != null && again != request, "A cancel imposes no retry wait");
            f.c.hunt(f.b); var switched=f.searches().get(f.c.id());
            test.assertTrue(switched != null && ((dev.rushorrot.core.hunt.PersonalHuntRequest)f.field(switched,"identity")).target().equals(f.b.id()),
                    "Another model switches the waiting hunt to the new quarry");
            f.searchClock.addAndGet(1_000_000_000L); f.c.hunt(f.b);
            test.assertTrue(f.searches().isEmpty(), "The switched hunt cancels the same way");
            f.move(f.a,0);
        });
        // Changed terrain and target movement AFTER real SQLite submission, BEFORE the native callback.
        f.commitRace(s, false); f.commitRace(s, true);
        // Keep A's original stars through the shared hunt and commit races. The blast case needs a three-star anchor.
        LobbyRuntimeGameTest.preparePaidCreeper(s, () -> f.session, f.d.id(), f.a.id(), f::await);
        // A creeper's blast kills its own body in the same call. The surviving bystander must still see the bar.
        s.thenExecute(() -> f.d.role("creeper"))
                .thenWaitUntil(() -> f.await(CampTransferFixtures.actionsReady(f.session) && f.d.participant().monsterRole()==MonsterRole.CREEPER
                        && f.d.participant().wallet().creeperTicket().unlocked() && f.d.participant().monsterCooldownNanos()==0, "paid creeper role for blast bar"))
                .thenExecute(() -> {
                    f.move(f.a, 0); f.move(f.b, 0);
                    f.b.player.teleportTo(f.levels[0], f.anchor[0].x + 10, f.anchor[0].y, f.anchor[0].z, Set.of(), 0,0,true);
                    // Past any earlier omen window onto A, so a silent landing is the creeper's own doing.
                    f.searchClock.addAndGet(dev.rushorrot.core.hunt.HuntOmens.INTERVAL_MILLIS * 1_000_000L + 1_000_000_000L);
                    f.omens = f.omenCounts();
                    f.d.hunt(f.a); f.refresh();
                })
                .thenWaitUntil(() -> f.await(f.deployed(f.d, 0), "creeper hunts A"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.omenCounts(), f.omens, "A creeper lands without sounding the omen");
                    test.assertValueEqual(dev.rushorrot.monster.MonsterRoundRuntime.quarryStars(f.d.player), 3, "The blast case deploys onto three-star A");
                    f.dusk();
                    f.d.player.teleportTo(f.b.player.level(), f.b.player.getX()+4.5, f.b.player.getY(), f.b.player.getZ(), Set.of(),0,0,true);
                    f.b.player.setHealth(20); f.b.player.setInvulnerableTime(0);
                    var inventory = f.d.player.getInventory();
                    for (int slot = 0; slot < 9; slot++)
                        if (dev.rushorrot.monster.MonsterItems.matches(f.d.player, inventory.getItem(slot), "igniter")) inventory.setSelectedSlot(slot);
                    test.assertTrue(dev.rushorrot.monster.MonsterCreeper.use(f.d.player, InteractionHand.MAIN_HAND), "Bound igniter starts the fuse");
                    for (int tick = 0; tick < 40 && f.d.player.isAlive(); tick++) dev.rushorrot.monster.MonsterCreeper.tick(f.d.player);
                    test.assertTrue(!f.d.player.isAlive(), "The blast kills the creeper body in the same call");
                    test.assertTrue(f.b.player.isAlive() && f.b.player.getHealth() < 20, "Bystander B survives the blast hurt");
                })
                .thenWaitUntil(() -> f.await(f.huntBars(f.b).equals(List.of("来自 HuntD 的追猎@0.0")) && f.huntBars(f.a).isEmpty(),
                        "blast victim sees the fallen creeper's empty bar"))
                .thenWaitUntil(() -> f.await(f.lobby(f.d) && f.huntBars(f.b).isEmpty(), "fallen creeper bar ends with the damage linger"))
                .thenExecute(() -> { f.d.player = f.d.current(); f.b.player.setHealth(20); });
        s.thenExecute(() -> f.c.role("zombie"))
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterRole()==MonsterRole.ZOMBIE,"physical role for non-anchor melee"))
                .thenExecute(() -> {
                    f.useSearchClock(); f.moveVoid(f.a, 1); f.c.hunt(f.a);
                    f.oldModel = f.model(f.c, f.a); f.a.disconnect(); f.refresh();
                    test.assertTrue(f.searches().isEmpty(), "Disconnect cancels instead of choosing another live human");
                    f.assertAway();
                });
        f.a.login(s);
        s.thenWaitUntil(() -> f.await(f.idle() && !PlayerProfiles.isLocked(f.a.player), "human reconnect"))
                .thenExecute(() -> {
                    f.searchClock.addAndGet(3_000_000_000L); f.refresh();
                    HuntInputFixtures.click(f.c.player, f.oldModel, InteractionHand.MAIN_HAND);
                    test.assertTrue(f.searches().isEmpty(), "Old page before reconnect never selects replacement mapping");
                    f.move(f.a, 0); f.move(f.b, 0); f.b.player.teleportTo(f.levels[0], f.anchor[0].x + 10, f.anchor[0].y, f.anchor[0].z, Set.of(), 0,0,true);
                    // Past any earlier omen window onto A, so this landing is the one that sounds.
                    f.searchClock.addAndGet(dev.rushorrot.core.hunt.HuntOmens.INTERVAL_MILLIS * 1_000_000L + 1_000_000_000L);
                    f.omens = f.omenCounts();
                    f.c.hunt(f.a); f.refresh();
                })
                .thenWaitUntil(() -> f.await(f.deployed(f.c, 0), "hunt anchor A before attacking B"))
                .thenExecute(() -> {
                    var heard = f.omenCounts();
                    test.assertValueEqual(heard.get(0) - f.omens.get(0), 1L, "A camp landing gives its target one cave omen");
                    var omen = f.omenPackets(f.a).getLast();
                    test.assertTrue(omen.getId() == f.a.player.getId() && omen.getSource() == net.minecraft.sounds.SoundSource.AMBIENT,
                            "The omen is the ambient cave sound bound to the target's own body");
                    for (int i = 1; i < heard.size(); i++)
                        test.assertValueEqual(heard.get(i), f.omens.get(i), "No other connection receives the omen, the hunter's neither");
                })
                .thenWaitUntil(() -> f.await(f.huntBars(f.c).equals(List.of("追猎目标 · HuntA · " + f.stars(f.a))) && f.huntBars(f.a).isEmpty(),
                        "hunter sees the target at once; an 8-24 block deployment never alerts it"))
                .thenIdle(2)
                .thenExecute(() -> {
                    var compass = f.compass(f.c);
                    test.assertTrue(compass != null && compass.is(net.minecraft.world.item.Items.COMPASS),
                            "A deployed monster carries a plain bound tracking compass");
                    test.assertTrue(f.glint(compass), "The compass glints at once, even beside its quarry");
                    var quarry = net.minecraft.core.GlobalPos.of(f.a.player.level().dimension(), f.a.player.blockPosition());
                    test.assertValueEqual(dev.rushorrot.hunt.HuntRetracks.needle(f.c.player), quarry, "The needle points at the quarry");
                    test.assertValueEqual(f.spawnSent(f.c), Optional.of(quarry),
                            "The hunter's client hears the quarry as its spawn, even after the skin refresh resends the real one");
                    test.assertTrue(f.spawnSent(f.a).map(pos -> !pos.equals(quarry)).orElse(true), "The quarry's own compass keeps the world spawn");
                    test.assertTrue(LobbyRuntime.useRetrack(f.c.player, compass), "A lit compass starts the channel right beside its quarry");
                    test.assertFalse(LobbyRuntime.retrackReady(f.c.player), "A running channel is not ready for another press");
                    var shard = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ECHO_SHARD);
                    test.assertTrue(LobbyRuntime.useReturn(f.c.player), "The echo shard takes over a running retrack");
                    test.assertTrue(f.c.player.getCooldowns().isOnCooldown(shard)
                            && !dev.rushorrot.hunt.HuntRetracks.resting(f.c.player), "The return channels and the given-up compass is ready, not rested");
                    test.assertTrue(LobbyRuntime.retrackReady(f.c.player), "A compass glints again while the return channels");
                    test.assertTrue(LobbyRuntime.useRetrack(f.c.player, compass), "The compass takes the channel back from the return");
                    test.assertTrue(!f.c.player.getCooldowns().isOnCooldown(shard) && dev.rushorrot.hunt.HuntRetracks.resting(f.c.player),
                            "The retrack channels again and the return is gone");
                    LobbyRuntime.interruptChannel(f.c.player, "攻击");
                    test.assertFalse(dev.rushorrot.hunt.HuntRetracks.resting(f.c.player), "A broken channel leaves the compass ready");
                    f.c.player.teleportTo(f.a.player.level(), f.a.player.getX()+60, f.a.player.getY(), f.a.player.getZ(), Set.of(),0,0,true);
                    f.searchClock.addAndGet(dev.rushorrot.core.hunt.HuntOmens.INTERVAL_MILLIS * 1_000_000L + 1_000_000_000L);
                    f.omens = f.omenCounts();
                    test.assertTrue(LobbyRuntime.useRetrack(f.c.player, compass), "A lit compass starts the channel far away too");
                    f.c.input(new Input(true, false, false, false, false, false, false));
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    test.assertTrue(LobbyRuntime.channeling(f.c.player), "Walking keeps the retrack channel");
                    // The compass rides the inventory cursor across the landing; the rest must still be counted.
                    var inventory = f.c.player.getInventory();
                    for (int slot = 0; slot < inventory.getContainerSize(); slot++)
                        if (dev.rushorrot.monster.MonsterItems.matches(f.c.player, inventory.getItem(slot), dev.rushorrot.hunt.HuntRetracks.PURPOSE)) {
                            f.compassSlot = slot; f.c.player.containerMenu.setCarried(inventory.removeItemNoUpdate(slot)); break;
                        }
                    test.assertTrue(f.compassSlot >= 0 && f.compass(f.c) == null, "The compass is on the cursor, in no slot");
                })
                .thenWaitUntil(() -> f.await(f.c.player.position().distanceTo(f.a.player.position()) <= dev.rushorrot.hunt.SafeDeployment.MAX_PATH + 1
                        && dev.rushorrot.hunt.HuntRetracks.resting(f.c.player), "retrack lands within a short walk and rests a compass held on the cursor"))
                .thenExecute(() -> {
                    f.c.input(Input.EMPTY);
                    test.assertValueEqual(f.omenCounts(), f.omens, "A retrack landing never sounds the omen, even past its window");
                    test.assertValueEqual(dev.rushorrot.hunt.HuntRetracks.cooldownTicks(f.server), 200, "The compass rests ten seconds by default");
                    f.c.player.getInventory().setItem(f.compassSlot, f.c.player.containerMenu.getCarried());
                    f.c.player.containerMenu.setCarried(net.minecraft.world.item.ItemStack.EMPTY);
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    test.assertFalse(f.glint(f.compass(f.c)), "A resting compass is dark");
                    // A seals itself into a short stone tunnel facing east; nothing walkable reaches it any more.
                    var feet = BlockPos.containing(f.anchor[0]).offset(0, 0, 40);
                    f.burrowFeet = feet;
                    for (int x = -7; x <= 7; x++) for (int z = -7; z <= 7; z++) for (int y = -1; y <= 4; y++)
                        f.levels[0].setBlock(feet.offset(x, y, z), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 2);
                    for (int x = -3; x <= 0; x++) for (int y = 0; y < 2; y++)
                        f.levels[0].setBlock(feet.offset(x, y, 0), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                    f.a.player.teleportTo(f.levels[0], feet.getX() + .5, feet.getY(), feet.getZ() + .5, Set.of(), -90, 0, true);
                    f.a.client.acknowledge();
                    f.move(f.c, 0);
                })
                .thenWaitUntil(() -> f.await(!dev.rushorrot.hunt.HuntRetracks.resting(f.c.player), "the compass rests off before the burrow retrack"))
                .thenExecute(() -> test.assertTrue(LobbyRuntime.useRetrack(f.c.player, f.compass(f.c)), "The compass starts a retrack to the sealed quarry"))
                // The search clock is the fixture's; walking landings never come, and the burrow answers in the same sweep.
                .thenWaitUntil(() -> { f.searchClock.addAndGet(100_000_000L);
                    // The channel shows on the compass as a cooldown too: wait for the landing itself.
                    f.await(!LobbyRuntime.channeling(f.c.player) && f.c.player.position().distanceTo(f.a.player.position()) <= 10
                            && dev.rushorrot.hunt.HuntRetracks.resting(f.c.player), "retrack lands in a burrow"); })
                .thenExecute(() -> {
                    var pocket = f.c.player.blockPosition();
                    var level = f.levels[0];
                    test.assertTrue(f.c.player.level() == level && pocket.equals(f.burrowFeet.east(2)),
                            "The burrow lies right ahead of the quarry's tunnel: " + pocket);
                    test.assertTrue(level.getBlockState(pocket).isAir() && level.getBlockState(pocket.above()).isAir(), "The pocket was hollowed on landing");
                    test.assertTrue(level.getBlockState(f.burrowFeet.east()).is(net.minecraft.world.level.block.Blocks.STONE)
                            && level.getBlockState(f.burrowFeet.east().above()).is(net.minecraft.world.level.block.Blocks.STONE),
                            "The wall is left for the monster to dig");
                    test.assertTrue(dev.rushorrot.hunt.HuntBurrows.hidden(f.c.player), "The monster lies hidden in its sealed pocket");
                    f.move(f.a, 0);
                    f.move(f.c, 1);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    var nowhere = net.minecraft.core.GlobalPos.of(dev.rushorrot.hunt.HuntRetracks.NOWHERE, BlockPos.ZERO);
                    test.assertValueEqual(dev.rushorrot.hunt.HuntRetracks.needle(f.c.player), nowhere, "Across dimensions the needle spins");
                    test.assertValueEqual(f.spawnSent(f.c), Optional.of(nowhere), "Across dimensions the packet carries no position of the quarry");
                })
                .thenExecute(() -> {
                    f.c.player.teleportTo(f.a.player.level(), f.a.player.getX()+3, f.a.player.getY(), f.a.player.getZ(), Set.of(),0,0,true);
                })
                .thenWaitUntil(() -> f.await(f.huntBars(f.a).equals(List.of("来自 HuntC 的追猎")) && f.huntBars(f.b).isEmpty(),
                        "proximity bar only for the selected target"))
                // C steps into another dimension and strikes in the very tick it comes back: its native model follows at once.
                .thenExecute(() -> f.move(f.c, 1))
                .thenIdle(1)
                .thenExecute(() -> {
                    f.dusk();
                    f.c.player.teleportTo(f.b.player.level(), f.b.player.getX()+1, f.b.player.getY(), f.b.player.getZ(), Set.of(),0,0,true);
                    f.b.player.setHealth(20); f.b.player.setInvulnerableTime(0);
                    MonsterRoleGameTest.emptyHanded(f.c.player);
                    boolean landed = MonsterRoles.attack(f.c.player, f.b.player);
                    test.assertTrue(landed && f.b.player.getHealth() < 20, "Non-lethal hit on a human C did not select: landed=" + landed
                            + ", hp=" + f.b.player.getHealth() + ", absorption=" + f.b.player.getAbsorptionAmount()
                            + ", legal=" + MonsterRoles.legalTarget(f.c.id(), f.b.player.level(), f.b.player)
                            + ", hidden=" + dev.rushorrot.hunt.HuntBurrows.hidden(f.c.player)
                            + ", distance=" + f.c.player.distanceTo(f.b.player) + ", actor=" + MonsterRoles.status(f.c.player));
                })
                .thenWaitUntil(() -> f.await(f.huntBars(f.b).equals(List.of("来自 HuntC 的追猎")), "damage shows any monster player's bar"))
                .thenIdle(25)
                .thenExecute(() -> {
                    // Choice is only a spawn anchor; a DIFFERENT legal human still earns entitlement.
                    dev.rushorrot.pact.DuskPactRuntime.tick(f.server);
                    var overworld = f.worlds.level(Level.OVERWORLD);
                    var daylight = overworld.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                            .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
                    overworld.clockManager().setTotalTicks(daylight, dev.rushorrot.core.combat.DuskPact.DUSK_TICKS + 5_000);
                    dev.rushorrot.pact.DuskPactRuntime.tick(f.server);
                    f.c.player.teleportTo(f.b.player.level(), f.b.player.getX()+1, f.b.player.getY(), f.b.player.getZ(), Set.of(),0,0,true);
                    f.b.player.removeAllEffects();f.b.player.setAbsorptionAmount(0);f.b.player.setHealth(1); f.b.player.setInvulnerableTime(0);
                    MonsterRoleGameTest.emptyHanded(f.c.player);
                    test.assertFalse(dev.rushorrot.pact.DuskPactRuntime.reject(f.c.player, f.b.player), "The first dusk releases player combat before entitlement checks");
                    test.assertTrue(MonsterRoles.attack(f.c.player, f.b.player) && f.b.player.isDeadOrDying(), "Attack another legal human");
                })
                .thenWaitUntil(() -> f.await(f.c.participant().revivalEntitled() && f.lobby(f.b), "actual non-anchor kill awards entitlement"))
                .thenExecute(() -> f.b.player = f.b.current())
                // The kill's revival recalls the hunter to the camp; it never keeps hunting while entitled.
                .thenWaitUntil(() -> f.await(f.lobby(f.c) && f.huntBars(f.c).isEmpty() && f.huntBars(f.b).isEmpty(),
                        "entitled hunter recalled to the camp without hunt bars"))
                .thenIdle(2)
                .thenExecute(() -> {
                    f.c.player = f.c.current();
                    test.assertValueEqual(f.spawnSent(f.c), Optional.of(f.c.player.level().getRespawnData().globalPos()),
                            "Back in camp, the compass points at the real spawn again");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121)); f.useSearchClock();
                    f.moveVoid(f.a, 1);
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.b.participant().monsterCooldownNanos() == 0, "death-life setup"))
                .thenExecute(() -> {
                    // C holds a revival and may only go to the altar; B, freshly dead, hunts instead.
                    f.b.hunt(f.a); f.oldAttempt = f.searches().get(f.b.id());
                    f.oldModel = f.model(f.b, f.a); f.kill(f.a);
                })
                .thenWaitUntil(() -> f.await(f.lobby(f.a), "anchor death cancels old life"))
                .thenExecute(() -> {
                    test.assertTrue(f.searches().isEmpty(), "Death cancels the original request"); f.a.player=f.a.current();
                    // Existing revival service is fixture setup; round 4 still owns the altar entrance.
                    f.reply.set(null); var p=f.c.participant();
                    f.session.requestRevival(f.round().roundId(), f.c.id(), p.lifeSequence(), p.monsterDeploymentSequence(), f.reply::set);
                })
                .thenWaitUntil(() -> f.await(f.reply.get()!=null && f.reply.get().success() && f.idle() && !PlayerProfiles.isLocked(f.c.player), "fixture C revives using actual earned entitlement"))
                .thenExecute(() -> { f.move(f.c,0); f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121)); f.searchClock.addAndGet(3_000_000_000L); f.a.role("zombie"); })
                .thenWaitUntil(() -> f.await(f.idle() && f.a.participant().monsterCooldownNanos()==0, "A monster setup"))
                .thenExecute(() -> f.a.hunt(f.c))
                .thenWaitUntil(() -> f.await(f.deployed(f.a,0), "A hunts restored C: " + dev.rushorrot.lobby.LobbyInteractions.get(f.server).orElseThrow()
                        .hints(f.a.player).current(System.nanoTime() / 1_000_000).orElse("") + ", A=" + f.a.participant() + ", C stars="
                        + dev.rushorrot.core.round.Bounty.standing(f.round().rules(), f.round().participants(), f.c.id()).stars()
                        + ", hunters on C=" + dev.rushorrot.core.round.RoundEngine.huntersOn(f.round(), f.c.id())))
                .thenExecute(() -> {
                    f.a.player.teleportTo(f.c.player.level(),f.c.player.getX()+1,f.c.player.getY(),f.c.player.getZ(),Set.of(),0,0,true);
                    f.c.player.removeAllEffects();f.c.player.setAbsorptionAmount(0);f.c.player.setHealth(1); f.c.player.setInvulnerableTime(0);
                    MonsterRoleGameTest.emptyHanded(f.a.player);
                    test.assertTrue(MonsterRoles.attack(f.a.player,f.c.player) && f.c.player.isDeadOrDying(), "A earns real entitlement by native lethal attack");
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.a.participant().revivalEntitled() && f.lobby(f.c), "A entitlement persisted"))
                .thenExecute(() -> f.c.player=f.c.current())
                .thenWaitUntil(() -> f.await(f.lobby(f.a), "A recalled with entitlement"))
                .thenExecute(() -> { f.a.player=f.a.current(); f.reply.set(null); var p=f.a.participant();
                    f.session.requestRevival(f.round().roundId(), f.a.id(), p.lifeSequence(), p.monsterDeploymentSequence(), f.reply::set); })
                .thenWaitUntil(() -> f.await(f.reply.get()!=null && f.reply.get().success() && f.idle() && !PlayerProfiles.isLocked(f.a.player), "same UUID new human life"))
                .thenExecute(() -> {
                    test.assertTrue(f.a.participant().lifeSequence() == 2, "Actual revival increments life");
                    test.assertValueEqual(f.restoringShows,2,"Both new-life admissions expose restoring status before availability");
                    var identity = (dev.rushorrot.core.hunt.PersonalHuntRequest)f.field(f.oldAttempt,"identity");
                    test.assertFalse(identity.targetMatches(f.round()), "Original request cannot match revived same UUID");
                    f.refresh(); HuntInputFixtures.click(f.b.player, f.oldModel, InteractionHand.MAIN_HAND);
                    test.assertTrue(f.searches().isEmpty(), "Old model cannot chase revived life");
                });
        // Only these AWAY roster entries are pre-admitted fixtures, never claimed as native players. Once every fallen
        // model has faded only humans hold seats; with A the fixtures overflow one page.
        s.thenWaitUntil(() -> f.await(LobbyRuntime.courtyardOrder(f.server).stream()
                        .allMatch(id -> f.round().participants().get(id).role()==ParticipantRole.HUMAN_ACTIVE),"fallen models faded and their seats dropped"))
                .thenExecute(() -> { f.seatsBefore=LobbyRuntime.courtyardOrder(f.server);
                    test.assertTrue(f.seatsBefore.contains(f.a.id()),"A is still seated"); });
        for(int i=0;i<Fixture.FIXTURES;i++) {
            final int slot=i;
            s.thenExecute(() -> { f.reply.set(null); RuntimeFixtures.join(f.session,UUID.randomUUID(),"AwayFixture"+slot,f.reply::set); })
                    .thenWaitUntil(() -> f.await(f.reply.get()!=null && f.reply.get().success() && f.idle(),"offline display fixture "+slot));
        }
        s.thenExecute(f::pages)
                .thenExecute(() -> { f.oldBody=f.c.player; f.oldModel=f.model(f.c,f.a); f.c.disconnect(); });
        f.c.login(s);
        s.thenWaitUntil(() -> f.await(f.idle() && f.c.participant().online(),"reconnected monster online before clock advance"))
                .thenExecute(() -> {
                    f.refresh(); HuntInputFixtures.click(f.oldBody,f.oldModel,InteractionHand.MAIN_HAND);
                    HuntInputFixtures.click(f.c.player,f.oldModel,InteractionHand.MAIN_HAND);
                    test.assertTrue(f.searches().isEmpty(),"Old connection object and ID cannot enter a replacement body");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121)); f.searchClock.addAndGet(3_000_000_000L); f.move(f.a,0);
                    f.prepareFault();
                })
                .thenWaitUntil(() -> f.await(f.ioTask.isDone() && f.idle() && f.c.participant().monsterCooldownNanos()==0,"fault fixture ready"))
                .thenExecute(f::profileFault)
                .thenWaitUntil(() -> f.await(f.session.state() == RoundSession.State.FAILED, "controlled fault isolates"))
                .thenExecute(() -> {
                    f.refresh(); test.assertTrue(f.searches().isEmpty(), "Fault never reports or applies a successful hunt");
                    test.assertValueEqual(f.c.participant().monsterDeploymentSequence(),f.faultSortie,"Fault cannot publish sortie success");
                    test.assertTrue(f.c.player.level()==LobbyWorld.open(f.server).holdingLevel(),"Fault holds the native hunter in camp");
                    test.assertTrue(LobbyInteractions.get(f.server).orElseThrow().projections().view(f.c.player).isEmpty(), "Fault removes actionable models");
                    f.peers.forEach(p -> { if(p.current()!=null) p.disconnect(); });
                    System.out.println("PERSONAL_HUNT_PASS: four native connections + 18 admitted AWAY display fixtures; physical booths/models/pages; three dimensions; independent and shared anchors; cooldown/no queue; double hand/spam; shared budgets; post-commit movement/terrain refunds; disconnect/reconnect and stale connection; death/revival life; other-human kill; fault="+System.getProperty(TestProperties.PERSONAL_HUNT_FAULT,"adapter"));
                }).thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test; final MinecraftServer server;
        final Peer a, b, c, d;
        final List<Peer> peers;
        final AtomicLong clock = new AtomicLong(System.nanoTime()), searchClock = new AtomicLong(1_000_000_000L);
        BlockPos burrowFeet;
        final LinkedBlockingQueue<Runnable> held = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<Runnable> ready = new LinkedBlockingQueue<>();
        final AtomicReference<RoundSession.Reply> reply = new AtomicReference<>();
        final ServerLevel[] levels = new ServerLevel[3]; final Vec3[] anchor = new Vec3[3];
        RoundSession session; PlayerProfiles profiles; RoundWorldBundle worlds;
        boolean hold; String stage; int refunds, oldModel, faultSortie, stageAt, restoringShows; long started; Object originalAttempt, oldAttempt; List<UUID> seatsBefore;
        static final int FIXTURES=21;
        ServerPlayer oldBody;
        java.util.concurrent.CompletableFuture<Void> ioTask;
        Fixture(GameTestHelper test) {
            this.test=test; server=test.getLevel().getServer();
            a=new Peer("HuntA"); b=new Peer("HuntB"); c=new Peer("HuntC"); d=new Peer("HuntD");
            peers=List.of(a,b,c,d);
        }
        void bind() {
            session = service("SESSIONS",RoundSession.class); profiles=service("PROFILES",PlayerProfiles.class);
            set(session,"clock", (MonotonicClock)clock::get);
            // Only the sortie's own write is held for the commit races; a milestone or checkpoint written meanwhile
            // (entering the Nether scores one) must still settle, or the hunt is refused as busy.
            set(session,"callbacks", (java.util.concurrent.Executor)task -> {
                var writing=(dev.rushorrot.core.round.RoundTransition)field(session,"pendingTransition");
                (hold && writing!=null && writing.eventType().equals("MONSTER_DEPLOY") ? held : ready).add(task);
            });
            @SuppressWarnings("unchecked") var listener=(java.util.function.BiConsumer<RoundSnapshot,RoundSnapshot>)field(session,"committedListener");
            session.onCommitted((before,after) -> {
                listener.accept(before,after);
                for (var changed : after.participants().values()) {
                    var prior = before.participants().get(changed.id());
                    if (prior != null && prior.role().isMonster() && changed.role() == ParticipantRole.HUMAN_ACTIVE) {
                        refresh(); int id = model(d, changed.id().equals(a.id()) ? a : c);
                        var said = LobbyInteractions.get(server).orElseThrow().projections().said(d.player, id).orElseThrow();
                        test.assertTrue(said.headline().stream().anyMatch(line -> line.getString().equals("正在复生")),
                                "Committed revival is RESTORING before profile/online admission, never AWAY: " + said);
                        restoringShows++;
                    }
                }
                var p=after.participants().get(c.id()); var old=before.participants().get(c.id());
                if(p!=null && old!=null && old.role()==ParticipantRole.MONSTER_DEPLOYED && p.role()==ParticipantRole.MONSTER_LOBBY && p.monsterCooldownNanos()==0) refunds++;
            });
        }
        void tick() {
            clock.accumulateAndGet(System.nanoTime(), Math::max);
            Runnable task;
            while((task=ready.poll())!=null) task.run();
            if(!hold) while((task=held.poll())!=null) task.run();
            for(var p:peers) p.client.acknowledge();
        }
        void await(boolean ok,String text) {
            if(!Objects.equals(stage,text)) { stage=text; stageAt=server.getTickCount(); System.out.println("PERSONAL_HUNT_STAGE: "+text+"; tick="+server.getTickCount()); }
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            if(!ok && server.getTickCount()-stageAt > 2000) throw new IllegalStateException("Stage timed out: "+text+", searches="+searches().keySet()+", pending="+pending().keySet()+", state="+RoundRuntime.status(server));
            test.assertTrue(ok,text+": "+RoundRuntime.status(server));
        }
        RoundSnapshot round() { return RoundRuntime.snapshot(server).orElseThrow(); }
        void dusk() {
            dev.rushorrot.pact.DuskPactRuntime.tick(server);
            var overworld = worlds.level(Level.OVERWORLD);
            var daylight = overworld.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                    .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
            overworld.clockManager().setTotalTicks(daylight, dev.rushorrot.core.combat.DuskPact.DUSK_TICKS + 5_000);
            dev.rushorrot.pact.DuskPactRuntime.tick(server);
        }
        /** Visible hunt boss bar titles addressed to this peer's UUID, human slots first. */
        @SuppressWarnings("unchecked") List<String> huntBars(Peer p) {
            var binding = ((Map<?,?>)staticField(dev.rushorrot.hunt.HuntBossBars.class,"BINDINGS")).get(server);
            var titles = new ArrayList<String>();
            if (binding == null) return titles;
            var bars = new ArrayList<net.minecraft.server.level.ServerBossEvent>();
            var human = ((Map<UUID,Object>)field(binding,"humans")).get(p.id());
            if (human != null) bars.addAll((List<net.minecraft.server.level.ServerBossEvent>)field(human,"slots"));
            var target = ((Map<UUID,Object>)field(binding,"targets")).get(p.id());
            if (target != null) bars.add((net.minecraft.server.level.ServerBossEvent)field(target,"bar"));
            for (var bar : bars) if (bar.isVisible() && bar.getPlayers().stream().anyMatch(viewer -> viewer.getUUID().equals(p.id())))
                titles.add(bar.getName().getString() + (bar.getProgress() == 0 ? "@0.0" : ""));
            return titles;
        }
        boolean idle() { return !session.mutationPending(); }
        int compassSlot = -1;
        /** Every cave omen packet each peer's connection received, whoever it is bound to, in {@link #peers} order. */
        List<Long> omens = List.of();
        List<Long> omenCounts() { return peers.stream().map(p -> (long) omenPackets(p).size()).toList(); }
        List<net.minecraft.network.protocol.game.ClientboundSoundEntityPacket> omenPackets(Peer p) {
            return p.client.packets(net.minecraft.network.protocol.game.ClientboundSoundEntityPacket.class).stream()
                    .filter(sound -> sound.getSound().value() == net.minecraft.sounds.SoundEvents.AMBIENT_CAVE.value()).toList();
        }
        boolean glint(net.minecraft.world.item.ItemStack stack) {
            return Boolean.TRUE.equals(stack.get(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE));
        }
        /** The world spawn last sent to this peer's client, which is where its compass points. */
        Optional<net.minecraft.core.GlobalPos> spawnSent(Peer p) {
            return p.client.packets(ClientboundSetDefaultSpawnPositionPacket.class).stream().reduce((prev, next) -> next)
                    .map(packet -> packet.respawnData().globalPos());
        }
        net.minecraft.world.item.ItemStack compass(Peer p) {
            var inventory=p.player.getInventory();
            for(int slot=0; slot<inventory.getContainerSize(); slot++)
                if(dev.rushorrot.monster.MonsterItems.matches(p.player,inventory.getItem(slot),dev.rushorrot.hunt.HuntRetracks.PURPOSE)) return inventory.getItem(slot);
            return null;
        }
        void refresh() { LobbyRuntime.tick(server); }
        Object binding() { return ((Map<?,?>)staticField(LobbyRuntime.class,"BINDINGS")).get(server); }
        @SuppressWarnings("unchecked") Map<UUID,Object> searches() { return (Map<UUID,Object>)field(binding(),"searches"); }
        @SuppressWarnings("unchecked") Map<UUID,Object> pending() { return (Map<UUID,Object>)field(binding(),"pending"); }
        void useSearchClock() { set(binding(),"searchClock",(java.util.function.LongSupplier)searchClock::get); }
        void arenas() {
            worlds=service("WORLDS",RoundWorldBundle.class);
            var kinds=List.of(Level.OVERWORLD,Level.NETHER,Level.END);
            for(int i=0;i<3;i++) {
                var level=levels[i]=worlds.level(kinds.get(i));
                level.getGameRules().set(GameRules.SPAWN_MOBS,false,server);
                var center=new BlockPos(worlds.spawn().getX()+256, i==0?220:80,worlds.spawn().getZ()+256);
                anchor[i]=Vec3.atBottomCenterOf(center);
                var ticket=new TicketType(TicketType.NO_TIMEOUT,TicketType.FLAG_LOADING|TicketType.FLAG_SIMULATION|TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
                level.getChunkSource().addTicketWithRadius(ticket,new ChunkPos(center.getX() >> 4, center.getZ() >> 4),7);
                // Isolated fixture arenas only. Production search never generates chunks or terrain.
                for(int x=-67;x<=67;x++) for(int z=-67;z<=67;z++) {
                    var feet=center.offset(x,0,z); level.setBlock(feet.below(),Blocks.STONE.defaultBlockState(),2);
                    for(int y=0;y<3;y++) level.setBlock(feet.above(y),Blocks.AIR.defaultBlockState(),2);
                    level.setBlock(feet.above(3),Blocks.STONE.defaultBlockState(),2);
                }
            }
        }
        boolean arenasTicking() {
            for(int i=0;i<3;i++) for(int x:new int[]{-67,67}) for(int z:new int[]{-67,67})
                if(!levels[i].isPositionEntityTicking(BlockPos.containing(anchor[i]).offset(x,0,z))) return false;
            return true;
        }
        /**
         * The opening natural deaths of C and D each registered one unclaimed floor totem in the End arena. Their entities
         * are removed so that A, later carried to the End, never collects them: a human holding a revival dies into a
         * monster that may only go to the altar, which the hunt steps below cannot use.
         */
        void clearOpeningDrops() {
            var drops = round().looseTotems().values();
            test.assertTrue(drops.size() == 2 && drops.stream().allMatch(t -> t.source() == dev.rushorrot.core.round.LooseTotem.Source.UNCLAIMED)
                    && drops.stream().map(dev.rushorrot.core.round.LooseTotem::victim).collect(java.util.stream.Collectors.toSet()).equals(Set.of(c.id(), d.id())),
                    "Each opening natural death leaves one unclaimed totem: " + drops);
            var floor = levels[2].getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(net.minecraft.world.entity.item.ItemEntity.class),
                    new net.minecraft.world.phys.AABB(BlockPos.containing(anchor[2])).inflate(8),
                    item -> dev.rushorrot.revival.RevivalTotems.is(item.getItem()));
            test.assertValueEqual(floor.size(), 2, "Both opening totems lie where C and D fell");
            floor.forEach(net.minecraft.world.entity.Entity::discard);
            test.assertValueEqual(a.participant().revivalCharges(), 0, "A never stood where they fell");
        }
        void move(Peer p,int dimension) { var pos=anchor[dimension]; p.player.teleportTo(levels[dimension],pos.x,pos.y,pos.z,Set.of(),0,0,true); p.client.acknowledge(); }
        void moveVoid(Peer p,int dimension) { var pos=anchor[dimension].add(1800,80,1800); p.player.teleportTo(levels[dimension],pos.x,pos.y,pos.z,Set.of(),0,0,true); p.client.acknowledge(); }
        void kill(Peer p) { test.assertTrue(p.player.hurtServer(p.player.level(),p.player.damageSources().genericKill(),Float.MAX_VALUE),"Native lethal damage accepted"); }
        boolean lobby(Peer p) {
            var body=p.current(); return idle() && p.participant().role()==ParticipantRole.MONSTER_LOBBY && body!=null && body.isAlive()
                    && body.level()==LobbyWorld.open(server).holdingLevel() && profiles.isReady(p.id(),round());
        }
        boolean deployed(Peer p,int dimension) {
            return idle() && p.participant().role()==ParticipantRole.MONSTER_DEPLOYED && p.player.level()==levels[dimension]
                    && MonsterRoles.isMonster(p.player) && !PlayerProfiles.isLocked(p.player);
        }
        int model(Peer observer,Peer target) { return LobbyInteractions.get(server).orElseThrow().projections().view(observer.player).orElseThrow()
                .entities().stream().filter(s -> s.target().equals(target.id())).findFirst().orElseThrow().entityId(); }
        /** Every courtyard model C's server state counts on was spawned since the client's last level change dropped the rest. */
        boolean campVisible(Peer observer) {
            var packets=observer.client.packets();
            int from=0;
            for(int i=0;i<packets.size();i++) if(packets.get(i) instanceof ClientboundRespawnPacket) from=i+1;
            var spawned=new HashSet<Integer>();
            for(var packet:packets.subList(from,packets.size())) {
                if(packet instanceof ClientboundAddEntityPacket add) spawned.add(add.getId());
                else if(packet instanceof ClientboundRemoveEntitiesPacket removed) for(int id:removed.entityIds()) spawned.remove(Integer.valueOf(id));
            }
            var router=LobbyInteractions.get(server).orElseThrow();
            var view=router.projections().view(observer.player).orElse(null);
            return view!=null && !view.entities().isEmpty() && view.entities().stream().allMatch(m -> spawned.contains(m.entityId()))
                    && router.roleModels().view(observer.player).values().stream().flatMap(List::stream).allMatch(spawned::contains);
        }
        void assertModels() {
            test.assertValueEqual(server.getPlayerList().getPlayerCount(),4,"Projection never enters PlayerList");
            var view=LobbyInteractions.get(server).orElseThrow().projections().view(c.player).orElseThrow();
            for(var model:view.entities()) test.assertTrue(c.player.level().getEntity(model.entityId())==null,"Projection never enters world simulation");
            for(var p:List.of(a,b)) {
                int id=model(c,p);
                test.assertTrue(c.client.packets(ClientboundSetEntityDataPacket.class).stream()
                        .filter(data -> data.id()==id).flatMap(data -> data.packedItems().stream()).anyMatch(data -> data.value() instanceof net.minecraft.world.item.component.ResolvableProfile profile
                                && profile.partialProfile().equals(p.player.getGameProfile())),"Full original authenticated profile reaches mannequin");
            }
            test.assertTrue(ProtectionRuntime.protectedEntity(c.player),"Model inputs execute with production protection");
            // The plaque: the name and stars from afar; close by only the biome, coloured by its dimension, never the dimension's name.
            var router=LobbyInteractions.get(server).orElseThrow();
            for(var p:List.of(a,b)) {
                var said=router.projections().said(c.player,model(c,p)).orElseThrow();
                test.assertTrue(said.headline().getFirst().getString().contains(p.player.getGameProfile().name()),"The name heads the plaque: "+said);
                test.assertValueEqual(said.headline().get(1).getString(),stars(p),"The stars under the name");
                var biome=said.details().getFirst().phrases().getFirst();
                var colour=p==a?net.minecraft.ChatFormatting.GREEN:net.minecraft.ChatFormatting.RED;
                test.assertValueEqual(biome.getStyle().getColor(),net.minecraft.network.chat.TextColor.fromLegacyFormat(colour),"The biome in its dimension's colour: "+biome);
                test.assertFalse(biome.getString().contains("主世界")||biome.getString().contains("下界 ·")||biome.getString().contains(" · "),"No dimension name: "+biome.getString());
            }
        }
        /** The target's current bounty stars as the hunt bar shows them. */
        String stars(Peer target) {
            var round=session.view().orElseThrow();
            return dev.rushorrot.core.round.Bounty.starText(dev.rushorrot.core.round.Bounty.standing(round.rules(), round.participants(), target.id()).stars());
        }
        void assertAway() {
            int id=model(c,a);
            var said=LobbyInteractions.get(server).orElseThrow().projections().said(c.player,id).orElseThrow();
            test.assertTrue(said.headline().stream().anyMatch(line -> line.getString().equals("离线")),"Disconnected human retains an away display: "+said);
        }
        void commitRace(GameTestSequence s,boolean terrain) {
            var baseline=new int[2]; var found=new Vec3[1];
            s.thenExecute(() -> { move(a,0); useSearchClock(); searchClock.addAndGet(3_000_000_000L); hold=true; baseline[0]=refunds; baseline[1]=c.participant().monsterDeploymentSequence(); c.hunt(a); })
                    .thenWaitUntil(() -> await(pending().containsKey(c.id()) && !held.isEmpty(),"SQLite submitted before "+(terrain?"terrain":"movement")+" race"))
                    .thenExecute(() -> {
                        var attempt=pending().get(c.id()); var search=(dev.rushorrot.hunt.SafeDeployment.Search)field(attempt,"search"); found[0]=search.result().position();
                        test.assertTrue(c.player.level()==LobbyWorld.open(server).holdingLevel(),"No teleport before real SQLite callback");
                        if(terrain) levels[0].setBlock(BlockPos.containing(found[0]).below(),Blocks.AIR.defaultBlockState(),2);
                        else { a.player.teleportTo(levels[0],found[0].x,found[0].y,found[0].z,Set.of(),0,0,true); a.client.acknowledge(); }
                        hold=false;
                    })
                    .thenWaitUntil(() -> await(deployed(c,0),"compensated and revalidated "+(terrain?"terrain":"movement")+" race"))
                    .thenExecute(() -> {
                        test.assertValueEqual(refunds,baseline[0]+1,"Changed condition triggers one durable compensation");
                        test.assertValueEqual(c.participant().monsterDeploymentSequence(),baseline[1]+2,"Compensated sortie is never reused");
                        double distance=c.player.position().subtract(a.player.position()).horizontalDistance();
                        test.assertTrue(distance>=8 && distance<=dev.rushorrot.hunt.SafeDeployment.MAX_PATH+4,"New result respects current target distance");
                        if(terrain) levels[0].setBlock(BlockPos.containing(found[0]).below(),Blocks.STONE.defaultBlockState(),2);
                        kill(c);
                    }).thenWaitUntil(() -> await(lobby(c),"race defeat back in camp"))
                    .thenExecute(() -> { c.player=c.current(); clock.addAndGet(TimeUnit.SECONDS.toNanos(121)); })
                    .thenWaitUntil(() -> await(idle() && c.participant().monsterCooldownNanos()==0,"race cooldown elapsed"));
        }
        void pages() {
            refresh(); var projections=LobbyInteractions.get(server).orElseThrow().projections();
            var beforeC=projections.view(c.player).orElseThrow(); var beforeD=projections.view(d.player).orElseThrow();
            test.assertValueEqual(beforeC.pages(),2,"Production roster has two pages without a participant cap");
            // The fallen humans' seats are reused or dropped once their models fade; none lingers as a stale hole.
            var seats=LobbyRuntime.courtyardOrder(server);
            test.assertTrue(seats.stream().allMatch(id -> round().participants().get(id).role()==ParticipantRole.HUMAN_ACTIVE),"Every seat holds a human");
            test.assertValueEqual(seats.size(),seatsBefore.size()+Fixture.FIXTURES,"Faded seats were dropped; fixtures only append");
            for(int i=0;i<seatsBefore.size();i++) test.assertValueEqual(seats.get(i),seatsBefore.get(i),"A seated human keeps seat "+i);
            oldModel=model(c,a);
            HuntInputFixtures.role(c.player,"next"); c.client.acknowledge();
            var next=projections.view(c.player).orElseThrow();
            test.assertValueEqual(next.page(),1,"Actual protected paging facility changes own page");
            test.assertValueEqual(projections.view(d.player).orElseThrow(),beforeD,"Another observer retains page, generation and IDs");
            HuntInputFixtures.click(c.player,oldModel,InteractionHand.MAIN_HAND);
            test.assertTrue(searches().isEmpty(),"Old page cannot select replacement model");
            HuntInputFixtures.role(c.player,"previous"); c.client.acknowledge();
            test.assertValueEqual(projections.view(c.player).orElseThrow().page(),0,"Previous facility restores own page");
            test.assertTrue(model(c,a)!=oldModel,"Returning page uses fresh entity IDs");
            test.assertValueEqual(server.getPlayerList().getPlayerCount(),4,"Offline fixture candidates never count as native connections");
        }
        void prepareFault() {
            // The faulted round itself is inspected afterwards: keep it, as an owner who turned the automatic void off would.
            System.setProperty(dev.rushorrot.RushOrRotProperties.RECOVERY_AUTO_VOID,"false");
            if(!System.getProperty(TestProperties.PERSONAL_HUNT_FAULT,"adapter").equals("storage")) { ioTask=java.util.concurrent.CompletableFuture.completedFuture(null); return; }
            var database=server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE);
            ioTask=java.util.concurrent.CompletableFuture.runAsync(() -> {
                try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+database);var sql=connection.createStatement()) {
                    sql.execute("CREATE TRIGGER fail_personal_hunt BEFORE INSERT ON store_events WHEN NEW.event_type='MONSTER_DEPLOY' BEGIN SELECT RAISE(ABORT,'controlled personal hunt storage failure'); END");
                } catch(java.sql.SQLException error) { throw new IllegalStateException(error); }
            });
        }
        void profileFault() {
            ioTask.join(); faultSortie=c.participant().monsterDeploymentSequence();
            if(System.getProperty(TestProperties.PERSONAL_HUNT_FAULT,"adapter").equals("storage")) c.hunt(a);
            else session.adapterFailure("personal hunt controlled world/profile adapter failure",new IllegalStateException("test adapter fault, not physical media failure"));
        }
        <T>T service(String name,Class<T> type) { return type.cast(((Map<?,?>)staticField(RoundRuntime.class,name)).get(server)); }
        static Object staticField(Class<?> type,String name) { try { var f=type.getDeclaredField(name);f.setAccessible(true);return f.get(null); } catch(ReflectiveOperationException e) {throw new IllegalStateException(e);} }
        static Object field(Object object,String name) { try { var f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object); } catch(ReflectiveOperationException e) {throw new IllegalStateException(e);} }
        static void set(Object object,String name,Object value) { try { var f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value); } catch(ReflectiveOperationException e) {throw new IllegalStateException(e);} }
        final class Peer {
            final TestClient client; ServerPlayer player;
            Peer(String name) { client=new TestClient(server,new GameProfile(UUID.randomUUID(),name)); }
            UUID id() { return client.id(); } Participant participant() { return round().participants().get(id()); }
            ServerPlayer current() { return server.getPlayerList().getPlayer(id()); }
            void login(GameTestSequence s) {
                s.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(),"native login "+client.name()))
                        .thenExecute(() -> { player=client.player(); client.acknowledge(); })
                        .thenWaitUntil(() -> await(profiles.isReady(id(),round()),"profile ready "+client.name()));
            }
            void role(String role) { HuntInputFixtures.role(player,role); client.acknowledge(); }
            void hunt(Peer target) { HuntInputFixtures.hunt(client,target.id()); client.acknowledge(); }
            void watch(Peer target) { HuntInputFixtures.watch(client,target.id()); client.acknowledge(); }
            void input(Input keys) { player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(keys)); client.acknowledge(); }
            void disconnect() { client.disconnect(Component.literal("personal hunt reconnect fixture")); player=null; }
        }
    }
}
