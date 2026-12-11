package dev.rushorrot.revival;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.core.api.BookPort;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.HistoryBookGameTest;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** Issue 16: a revival never brings back an automatic report a newer one replaced; each player keeps one. */
public final class RevivalReportGameTest {
    /**
     * The first life carried round 1's report when a monster player killed it, so its kept belongings hold that report;
     * in camp the player got round 2's. The revived body holds round 2's only, and every desk copy.
     */
    @GameTest(maxTicks = 24000)
    public void revivalKeepsOnlyTheNewestAutomaticReport(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var bundle = RoundWorldBundle.open(server, RoundEngine.create(UUID.randomUUID(), 1, 12345, RulesConfig.defaults(), () -> 0).committed());
        var round = new Object() { RoundSnapshot now, camp, revived; };
        var position = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 3, 2)));
        test.getLevel().setBlockAndUpdate(BlockPos.containing(position).below(), Blocks.STONE.defaultBlockState());
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT).resolve("rush_or_rot/profile-tests/" + UUID.randomUUID()),
                test::getLevel, () -> position);
        var client = new TestClient(server, new GameProfile(UUID.randomUUID(), "HRReportRevive")).viewDistance(2);
        var registries = server.registryAccess();
        var older = report(1, BookPort.Copy.AUTOMATIC, registries);
        var newer = report(2, BookPort.Copy.AUTOMATIC, registries);
        var desk = report(1, BookPort.Copy.MANUAL, registries);
        var closed = new CompletableFuture<?>[1];
        TestTeardown.atEnd(test, () -> {
            client.close();
            try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
            if (closed[0] == null) bundle.saveAndClose();
        });
        Runnable ready = () -> {
            pace();
            test.assertTrue(profiles.isReady(client.id(), round.now), "Profile verified: " + profiles.failure(client.id()));
        };
        test.startSequence().thenWaitUntil(() -> {
            bundle.tick();
            if (bundle.failure().isPresent()) throw new IllegalStateException(bundle.failure().orElseThrow());
            pace();
            test.assertTrue(bundle.ready(), "The round worlds are prepared");
        }).thenExecute(() -> {
            client.place(test.getLevel());
            var id = UUID.randomUUID();
            round.now = round(client, id, ParticipantRole.HUMAN_ACTIVE, 1);
            round.camp = round(client, id, ParticipantRole.MONSTER_LOBBY, 1);
            round.revived = round(client, id, ParticipantRole.HUMAN_ACTIVE, 2);
            profiles.onLogin(client.player());
            profiles.tick(round.now);
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(profiles.admit(client.player(), round.now, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The first life enters: " + profiles.failure(client.id()));
            var inventory = client.player().getInventory();
            for (int slot = 0; slot < 36; slot++) inventory.setItem(slot, ItemStack.EMPTY);
            inventory.setItem(4, older.copy());
            inventory.setItem(5, desk.copy());
            test.assertTrue(profiles.keepBelongings(client.player(), round.now.roundId(), 1), "The carried report is kept for the next life");
            round.now = round.camp;
            test.assertTrue(profiles.enterMonsterLobby(client.player(), round.camp), "A camp monster: " + profiles.failure(client.id()));
        }).thenWaitUntil(ready).thenExecute(() -> {
            // The camp's automatic delivery of round 2's report.
            var inventory = client.player().getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                if (WrittenBookPort.isAutomaticReport(inventory.getItem(slot))) inventory.setItem(slot, ItemStack.EMPTY);
            }
            inventory.setItem(inventory.getFreeSlot(), newer.copy());
            round.now = round.revived;
            test.assertTrue(profiles.revive(client.player(), round.revived, bundle.level(Level.OVERWORLD), Vec3.atBottomCenterOf(bundle.spawn())),
                    "The body revives: " + profiles.failure(client.id()));
            var player = client.player();
            test.assertValueEqual(count(player, WrittenBookPort::isAutomaticReport), 1, "One automatic report after the revival");
            test.assertTrue(count(player, stack -> ItemStack.matches(stack, newer)) == 1, "And it is round 2's");
            test.assertValueEqual(count(player, stack -> ItemStack.matches(stack, older)), 0, "Round 1's report stays replaced");
            test.assertTrue(count(player, stack -> ItemStack.matches(stack, desk)) >= 1, "The desk copy comes back with the belongings");
            client.close();
            closed[0] = bundle.saveAndClose().toCompletableFuture();
        }).thenWaitUntil(() -> {
            bundle.tick();
            if (closed[0].isCompletedExceptionally()) closed[0].join();
            pace();
            test.assertTrue(closed[0].isDone(), "The disposable round closes");
        }).thenSucceed();
    }

    private static ItemStack report(long sequence, BookPort.Copy copy, net.minecraft.core.HolderLookup.Provider registries) {
        var book = HistoryBookGameTest.simpleBook(UUID.randomUUID(), sequence, 1, "第 " + sequence + " 轮战报", "战报");
        var item = WrittenBookPort.createItem(new OperationTag(book.roundId(), UUID.randomUUID(), 1), book, copy, registries);
        if (!item.is(Items.WRITTEN_BOOK) || item.get(DataComponents.CUSTOM_DATA) == null) throw new IllegalStateException("Not a report");
        return item;
    }

    private static int count(ServerPlayer player, java.util.function.Predicate<ItemStack> matching) {
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) if (matching.test(player.getInventory().getItem(slot))) count++;
        return count;
    }

    /** Gives native asynchronous chunk and region IO time between accelerated GameTest ticks. */
    private static void pace() {
        try { Thread.sleep(4); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }

    private static RoundSnapshot round(TestClient client, UUID id, ParticipantRole role, int life) {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(client.id(), new Participant(client.id(), client.name(), role, true, false, 0, 0, life, 0, MonsterRole.ZOMBIE,
                MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, HumanThreat.NONE, Map.of(), WitchRecord.NONE,
                Sortie.NONE, false, Trophies.NONE));
        return new RoundSnapshot(id, 1, 12345, 1, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0, players, false, false, null);
    }
}
