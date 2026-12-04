package dev.hardrush.gametest;

import static dev.hardrush.gametest.WorkshopGameTest.enter;
import static dev.hardrush.gametest.WorkshopGameTest.packet;
import static dev.hardrush.gametest.WorkshopGameTest.tables;
import static dev.hardrush.gametest.WorkshopGameTest.workshop;

import dev.hardrush.book.WrittenBookPort;
import dev.hardrush.core.lobby.plan.Landing;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.lobby.pack.LobbyAdmin;
import dev.hardrush.lobby.workshop.Toolkit;
import dev.hardrush.lobby.workshop.WorkshopTable;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.world.LobbyDimension;
import dev.hardrush.world.LobbyWorld;
import java.util.concurrent.TimeUnit;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

/**
 * A round ending and the next one starting leave the builders in their drafts (issue 150). The camp body a builder
 * left behind stays in the round it entered from; leaving the draft afterwards gives back the next round's camp body,
 * in the camp that is live then, exactly as the bodies that stood in camp through the rotation got it.
 *
 * <p>Twice: A (an operator) builds through the end of round 1 while a new lobby pack is switched in, and walks out; B (a
 * builder without any operator level) builds through the end of round 2, which A played, and disconnects from the
 * draft. Starts with round 1 settling (nobody is left in it), A and B in camp, both builders.
 */
final class WorkshopRotationSteps {
    private WorkshopRotationSteps() {}

    private static final class State {
        ResourceKey<Level> oldLobby;
        ResourceKey<Level> draft;
    }

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        sequence.thenWaitUntil(() -> f.await(!LobbyAdmin.library(f.server).loading(), "Pack library listed"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.round().sequence(), 1L, "Still the first round");
                    // Something picked up in camp and something in the ender chest: both belong to round 1.
                    f.a.player.getInventory().setItem(5, new ItemStack(Items.PAPER, 7));
                    f.a.player.getEnderChestInventory().setItem(3, new ItemStack(Items.EMERALD, 4));
                    enter(test, f, "draft1");
                    packet(f.a.player, "give @s diamond_block 64");
                    s.draft = f.a.player.level().dimension();
                    s.oldLobby = LobbyWorld.open(f.server).key();
                    // The next round also brings a new camp: a published pack waits for the switch.
                    var pack = LobbyAdmin.library(f.server).packs().stream().filter(LobbyAdmin.PackSummary::installable).findFirst();
                    test.assertTrue(pack.isPresent(), "The library holds an installable pack: " + LobbyAdmin.library(f.server).packs());
                    var install = LobbyAdmin.install(f.server, pack.get().file(), null);
                    test.assertTrue(install.accepted(), install.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).map(LobbyAdmin.Progress::waitingForSwitch).orElse(false),
                        "The new lobby is built and waits for the next round"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.a.player.getInventory().countItem(Items.DIAMOND_BLOCK), 64, "Creative items in the draft");
                    // B's withdrawal left round 1 without anybody: it is settling as failed, on the fixture's frozen clock.
                    test.assertTrue(f.round().phase() == RoundPhase.SETTLING && f.round().result() != null, "Round 1 is settling: " + f.round().phase());
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(31));
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 2 && PlayerProfiles.canMoveInLobby(f.b.player)
                        && f.profiles.isReady(f.b.profile.id(), f.round()) && LobbyAdmin.progress(f.server).isEmpty()
                        && !LobbyWorld.open(f.server).key().equals(s.oldLobby) && f.idle(), "Round 2 in a new camp, B reset in it"))
                .thenIdle(5)
                .thenExecute(() -> {
                    stillBuilding(test, f.a.player, s.draft, "Through the end of a round and a new camp");
                    test.assertFalse(f.profiles.isReady(f.a.profile.id(), f.round()), "The builder's camp body is still round 1's");
                    test.assertTrue(f.profiles.settled(f.a.profile.id(), f.round()), "…which holds nothing of round 2 up");
                    test.assertTrue(f.profiles.readyForFullCheckpoint(f.round()), "…its full checkpoints included");
                    test.assertTrue(LobbyWorld.isLobby((ServerLevel) f.b.player.level())
                            && f.b.player.level().dimension().equals(LobbyWorld.open(f.server).key()), "Whoever stood in camp moved to the new one");
                    packet(f.a.player, "give @s gold_block 3");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertValueEqual(f.a.player.getInventory().countItem(Items.GOLD_BLOCK), 3, "The builder goes on building in round 2");
                    workshop(f).leave(f.a.player, null);
                    test.assertTrue(f.a.player.level().dimension().equals(LobbyWorld.open(f.server).key()), "Leaving lands in the new camp");
                    test.assertValueEqual(creative(f.a.player), 0, "…without anything made in the draft");
                })
                .thenWaitUntil(() -> f.await(PlayerProfiles.canMoveInLobby(f.a.player) && f.profiles.isReady(f.a.profile.id(), f.round())
                        && tables(f.a.player) == 1, "The builder back in camp takes the step to round 2"))
                .thenExecute(() -> {
                    campBodyOfANewRound(test, f.a.player, "A after round 1");
                    test.assertTrue(f.a.player.level().dimension().equals(LobbyWorld.open(f.server).key()), "Still in the new camp");
                })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Round 2's worlds are ready"))
                // Round 2: A plays, B builds.
                .thenExecute(() -> {
                    var refusal = workshop(f).enter(f.b.player, "draft1");
                    test.assertTrue(refusal.isEmpty(), "B enters the draft in round 2: " + refusal.orElse(""));
                    f.b.acknowledge();
                    packet(f.b.player, "give @s diamond_block 64");
                    f.place(f.a, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.idle(), "The body back from two rounds of building prepares"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && !PlayerProfiles.isLocked(f.a.player) && f.idle(),
                        "…and enters round 2"))
                .thenExecute(() -> {
                    test.assertValueEqual(tables(f.a.player), 0, "No workshop table in the round");
                    // The unfinished round's settlement takes back every body the round holds, then rotates.
                    f.reply.set(null);
                    f.session.adminAbort("fixture", "第二次换轮", f.reply::set);
                })
                .thenWaitUntil(() -> f.await(f.reply.get() != null && f.reply.get().success() && f.idle(), "Round 2 aborted"))
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.building(f.b.player), "The settlement of an unfinished round leaves the builder in the draft");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(31));
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 3 && PlayerProfiles.canMoveInLobby(f.a.player)
                        && f.profiles.isReady(f.a.profile.id(), f.round()) && f.idle(), "Round 3, A back in camp"))
                .thenIdle(5)
                .thenExecute(() -> {
                    stillBuilding(test, f.b.player, s.draft, "A builder without operator level, through the end of a round somebody played");
                    test.assertTrue(f.b.player.permissions() instanceof dev.hardrush.permission.WorkshopGrant, "…still holding the draft's command levels");
                    // The connection drops in the draft, rounds after the camp body was left behind.
                    f.b.disconnect();
                });
        f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.profiles.isReady(f.b.profile.id(), f.round()) && tables(f.b.player) == 1,
                        "The builder who disconnected in the draft is back in camp, in round 3"))
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.isLobby((ServerLevel) f.b.player.level()), "In camp");
                    test.assertFalse(PlayerProfiles.building(f.b.player), "…not building");
                    campBodyOfANewRound(test, f.b.player, "B after round 2");
                });
    }

    private static void stillBuilding(GameTestHelper test, ServerPlayer player, ResourceKey<Level> draft, String what) {
        test.assertTrue(PlayerProfiles.building(player) && !PlayerProfiles.sealed(player), what + ": still building");
        test.assertTrue(LobbyDimension.isWorkshop((ServerLevel) player.level()) && player.level().dimension().equals(draft), what + ": in the same draft");
        test.assertValueEqual(player.gameMode.getGameModeForPlayer(), GameType.CREATIVE, what + ": in creative");
        test.assertTrue(player.getAbilities().mayfly, what + ": able to fly");
        var inventory = player.getInventory();
        test.assertValueEqual(inventory.countItem(Items.DIAMOND_BLOCK), 64, what + ": the creative inventory is untouched");
        test.assertTrue(Toolkit.kind(inventory.getItem(Toolkit.TOOLBOX_SLOT)).orElse("").equals("toolbox")
                && Toolkit.kind(inventory.getItem(Toolkit.CHECKLIST_SLOT)).orElse("").equals("checklist")
                && Toolkit.kind(inventory.getItem(Toolkit.WAND_SLOT)).orElse("").equals("wand"), what + ": the tools are in place");
    }

    /** Stacks that only a draft hands out. */
    private static int creative(ServerPlayer player) {
        var inventory = player.getInventory();
        int found = inventory.countItem(Items.DIAMOND_BLOCK) + inventory.countItem(Items.GOLD_BLOCK);
        for (int i = 0; i < inventory.getContainerSize(); i++) if (Toolkit.kind(inventory.getItem(i)).isPresent()) found++;
        return found;
    }

    /**
     * What a camp body is once a round changed: the reset body of the new round, holding nothing but what the camp
     * itself hands out. What it held in the camp of the round before was sealed with that round, as for everybody.
     */
    private static void campBodyOfANewRound(GameTestHelper test, ServerPlayer player, String what) {
        test.assertValueEqual(creative(player), 0, what + ": nothing from the draft");
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            test.assertTrue(stack.isEmpty() || WorkshopTable.is(stack) || WrittenBookPort.isHistoryBook(stack),
                    what + ": slot " + i + " holds only what the camp hands out: " + stack);
        }
        test.assertTrue(player.getEnderChestInventory().isEmpty(), what + ": a new round's ender chest");
        test.assertValueEqual(player.experienceLevel, 0, what + ": no experience");
        test.assertValueEqual(player.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, what + ": adventure mode");
        test.assertFalse(player.getAbilities().mayfly || player.getAbilities().flying || player.getAbilities().instabuild, what + ": no creative abilities");
        test.assertTrue(PlayerProfiles.canMoveInLobby(player) && PlayerProfiles.isLocked(player), what + ": an ordinary camp body");
    }
}
