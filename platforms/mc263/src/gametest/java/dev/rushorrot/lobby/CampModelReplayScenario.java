package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.record.ChampionStand;
import dev.rushorrot.core.record.FinisherLook;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.gametest.replay.RecordedPackets;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.replay.ReplayMixinPlugin;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.scores.TeamColor;

/**
 * The campReplay suite's scenarios for the camp's packet-only models, which touch Arcade Replay: loaded only by
 * {@link CampReplayGameTest} when the suite runs with the locked ServerReplay beside Rush or Rot. Every snapshot of a
 * Flashback replay filmed from a camp viewer must show the models that viewer's client is shown, which the world never
 * holds, as its client was last told them: the same entities with the same data and gear, then their gold team.
 */
final class CampModelReplayScenario {
    private static final int GLOW_BIT = 1 << 6;

    private CampModelReplayScenario() {}

    /**
     * The courtyard's role models (and, on a locked booth, the chains round the creeper) are in every snapshot as the
     * viewer's client shows them; once they are taken from that client, a later snapshot has none of them.
     */
    static void snapshotsKeepTheCourtyardModelsTheViewerSees(GameTestHelper test) {
        Function<ServerPlayer, List<Integer>> shown = player -> {
            var models = camp(player.level().getServer()).roleModels();
            var ids = new ArrayList<Integer>();
            models.view(player).values().forEach(ids::addAll);
            ids.addAll(models.shackles(player));
            return ids;
        };
        film(test, "ReplayModels", LobbyRoleModels.CREEPER_TEAM_PREFIX, shown, null,
                (server, client) -> test.assertFalse(camp(server).roleModels().view(client.player()).get(LobbyFunction.ROLE_ZOMBIE) == null,
                        "The viewer is shown a zombie model at least"),
                (server, client) -> {
                    camp(server).roleModels().clear();
                    test.assertTrue(camp(server).roleModels().view(client.player()).isEmpty(), "The models are taken from the viewer's client");
                    return true;
                });
    }

    /**
     * The podium's champion model, outlined gold, is in every snapshot as the viewer's client shows it; once the
     * champion is gone, a later snapshot shows the egg the client is shown instead, and no gold team.
     */
    static void snapshotsKeepThePodiumTheViewerSees(GameTestHelper test) {
        Function<ServerPlayer, List<Integer>> shown = player -> camp(player.level().getServer()).podium().view(player);
        var champion = UUID.randomUUID();
        var dethroned = new AtomicBoolean();
        film(test, "ReplayPodium", LobbyPodium.TEAM_PREFIX, shown,
                (server, client) -> {
                    var look = new FinisherLook(champion, Arrays.asList(null, null, null, null, null, null),
                            dev.rushorrot.record.ItemLooks.encode(new ItemStack(Items.DIAMOND_SWORD), server.registryAccess()));
                    var stand = new ChampionStand(champion(champion, "Podium"), Optional.of(look));
                    camp(server).podium().useSource(() -> CompletableFuture.completedFuture(Optional.of(stand)));
                },
                (server, client) -> {
                    var models = client.packets(ClientboundAddEntityPacket.class).stream()
                            .filter(p -> p.getType() == EntityTypes.MANNEQUIN && shown.apply(client.player()).contains(p.getId())).toList();
                    test.assertFalse(models.isEmpty(), "The viewer is shown the champion's model");
                },
                (server, client) -> {
                    if (!dethroned.getAndSet(true)) camp(server).podium().useSource(() -> CompletableFuture.completedFuture(Optional.empty()));
                    // Done once the client is shown the egg: the podium rebuilds on a later tick.
                    var ids = shown.apply(client.player());
                    return !ids.isEmpty() && client.packets(ClientboundAddEntityPacket.class).stream()
                            .anyMatch(p -> p.getType() == EntityTypes.BLOCK_DISPLAY && ids.contains(p.getId()));
                });
    }

    /**
     * The archive's statues are in every snapshot as the viewer's client shows them; once the board on show is empty,
     * a later snapshot has none of them.
     */
    static void snapshotsKeepTheArchiveTheViewerSees(GameTestHelper test) {
        // The statues and the plaques over them: neither is in the world.
        Function<ServerPlayer, List<Integer>> shown = player -> {
            var archive = camp(player.level().getServer()).archive();
            return archive.view(player).stream().flatMap(id -> java.util.stream.Stream.concat(java.util.stream.Stream.of(id),
                    archive.plaque(player, id).stream().boxed())).toList();
        };
        var emptied = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> LobbyInteractions.get(test.getLevel().getServer()).ifPresent(router -> router.archive().useSource(null)));
        film(test, "ReplayArchive", NO_TEAM, shown,
                (server, client) -> {
                    test.assertTrue(camp(server).archive().active(), "The production camp has archive stands");
                    camp(server).archive().useSource(new Board(List.of(fastest(1, "ArchiveA"), fastest(2, "ArchiveB"))));
                },
                (server, client) -> test.assertValueEqual(camp(server).archive().view(client.player()).size(), 2, "The viewer is shown both statues"),
                (server, client) -> {
                    if (!emptied.getAndSet(true)) camp(server).archive().useSource(new Board(List.of()));
                    return camp(server).archive().standing(client.player())
                            .filter(stands -> stands.stream().allMatch(Optional::isEmpty)).isPresent();
                });
    }

    /**
     * The hunt display's models are in every snapshot with the look the viewer's client was last sent, a look changed in
     * place included; once the page is taken from that client, a later snapshot has none of them.
     */
    static void snapshotsKeepTheHuntDisplayTheViewerSees(GameTestHelper test) {
        // The models and the plaques over them: neither is in the world.
        Function<ServerPlayer, List<Integer>> shown = player -> {
            var projections = camp(player.level().getServer()).projections();
            return projections.view(player).map(view -> view.entities().stream().map(LobbyProjections.Selection::entityId)
                    .flatMap(id -> java.util.stream.Stream.concat(java.util.stream.Stream.of(id), projections.plaque(player, id).stream().boxed()))
                    .toList()).orElse(List.of());
        };
        var quarry = new GameProfile(UUID.randomUUID(), "HuntA");
        film(test, "ReplayDisplay", NO_TEAM, shown,
                (server, client) -> {
                    var camp = camp(server);
                    var targets = List.of(new LobbyProjections.Target(quarry, 1, LobbyProjections.State.AVAILABLE),
                            new LobbyProjections.Target(new GameProfile(UUID.randomUUID(), "HuntB"), 2, LobbyProjections.State.AWAY));
                    camp.projections().show(client.player(), camp.round(), targets, 0, (actor, selected) -> { }, (actor, selected) -> { });
                    // A look changed in place after the page went out: the client now holds the new plaque, glow and gear.
                    camp.projections().decorate(client.player(), Map.of(quarry.id(), new LobbyProjections.Look(
                            BoothPlaque.Text.of(net.minecraft.network.chat.Component.literal("HuntA · 悬赏")), true,
                            Map.of(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD)))));
                },
                (server, client) -> {
                    var ids = shown.apply(client.player());
                    test.assertTrue(ids.stream().anyMatch(id -> ItemStack.matches(gear(client.packets(), id).getOrDefault(EquipmentSlot.MAINHAND, ItemStack.EMPTY),
                            new ItemStack(Items.IRON_SWORD))) && ids.stream().anyMatch(id -> glows(data(client.packets(), id))),
                            "The viewer's client holds the changed look");
                },
                (server, client) -> {
                    camp(server).projections().remove(client.player());
                    return camp(server).projections().view(client.player()).isEmpty();
                });
    }

    /** A prefix no team has: the archive and the hunt display have no team. */
    private static final String NO_TEAM = "ror_replay_no_team:";

    /** The fastest-clear board {@code entries}, and nothing else of the records. */
    private record Board(List<dev.rushorrot.core.record.LeaderboardEntry> entries) implements LobbyArchive.Source {
        @Override public java.util.concurrent.CompletionStage<List<dev.rushorrot.core.record.LeaderboardEntry>> fastest(int limit) {
            return CompletableFuture.completedFuture(entries.subList(0, Math.min(limit, entries.size())));
        }
        @Override public java.util.concurrent.CompletionStage<Optional<dev.rushorrot.core.record.ArchiveRound>> round(
                dev.rushorrot.core.lobby.ArchivePages.Seek seek) { return CompletableFuture.completedFuture(Optional.empty()); }
        @Override public java.util.concurrent.CompletionStage<List<dev.rushorrot.core.record.RoundListing>> rounds(int limit, int offset) {
            return CompletableFuture.completedFuture(List.of());
        }
        @Override public java.util.concurrent.CompletionStage<List<dev.rushorrot.core.record.Season>> pastSeasons() {
            return CompletableFuture.completedFuture(List.of());
        }
        @Override public java.util.concurrent.CompletionStage<java.util.Map<Integer, dev.rushorrot.core.record.SeasonEdition>> seasonEditions() {
            return CompletableFuture.completedFuture(java.util.Map.of());
        }
        @Override public java.util.concurrent.CompletionStage<List<dev.rushorrot.core.record.LeaderboardEntry>> fastest(int season, int limit) {
            return CompletableFuture.completedFuture(List.of());
        }
        @Override public java.util.concurrent.CompletionStage<List<dev.rushorrot.core.record.RoundListing>> rounds(int season, int limit, int offset) {
            return CompletableFuture.completedFuture(List.of());
        }
    }

    private static dev.rushorrot.core.record.LeaderboardEntry fastest(int rank, String name) {
        var player = UUID.randomUUID();
        return new dev.rushorrot.core.record.LeaderboardEntry(rank, player, name, null, champion(player, name).round());
    }

    private interface Check { void run(MinecraftServer server, TestClient client); }
    private interface Withdrawal { boolean run(MinecraftServer server, TestClient client); }

    /**
     * Logs a camp viewer in, sets up what it is to be shown ({@code setup}), waits until its client is shown
     * {@code shown} ids, then films it: the first snapshot and a later chunk's both restate those entities and the
     * {@code teamPrefix} teams as its client holds them. {@code withdraw} is then called each tick until it answers true,
     * after which a new chunk's snapshot spawns none of the ids shown before, and restates the teams the client holds now.
     */
    private static void film(GameTestHelper test, String name, String teamPrefix, Function<ServerPlayer, List<Integer>> shown,
            Check setup, Check check, Withdrawal withdraw) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = new TestClient(server, new GameProfile(UUID.randomUUID(), name));
        Path directory = server.getServerDirectory().resolve("camp-replay").resolve(UUID.randomUUID().toString());
        var recorder = new AtomicReference<ReplayRecorder>();
        var removed = new AtomicBoolean();
        var before = new AtomicReference<List<Integer>>();
        TestTeardown.atEnd(test, () -> {
            LobbyInteractions.get(server).ifPresent(router -> router.podium().useSource(null));
            client.close();
            var started = recorder.get();
            if (started == null) { removed.set(true); return; }
            RecordedPackets.forget(started);
            if (!started.getStopped()) started.stop(false).whenComplete((length, failure) -> CampHonourReplayScenario.delete(directory, removed));
        });
        var sequence = test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(RoundRuntime.sessionState(server).filter(s -> s == RoundSession.State.OPEN).isPresent()
                        && LobbyWorld.open(server).ready(), "Runtime bootstrap"));
        client.login(test, sequence)
                .thenExecute(client::acknowledge)
                .thenWaitUntil(() -> test.assertTrue(client.player() != null && PlayerProfiles.canMoveInLobby(client.player())
                        && LobbyWorld.isLobby((ServerLevel) client.player().level()), "The viewer stands in camp"))
                .thenExecute(() -> { if (setup != null) setup.run(server, client); })
                .thenWaitUntil(() -> {
                    var ids = shown.apply(client.player());
                    test.assertTrue(!ids.isEmpty() && ids.stream().allMatch(id -> lastSpawn(client.packets(), id) != null),
                            "The viewer's client is shown the models");
                    check.run(server, client);
                })
                .thenExecute(() -> {
                    var player = client.player();
                    var ids = shown.apply(player);
                    before.set(ids);
                    for (int id : ids) test.assertTrue(player.level().getEntity(id) == null, "The models exist in packets only");
                    recorder.set(ReplayPlayerRecorders.create(player, directory, ReplayFormat.Flashback,
                            SimpleRecorderSettings.Companion.getDEFAULT()));
                    var written = RecordedPackets.watch(recorder.get());
                    test.assertTrue(recorder.get().start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertRestated(test, written, client, ids, teamPrefix, "the first snapshot");
                    written.clear();
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    assertRestated(test, written, client, ids, teamPrefix, "a later chunk's snapshot");
                })
                .thenWaitUntil(() -> test.assertTrue(withdraw.run(server, client), "The models are taken from the viewer's client"))
                .thenExecute(() -> {
                    var written = RecordedPackets.watch(recorder.get());
                    written.clear();
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    test.assertTrue(written.stream().noneMatch(p -> p instanceof ClientboundAddEntityPacket spawn && before.get().contains(spawn.getId())),
                            "A snapshot after the models were taken back spawns none of them");
                    test.assertValueEqual(teams(written, teamPrefix), teams(client.packets(), teamPrefix),
                            "A snapshot after the models were taken back restates the gold teams the client holds now");
                    var now = shown.apply(client.player());
                    if (!now.isEmpty()) assertRestated(test, written, client, now, teamPrefix, "the snapshot after the change");
                    RecordedPackets.forget(recorder.get());
                    recorder.get().stop(false).whenComplete((length, failure) -> CampHonourReplayScenario.delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * {@code written} spawns each of {@code ids} once, as the client's last spawn of it, with data and gear the client
     * holds, and ends with the {@code teamPrefix} teams the client holds, after every one of those spawns.
     */
    private static void assertRestated(GameTestHelper test, List<Packet<?>> written, TestClient client, List<Integer> ids,
            String teamPrefix, String where) {
        var live = client.packets();
        int lastSpawn = -1;
        for (int id : ids) {
            var shown = lastSpawn(live, id);
            var spawns = new ArrayList<ClientboundAddEntityPacket>();
            for (int i = 0; i < written.size(); i++) {
                if (written.get(i) instanceof ClientboundAddEntityPacket spawn && spawn.getId() == id) { spawns.add(spawn); lastSpawn = Math.max(lastSpawn, i); }
            }
            test.assertValueEqual(spawns.size(), 1, "Spawns of model " + id + " in " + where);
            var spawn = spawns.getFirst();
            test.assertTrue(spawn.getType() == shown.getType() && spawn.getUUID().equals(shown.getUUID())
                    && spawn.getX() == shown.getX() && spawn.getY() == shown.getY() && spawn.getZ() == shown.getZ()
                    && spawn.getYRot() == shown.getYRot() && spawn.getXRot() == shown.getXRot() && spawn.getYHeadRot() == shown.getYHeadRot(),
                    "Model " + id + " is spawned in " + where + " as the client last had it spawned");
            var held = data(live, id);
            var restated = data(written, id);
            test.assertFalse(restated.isEmpty(), "Model " + id + " has its data in " + where);
            restated.forEach((key, value) -> test.assertValueEqual(value, held.get(key),
                    "Model " + id + "'s data value " + key + " in " + where + " as the client holds it"));
            var worn = gear(live, id);
            var restatedGear = gear(written, id);
            test.assertValueEqual(restatedGear.keySet(), worn.keySet(), "Model " + id + "'s worn slots in " + where);
            worn.forEach((slot, stack) -> test.assertTrue(ItemStack.matches(stack, restatedGear.get(slot)),
                    "Model " + id + "'s " + slot + " in " + where + " as the client holds it"));
        }
        // Flashback creates each model on its replay server at the difficulty the footage last gave, which creates no
        // hostile mob at peaceful: the camp's zombie, skeleton and creeper went missing from every replay that way.
        Difficulty difficulty = null;
        for (var packet : written) {
            if (packet instanceof ClientboundChangeDifficultyPacket change) difficulty = change.difficulty();
            else if (packet instanceof ClientboundAddEntityPacket spawn && ids.contains(spawn.getId()))
                test.assertTrue(difficulty != null && (difficulty != Difficulty.PEACEFUL || spawn.getType().isAllowedInPeaceful()),
                        "Model " + id(spawn) + " can be created at the difficulty " + where + " gives (" + difficulty + ")");
        }
        var held = teams(live, teamPrefix);
        test.assertValueEqual(teams(written, teamPrefix), held, "The gold teams in " + where + " as the client holds them");
        for (int i = 0; i <= lastSpawn; i++) {
            test.assertFalse(written.get(i) instanceof ClientboundSetPlayerTeamPacket team && team.getName().startsWith(teamPrefix),
                    "The gold team comes after the models in " + where);
        }
        for (var entry : held.entrySet()) {
            var team = written.stream().filter(p -> p instanceof ClientboundSetPlayerTeamPacket t && t.getName().equals(entry.getKey()))
                    .map(ClientboundSetPlayerTeamPacket.class::cast).findFirst().orElseThrow();
            test.assertTrue(team.getParameters().flatMap(ClientboundSetPlayerTeamPacket.Parameters::color).equals(Optional.of(TeamColor.GOLD)),
                    "The gold team in " + where + " is gold");
            for (int id : ids) {
                var spawn = lastSpawn(written, id);
                if (spawn != null && entry.getValue().contains(spawn.getUUID().toString()))
                    test.assertTrue(glows(data(written, id)), "A model in the gold team is outlined in " + where);
            }
        }
    }

    private static String id(ClientboundAddEntityPacket spawn) { return spawn.getId() + " (" + spawn.getType().getDescriptionId() + ")"; }

    private static ClientboundAddEntityPacket lastSpawn(List<Packet<?>> packets, int id) {
        ClientboundAddEntityPacket last = null;
        for (var packet : packets) if (packet instanceof ClientboundAddEntityPacket spawn && spawn.getId() == id) last = spawn;
        return last;
    }

    /** Each synced value of entity {@code id} as {@code packets} leave it, by data id. */
    private static Map<Integer, Object> data(List<Packet<?>> packets, int id) {
        var values = new HashMap<Integer, Object>();
        for (var packet : packets) {
            if (packet instanceof ClientboundSetEntityDataPacket data && data.id() == id)
                data.packedItems().forEach(value -> values.put(value.id(), value.value()));
        }
        return values;
    }

    private static Map<EquipmentSlot, ItemStack> gear(List<Packet<?>> packets, int id) {
        var worn = new HashMap<EquipmentSlot, ItemStack>();
        for (var packet : packets) {
            if (packet instanceof ClientboundSetEquipmentPacket equipment && equipment.getEntity() == id)
                equipment.getSlots().forEach(pair -> worn.put(pair.getFirst(), pair.getSecond()));
        }
        return worn;
    }

    /** The teams named {@code prefix}... that {@code packets} leave standing, with their members. */
    private static Map<String, Set<String>> teams(List<Packet<?>> packets, String prefix) {
        var teams = new LinkedHashMap<String, Set<String>>();
        for (var packet : packets) {
            if (!(packet instanceof ClientboundSetPlayerTeamPacket team) || !team.getName().startsWith(prefix)) continue;
            var action = team.getTeamAction();
            if (action == ClientboundSetPlayerTeamPacket.Action.REMOVE) { teams.remove(team.getName()); continue; }
            if (action == ClientboundSetPlayerTeamPacket.Action.ADD) teams.put(team.getName(), new LinkedHashSet<>(team.getPlayers()));
            var members = team.getPlayerAction();
            if (members == ClientboundSetPlayerTeamPacket.Action.ADD) teams.get(team.getName()).addAll(team.getPlayers());
            if (members == ClientboundSetPlayerTeamPacket.Action.REMOVE) teams.get(team.getName()).removeAll(team.getPlayers());
        }
        return teams;
    }

    private static boolean glows(Map<Integer, Object> data) {
        return data.get(0) instanceof Byte bits && (bits & GLOW_BIT) != 0;
    }

    private static LobbyInteractions camp(MinecraftServer server) { return LobbyInteractions.get(server).orElseThrow(); }

    private static dev.rushorrot.core.record.Champion champion(UUID player, String name) {
        var round = new dev.rushorrot.core.record.RoundHistory(UUID.randomUUID(), 7, 42, dev.rushorrot.core.config.RulesConfig.defaults(),
                new dev.rushorrot.core.round.RoundResult(dev.rushorrot.core.round.RoundResult.Kind.COMPLETED, player, "FIRST_DRAGON_HUMAN_FINAL_HIT"),
                3_723_456_000_000L, false, true, 1, Set.of());
        return new dev.rushorrot.core.record.Champion(player, name, null, round, 0);
    }
}
