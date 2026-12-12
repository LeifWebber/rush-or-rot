package dev.rushorrot.gametest;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.observe.Observation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.core.Direction;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;

/** Administrator exits: permissions, profile archives, no observation, the last eligible exit and a complete rotation. */
public final class ParticipationExitGameTest {
    @GameTest(maxTicks = 60000)
    public void durableExitsSealTheBodyAndNeverGrantObservation(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.PARTICIPATION_EXIT)) { test.succeed(); return; }
        var f = new HumanEntryGameTest.Fixture(test); var c = f.new Peer("CampHumanC");
        var arrow = new Arrow[1]; var archive = new Path[1]; var sealed = new byte[1][];
        test.onEachTick(f::drain);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent()
                && !((RoundSession) f.service("SESSIONS")).mutationPending(), "Participation exits camp ready"))
                .thenExecute(() -> { f.bind(); f.callbacks(); });
        f.a.login(sequence); f.b.login(sequence); c.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.idle(), "All profiles ready"))
                .thenExecute(() -> {
                    var reader = f.server.createCommandSourceStack().withPermission(LevelBasedPermissionSet.forLevel(PermissionLevel.GAMEMASTERS));
                    execute(reader, "ror admin status");
                    try {
                        reader.getServer().getCommands().getDispatcher().execute("ror admin disqualify CampHumanA 越权", reader);
                        throw new IllegalStateException("OP 2 must not disqualify");
                    } catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { /* Native permission denial. */ }
                    packet(f.b.player, "ror admin disqualify CampHumanA 越权");
                    var before = f.round().participants().get(f.a.profile.id());
                    test.assertTrue(before == null || !before.role().isExcluded(), "Non-admin cannot disqualify others");
                    f.place(f.a, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.idle(), "First ready"))
                .thenExecute(() -> f.place(f.b, Landing.RESTORE_READY))
                .thenWaitUntil(() -> f.await(f.ready(f.b) && f.idle(), "Second ready"))
                .thenExecute(() -> f.place(c, Landing.RESTORE_READY))
                .thenWaitUntil(() -> f.await(f.ready(c) && f.idle(), "Third ready"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().onlineHumans() == 3 && !PlayerProfiles.isLocked(f.a.player)
                        && !PlayerProfiles.isLocked(f.b.player) && !PlayerProfiles.isLocked(c.player) && f.idle(), "Three humans admitted"))
                .thenExecute(() -> {
                    f.a.player.getInventory().setItem(4, new ItemStack(Items.DIAMOND, 7));
                    f.a.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
                    f.a.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
                    // Players have no self-service exit: sneak + swap is just the vanilla hand swap.
                    swap(f.a.player, true);
                    test.assertTrue(f.a.player.getMainHandItem().is(Items.SHIELD) && f.a.player.getOffhandItem().is(Items.IRON_SWORD)
                            && !ButtonMenu.isMenu(f.a.player), "Sneak + swap keeps vanilla hand swapping and opens nothing");
                    sneak(f.a.player, false);
                    arrow[0] = new Arrow(f.a.player.level(), f.a.player, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
                    test.assertTrue(CombatRuntime.originOf(arrow[0]).isPresent(), "Real human arrow origin");
                    execute(f.server.createCommandSourceStack(), "ror admin withdraw CampHumanA 现实有事");
                    test.assertTrue(f.session.participationExitReserved(f.a.profile.id()), "Pending exit seals input before SQLite callback");
                    f.a.assertFrozen();
                })
                .thenWaitUntil(() -> f.await(role(f, f.a.profile.id()) == ParticipantRole.WITHDRAWN
                        && PlayerProfiles.canMoveInLobby(f.a.player) && f.idle(), "Withdrawal returns an empty body to the camp"))
                .thenExecute(() -> {
                    test.assertTrue(f.a.player.getInventory().getItem(4).isEmpty(), "Competition equipment is sealed");
                    test.assertValueEqual(f.round().onlineHumans(), 2L, "Excluded players are not surviving humans");
                    test.assertValueEqual(f.round().participants().get(f.a.profile.id()).lifeSequence(), 1, "No artificial death or new life");
                    test.assertFalse(f.round().timingUncertain(), "Withdrawal is not a sanction");
                    var source = f.b.player.damageSources().arrow(arrow[0], f.a.player);
                    test.assertTrue(MonsterCombatRuntime.rejectDamage(f.b.player, source), "Old arrow loses permission");
                    test.assertFalse(f.b.player.hurtServer(f.b.player.level(), source, 4), "Native delayed damage is rejected");
                    test.assertFalse(PlayerProfiles.isAdministrativeSpectator(f.a.player) || f.a.player.isSpectator(), "Withdrawal never grants free flight");
                    f.a.player.connection.handleTeleportToEntityPacket(new net.minecraft.network.protocol.game.ServerboundTeleportToEntityPacket(f.b.profile.id()));
                    test.assertTrue(LobbyWorld.isLobby(f.a.player.level()), "A camp body cannot use the vanilla spectator teleport");
                    test.assertTrue(f.a.player.getInventory().isEmpty(), "An excluded body holds nothing, no spyglass either");
                    test.assertValueEqual(Observation.refusal(f.a.player), "阵亡化身怪物后才能观战", "Excluded players cannot ride a camera");
                    test.assertValueEqual(execute(f.server.createCommandSourceStack(), "gamemode spectator CampHumanA"), 0, "A withdrawn player is refused free flight");
                    archive[0] = f.server.getWorldPath(LevelResource.ROOT).resolve("rush_or_rot/profiles/" + f.a.profile.id()
                            + "/archives/exit-" + f.round().roundId() + ".bin");
                    try { sealed[0] = Files.readAllBytes(archive[0]); } catch (Exception e) { throw new IllegalStateException(e); }
                    f.b.disconnect();
                })
                .thenWaitUntil(() -> f.await(f.idle() && !f.round().participants().get(f.b.profile.id()).online(), "Offline target reconciled"))
                .thenExecute(() -> execute(f.server.createCommandSourceStack(), "ror admin disqualify " + f.b.profile.id() + " 查实作弊"))
                .thenWaitUntil(() -> f.await(role(f, f.b.profile.id()) == ParticipantRole.DISQUALIFIED && f.idle(), "Offline sanction committed"));
        f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.b.player.gameMode() == GameType.ADVENTURE && PlayerProfiles.canMoveInLobby(f.b.player) && f.idle(), "Sanctioned reconnect stays in lobby"))
                .thenExecute(() -> { test.assertTrue(f.round().timingUncertain(), "Sanction marks round for review"); f.place(f.b, Landing.RESTORE_READY); })
                .thenIdle(3)
                // Admin transitions refuse while any write or event is pending, the session's own checkpoint included;
                // the next step runs in this same tick, so the session is still idle when the sanction arrives.
                .thenWaitUntil(() -> f.await(CampTransferFixtures.actionsReady(f.session), "Session idle before the follow-up sanction"))
                .thenExecute(() -> {
                    test.assertTrue(role(f, f.b.profile.id()) == ParticipantRole.DISQUALIFIED && !f.ready(f.b), "Assembly cannot restore eligibility");
                    test.assertFalse(dev.rushorrot.lobby.HumanEntry.midroundAvailable(f.b.player), "Mid-round circle cannot restore eligibility");
                    test.assertValueEqual(execute(f.server.createCommandSourceStack(), "gamemode spectator CampHumanB"), 0, "Sanctioned players are refused free flight");
                    test.assertFalse(PlayerProfiles.isAdministrativeSpectator(f.b.player), "No free spectator was granted");
                    execute(f.server.createCommandSourceStack(), "ror admin disqualify CampHumanA 退赛后追加处罚");
                })
                .thenWaitUntil(() -> f.await(role(f, f.a.profile.id()) == ParticipantRole.DISQUALIFIED
                        && PlayerProfiles.canMoveInLobby(f.a.player) && f.idle(), "Sanction upgrades withdrawal"))
                .thenExecute(() -> {
                    try { test.assertTrue(java.util.Arrays.equals(sealed[0], Files.readAllBytes(archive[0])), "First equipment archive is immutable"); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                    // C, alive, is now the last eligible human: disqualifying her leaves the round nobody to race.
                    c.player.getInventory().setItem(4, new ItemStack(Items.DIAMOND, 5));
                    execute(f.server.createCommandSourceStack(), "ror admin disqualify CampHumanC 最后一名参赛者被取消资格");
                })
                .thenWaitUntil(() -> {
                    var current = f.server.getPlayerList().getPlayer(c.profile.id());
                    if (current != null) c.player = current;
                    f.await(role(f, c.profile.id()) == ParticipantRole.DISQUALIFIED && c.player.isAlive()
                            && LobbyWorld.isLobby(c.player.level()) && f.idle(), "Last eligible human returns to camp");
                })
                .thenExecute(() -> {
                    test.assertTrue(f.round().phase() == RoundPhase.SETTLING && f.round().result().reason().equals("NO_ELIGIBLE_PARTICIPANTS"), "Last eligible human exit settles the round");
                    test.assertValueEqual(f.round().participants().get(c.profile.id()).lifeSequence(), 1, "No artificial death or new life");
                    test.assertFalse(c.player.getInventory().contains(stack -> stack.is(Items.DIAMOND)), "The last competitor's equipment is sealed too");
                    test.assertFalse(PlayerProfiles.isAdministrativeSpectator(c.player) || c.player.isSpectator(), "Disqualification never grants free flight");
                    f.clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(f.round().rules().failureDisplayMillis() + 1000));
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 2 && f.round().phase() == RoundPhase.WAITING
                        && PlayerProfiles.canMoveInLobby(f.a.player) && PlayerProfiles.canMoveInLobby(f.b.player)
                        && PlayerProfiles.canMoveInLobby(c.player), "Next round restores eligibility"))
                .thenExecute(() -> f.place(f.a, Landing.RESTORE_READY))
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.idle(), "Formerly excluded player can prepare next round"))
                .thenExecute(() -> { f.a.disconnect(); f.b.disconnect(); c.disconnect(); }).thenSucceed();
    }
    private static void swap(net.minecraft.server.level.ServerPlayer player, boolean sneaking) {
        sneak(player, sneaking);
        player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                player.blockPosition(), Direction.DOWN, 0));
    }
    private static void sneak(net.minecraft.server.level.ServerPlayer player, boolean sneaking) {
        player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, sneaking, false)));
    }
    private static ParticipantRole role(HumanEntryGameTest.Fixture f, java.util.UUID id) { return f.round().participants().get(id).role(); }
    private static void packet(net.minecraft.server.level.ServerPlayer player, String command) {
        player.connection.handleChatCommand(new ServerboundChatCommandPacket(command));
    }
    private static int execute(CommandSourceStack source, String command) {
        try { return source.getServer().getCommands().getDispatcher().execute(command, source); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
}
