package dev.rushorrot.revival;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.ProfileTagged;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** What an altar revival finds no room for in its body is never lost to a disconnect before that body is saved (#112). */
public final class RevivalSpilloverGameTest {
    /** How the revived body is taken from its landing in the very tick it revives, before its snapshot is written. */
    private enum Interruption {
        /** The player leaves and comes back: the write's callback belongs to a profile entry that no longer exists. */
        DISCONNECT,
        /** A failed or rechecking session pulls the body back to camp: the callback still belongs to its entry. */
        CAMP_RETURN
    }

    @GameTest(maxTicks = 24000)
    public void spilloverLandsOnceWhenTheBodyLeavesBeforeItsWrite(GameTestHelper test) { run(test, Interruption.DISCONNECT); }

    @GameTest(maxTicks = 24000)
    public void spilloverNeverLandsInCampWhenTheBodyIsPulledBackBeforeItsWrite(GameTestHelper test) { run(test, Interruption.CAMP_RETURN); }

    /**
     * The real profile service and round worlds. The previous life kept a full backpack, so the revival's heads and
     * carried supplies spill over; {@code interruption} takes the body away before its snapshot is written. Nothing is
     * set down until the life resumes at its landing, then exactly once, and a later resumption from the same sealed
     * suspension (a restart whose vanilla file predates the admission) does not set them down again.
     */
    private static void run(GameTestHelper test, Interruption interruption) {
        var server = test.getLevel().getServer();
        var bundle = RoundWorldBundle.open(server, RoundEngine.create(UUID.randomUUID(), 1, 12345, RulesConfig.defaults(), () -> 0).committed());
        var round = new Object() { RoundSnapshot now, camp, revived; };
        var position = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 3, 2)));
        test.getLevel().setBlockAndUpdate(BlockPos.containing(position).below(), Blocks.STONE.defaultBlockState());
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT).resolve("rush_or_rot/profile-tests/" + UUID.randomUUID()),
                test::getLevel, () -> position);
        var client = new TestClient(server, new GameProfile(UUID.randomUUID(), interruption == Interruption.DISCONNECT ? "HRSpillAway" : "HRSpillCamp")).viewDistance(2);
        var first = trophy(2, "overworld");
        var second = trophy(3, "nether");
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
        Runnable reconnect = () -> {
            profiles.onDisconnect(client.player());
            profiles.onLogin(client.player());
            profiles.tick(round.now);
        };
        test.startSequence().thenWaitUntil(() -> {
            bundle.tick();
            if (bundle.failure().isPresent()) throw new IllegalStateException(bundle.failure().orElseThrow());
            pace();
            test.assertTrue(bundle.ready(), "The round worlds are prepared");
        }).thenExecute(() -> {
            client.place(test.getLevel());
            var id = UUID.randomUUID();
            round.now = round(client, id, ParticipantRole.HUMAN_ACTIVE, 1, WitchRecord.NONE, Trophies.NONE);
            round.camp = round(client, id, ParticipantRole.MONSTER_LOBBY, 1, WitchRecord.NONE, new Trophies(List.of(first, second), 0, List.of()));
            round.revived = round(client, id, ParticipantRole.HUMAN_ACTIVE, 2, WitchRecord.NONE.supplied(2, Map.of(ShopOffer.COAL, 1)),
                    new Trophies(List.of(), 2, List.of(first, second)));
            profiles.onLogin(client.player());
            profiles.tick(round.now);
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(profiles.admit(client.player(), round.now, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The first life enters: " + profiles.failure(client.id()));
            for (int slot = 0; slot < 36; slot++) client.player().getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            test.assertTrue(profiles.keepBelongings(client.player(), round.now.roundId(), 1), "The full backpack is kept for the next life");
            round.now = round.camp;
            test.assertTrue(profiles.enterMonsterLobby(client.player(), round.camp), "A camp monster: " + profiles.failure(client.id()));
        }).thenWaitUntil(ready).thenExecute(() -> {
            round.now = round.revived;
            test.assertTrue(profiles.revive(client.player(), round.revived, bundle.level(Level.OVERWORLD), Vec3.atBottomCenterOf(bundle.spawn())),
                    "The body revives: " + profiles.failure(client.id()));
            switch (interruption) {
                // Gone before the write lands: the callback that would have set the spillover down never applies.
                case DISCONNECT -> reconnect.run();
                // Still its own entry when the write lands, but standing in camp: it must neither enter nor spill there.
                case CAMP_RETURN -> profiles.returnToLobby(client.player());
            }
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(spilled(bundle).isEmpty(), "Nothing was set down for the body that left: " + spilled(bundle));
            test.assertFalse(RoundWorldBundle.owns(client.player().level()), "The body waits in camp");
            var camp = client.player().level().getEntitiesOfClass(ItemEntity.class, client.player().getBoundingBox().inflate(4));
            test.assertTrue(camp.isEmpty(), "Nothing was set down in camp: " + camp);
            test.assertFalse(profiles.revivalBodyPending(client.player(), round.revived), "The body was built and written");
            test.assertTrue(profiles.admit(client.player(), round.revived, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The revived life resumes: " + profiles.failure(client.id()));
            test.assertValueEqual(client.player().getInventory().getItem(35).getCount(), 64, "The kept belongings are in the body");
            spilledOnce(test, bundle, client, first, second);
            // A restart whose vanilla file was saved during the revival resumes from the sealed suspension again.
            ((ProfileTagged) client.player()).ror$isolated(true);
            reconnect.run();
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(profiles.admit(client.player(), round.revived, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The life resumes once more: " + profiles.failure(client.id()));
            spilledOnce(test, bundle, client, first, second);
            client.close();
            closed[0] = bundle.saveAndClose().toCompletableFuture();
        }).thenWaitUntil(() -> {
            bundle.tick();
            if (closed[0].isCompletedExceptionally()) closed[0].join();
            pace();
            test.assertTrue(closed[0].isDone(), "The disposable round closes");
        }).thenSucceed();
    }

    /** Both heads and the eight carried coal lie at the body's landing, each once. */
    private static void spilledOnce(GameTestHelper test, RoundWorldBundle bundle, TestClient client, Trophy first, Trophy second) {
        test.assertTrue(client.player().blockPosition().equals(bundle.spawn()), "The body stands at its landing: " + client.player().blockPosition());
        var items = spilled(bundle).stream().map(ItemEntity::getItem).toList();
        var heads = items.stream().filter(stack -> stack.is(Items.PLAYER_HEAD)).toList();
        test.assertTrue(heads.size() == 2 && List.of(first, second).stream().allMatch(trophy -> heads.stream().anyMatch(stack ->
                        stack.getCount() == 1 && ItemStack.isSameItemSameComponents(stack, TrophyHead.item(trophy, client.player().registryAccess())))),
                "Both heads lie at the landing, once: " + items);
        test.assertValueEqual(items.stream().filter(stack -> stack.is(Items.COAL)).mapToInt(ItemStack::getCount).sum(), 8,
                "The carried coal lies at the landing, once");
        test.assertValueEqual(items.size(), 3, "Nothing else was set down: " + items);
    }

    /** The items lying around the round's landing. */
    private static List<ItemEntity> spilled(RoundWorldBundle bundle) {
        return bundle.level(Level.OVERWORLD).getEntitiesOfClass(ItemEntity.class, new AABB(bundle.spawn()).inflate(4));
    }

    /** Gives native asynchronous chunk and region IO time between accelerated GameTest ticks. */
    private static void pace() {
        try { Thread.sleep(4); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }

    private static RoundSnapshot round(TestClient client, UUID id, ParticipantRole role, int life, WitchRecord witch, Trophies trophies) {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(client.id(), new Participant(client.id(), client.name(), role, true, false, 0, 0, life, 0, MonsterRole.ZOMBIE,
                MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, HumanThreat.NONE, Map.of(), witch,
                Sortie.NONE, false, trophies));
        return new RoundSnapshot(id, 1, 12345, 1, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0, players, false, false, null);
    }

    private static Trophy trophy(int stars, String dimension) {
        return new Trophy(UUID.randomUUID(), UUID.randomUUID(), "Alice", stars, dimension, 3600L * 1_000_000_000L, "{\"text\":\"Alice\"}", "");
    }
}
