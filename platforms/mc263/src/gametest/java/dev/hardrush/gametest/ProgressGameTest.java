package dev.hardrush.gametest;

import dev.hardrush.player.NativeRespawn;
import dev.hardrush.HardRushProperties;
import dev.hardrush.core.record.ProgressWrite;
import dev.hardrush.monster.MonsterRoles;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.player.ProfileTagged;
import dev.hardrush.player.mixin.PlayerAdvancementProfileAccessor;
import dev.hardrush.record.ProgressRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;

/** Real server advancement/dimension hooks, without a game client or computer-use interaction. */
public final class ProgressGameTest {
    @GameTest(maxTicks = 100)
    public void monsterFormsCannotAdvanceCriteriaAndHumanProgressResumesAfterClearing(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var completed = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
        var challenge = server.getAdvancements().get(Identifier.parse("minecraft:adventure/adventuring_time"));
        var criteria = challenge.value().criteria().keySet().stream().sorted().toList();
        var recipe = server.getAdvancements().getAllAdvancements().stream()
                .filter(holder -> holder.id().getPath().startsWith("recipes/")).findFirst().orElseThrow();
        try {
            test.assertFalse(PlayerProfiles.isLocked(player), "The fixture exercises the monster gate, not profile quarantine");
            completed.value().criteria().keySet().forEach(criterion -> player.getAdvancements().award(completed, criterion));
            test.assertTrue(player.getAdvancements().award(challenge, criteria.getFirst()), "Human can start a multi-criterion challenge");
            for (var kind : List.of("zombie", "skeleton", "creeper")) {
                MonsterRoles.select(player, kind);
                test.assertTrue(MonsterRoles.isMonster(player), "The tested player has a monster form: " + kind);
                int experience = player.totalExperience;
                for (int index = 1; index < criteria.size(); index++) {
                    test.assertFalse(player.getAdvancements().award(challenge, criteria.get(index)),
                            "Monster cannot add even a partial criterion: " + kind);
                }
                for (var criterion : recipe.value().criteria().keySet()) {
                    test.assertFalse(player.getAdvancements().award(recipe, criterion), "Recipe advancements use the same monster gate");
                }
                var awarded = new ArrayList<String>();
                player.getAdvancements().getOrStartProgress(challenge).getCompletedCriteria().forEach(awarded::add);
                test.assertValueEqual(awarded, List.of(criteria.getFirst()),
                        "The human's previous partial progress is retained without accumulating monster progress");
                test.assertFalse(player.getAdvancements().getOrStartProgress(recipe).hasProgress(), "Monster cannot unlock a recipe advancement");
                test.assertTrue(player.getAdvancements().getOrStartProgress(completed).isDone(), "Existing human achievements are preserved");
                test.assertValueEqual(player.totalExperience, experience, "Rejected advancements grant no experience rewards");
            }
            MonsterRoles.clear(player);
            int experience = player.totalExperience;
            for (int index = 1; index < criteria.size(); index++) {
                test.assertTrue(player.getAdvancements().award(challenge, criteria.get(index)), "Human can earn each previously blocked criterion");
            }
            test.assertTrue(player.getAdvancements().getOrStartProgress(challenge).isDone(), "Human can finish the challenge after leaving monster form");
            test.assertTrue(player.totalExperience > experience, "Human completion still grants the native challenge reward");
        } finally {
            MonsterRoles.clear(player);
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void nativeEndEntryGrantsAdvancementOnlyAfterLeavingMonsterForm(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var end = server.getLevel(Level.END);
        var holder = server.getAdvancements().get(Identifier.parse("minecraft:story/enter_the_end"));
        var origin = player.position();
        try {
            test.assertTrue(end != null, "Vanilla End fixture is available");
            test.assertFalse(PlayerProfiles.isLocked(player), "End entry is not blocked by profile quarantine");
            for (var kind : List.of("zombie", "skeleton", "creeper")) {
                MonsterRoles.select(player, kind);
                test.assertTrue(MonsterRoles.isMonster(player), "End entrant has the requested monster form: " + kind);
                player.teleport(new TeleportTransition(end, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
                test.assertTrue(player.level() == end, "Monster really changes dimension");
                test.assertFalse(player.getAdvancements().getOrStartProgress(holder).hasProgress(), "Native monster End entry grants no criterion");
                player.teleport(new TeleportTransition(test.getLevel(), origin, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            }
            MonsterRoles.clear(player);
            player.teleport(new TeleportTransition(end, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            test.assertTrue(player.getAdvancements().getOrStartProgress(holder).isDone(), "The native listener still grants End entry to the restored human");
        } finally {
            player.teleport(new TeleportTransition(test.getLevel(), origin, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            MonsterRoles.clear(player);
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void onlyTheFinalNativeCriterionRecordsTheDisplayAdvancement(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var writes = new ArrayList<ProgressWrite>();
        var context = new ProgressRuntime.Context(UUID.randomUUID(), 10);
        try (var ignored = dev.hardrush.gametest.RuntimeFixtures.progress(server,
                candidate -> candidate == player ? Optional.of(context) : Optional.empty(), writes::add)) {
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 1, "Initial UUID/advancement-set observation is recorded once");
            var holder = server.getAdvancements().get(Identifier.parse("minecraft:adventure/adventuring_time"));
            var criteria = holder.value().criteria().keySet().stream().sorted().toList();
            test.assertTrue(criteria.size() > 1, "Native fixture has multiple required criteria");
            for (int index = 0; index < criteria.size() - 1; index++) player.getAdvancements().award(holder, criteria.get(index));
            test.assertTrue(!player.getAdvancements().getOrStartProgress(holder).isDone(), "Partial native advancement stays incomplete");
            test.assertValueEqual(writes.size(), 1, "Partial criteria do not count as completed advancements");
            player.getAdvancements().award(holder, criteria.getLast());
            test.assertValueEqual(writes.size(), 2, "Final required criterion reaches the award RETURN hook");
            test.assertTrue(writes.getLast().completedAdvancementIds().contains(holder.id().toString()), "Completed display ID is recorded");
            player.getAdvancements().award(holder, criteria.getLast());
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 2, "Repeated award and periodic sampling cannot add duplicate events");

            var root = server.getAdvancements().get(Identifier.parse("minecraft:story/root"));
            root.value().criteria().keySet().forEach(criterion -> player.getAdvancements().award(root, criterion));
            var recipe = server.getAdvancements().getAllAdvancements().stream()
                    .filter(candidate -> candidate.id().getPath().startsWith("recipes/")).findFirst().orElseThrow();
            recipe.value().criteria().keySet().forEach(criterion -> player.getAdvancements().award(recipe, criterion));
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 2, "Root and recipe completion are excluded from the statistical set");
            test.assertTrue(writes.stream().flatMap(write -> write.completedAdvancementIds().stream())
                    .noneMatch(id -> id.contains(":recipes/") || id.endsWith("/root")), "Excluded advancement IDs never reach the sink");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void isolationAndProfileRestorationDoNotCreateProgressAndCelebrationCannotWrite(GameTestHelper test) {
        // Profile quarantine is deliberately disabled with competition mode; the enabled suite exercises this gate.
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = TestClient.mockPlayer(test);
        var writes = new ArrayList<ProgressWrite>();
        var context = new ProgressRuntime.Context(UUID.randomUUID(), 20);
        var live = new boolean[]{true};
        try (var ignored = dev.hardrush.gametest.RuntimeFixtures.progress(server,
                candidate -> candidate == player && live[0] ? Optional.of(context) : Optional.empty(), writes::add)) {
            var holder = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
            var criterion = holder.value().criteria().keySet().iterator().next();
            ((ProfileTagged) player).hardrush$isolated(true);
            player.getAdvancements().award(holder, criterion);
            ProgressRuntime.tick(server);
            test.assertTrue(writes.isEmpty(), "A quarantined profile is excluded even if an adapter accidentally admits its UUID");
            test.assertTrue(!player.getAdvancements().getOrStartProgress(holder).isDone(), "Locked vanilla award is refused");
            ((ProfileTagged) player).hardrush$isolated(false);
            player.getAdvancements().award(holder, criterion);
            test.assertValueEqual(writes.size(), 1, "Unlocked final award records the original completed state");
            var progress = ((PlayerAdvancementProfileAccessor) player.getAdvancements()).hardrush$progress();
            var saved = progress.get(holder);
            progress.remove(holder);
            ((ProfileTagged) player).hardrush$isolated(true);
            ProgressRuntime.tick(server);
            progress.put(holder, saved);
            ((ProfileTagged) player).hardrush$isolated(false);
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 1, "Accessor-based same-round archive restoration cannot synthesize an award or duplicate a record");
            live[0] = false;
            var other = server.getAdvancements().get(Identifier.parse("minecraft:story/upgrade_tools"));
            other.value().criteria().keySet().forEach(key -> player.getAdvancements().award(other, key));
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 1, "A settled/celebrating eligibility barrier excludes both native awards and synchronization");
        } finally {
            ((ProfileTagged) player).hardrush$isolated(false);
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void nativeEndTransitionCountsOneUuidAndKeepsItAfterLeavingAndDeath(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var player = new ServerPlayer[]{TestClient.mockPlayer(test)};
        var identity = player[0].getUUID();
        var writes = new ArrayList<ProgressWrite>();
        var context = new ProgressRuntime.Context(UUID.randomUUID(), 30);
        try (var ignored = dev.hardrush.gametest.RuntimeFixtures.progress(server,
                candidate -> candidate.getUUID().equals(identity) ? Optional.of(context) : Optional.empty(), writes::add)) {
            ProgressRuntime.tick(server);
            var end = server.getLevel(Level.END);
            test.assertTrue(end != null, "Vanilla End fixture is available");
            player[0].teleport(new TeleportTransition(end, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            test.assertValueEqual(writes.size(), 2, "Native dimension-trigger tail captures first End presence immediately");
            test.assertTrue(writes.getLast().enteredEnd(), "The entrant's UUID carries the first End marker");
            player[0].teleport(new TeleportTransition(test.getLevel(), Vec3.atBottomCenterOf(test.absolutePos(net.minecraft.core.BlockPos.ZERO)),
                    Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            var dead = player[0];
            dead.setHealth(0);
            dead.die(dead.damageSources().genericKill());
            player[0] = NativeRespawn.respawn(dead);
            test.assertTrue(player[0] != dead && player[0].getUUID().equals(identity), "Native death respawn replaces the object while retaining the UUID");
            ProgressRuntime.tick(server);
            player[0].teleport(new TeleportTransition(end, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 2, "Leaving, native death/respawn and reentry cannot recount the same UUID");
            var profile = player[0].getGameProfile();
            server.getPlayerList().remove(player[0]);
            player[0] = new TestClient(server, profile).place(test.getLevel());
            ProgressRuntime.tick(server);
            test.assertValueEqual(writes.size(), 2, "Same-UUID disconnected/reconnected native player does not recount End entry or completed advancements");
            test.assertValueEqual(writes.getLast().playerId(), player[0].getUUID(), "Statistics key the UUID rather than a player object or name");
        } finally {
            player[0].setHealth(20);
            player[0].teleportTo(test.getLevel(), test.absolutePos(net.minecraft.core.BlockPos.ZERO).getX(),
                    test.absolutePos(net.minecraft.core.BlockPos.ZERO).getY(), test.absolutePos(net.minecraft.core.BlockPos.ZERO).getZ(), Set.of(), 0, 0, true);
            server.getPlayerList().remove(player[0]);
        }
        test.succeed();
    }
}
