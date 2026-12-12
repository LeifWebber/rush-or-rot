package dev.rushorrot.gametest.replay;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.disguise.MonsterSkin;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.monster.MonsterForm;
import dev.rushorrot.replay.ReplayMixinPlugin;
import dev.rushorrot.replay.ReplayTimeline;
import dev.rushorrot.round.RoundMoments;
import dev.rushorrot.replay.mixin.EntityNameDataAccessor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import net.casual.arcade.events.GlobalEventHandler;
import net.casual.arcade.events.phase.BuiltInEventPhases;
import net.casual.arcade.events.threading.ThreadingTarget;
import net.casual.arcade.replay.events.player.ReplayPlayerRecorderSnapshotEvent;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/**
 * The replayCompat suite's scenarios, which touch Arcade Replay: loaded only by {@code ReplayCompatGameTest} when the
 * suite runs with the locked ServerReplay beside Rush or Rot.
 */
public final class ReplayCompatScenario {
    /** Snapshots Arcade reported for the recorders a test put here; see {@link #watchSnapshots}. */
    private static final Map<ReplayRecorder, AtomicInteger> SNAPSHOT_COUNTS = new ConcurrentHashMap<>();
    private static final AtomicBoolean SNAPSHOTS_WATCHED = new AtomicBoolean();

    private ReplayCompatScenario() {}

    /**
     * Issue #153: the snapshot that opens every chunk of a Flashback replay pairs the filmed player's surroundings itself,
     * never through the connection; a disguised player in it must still be written as the monster the filmed player saw.
     */
    public static void snapshotsShowDisguisedPlayersAsTheirMonster(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var filmed = TestClient.mockPlayer(test);
        var monster = TestClient.mockPlayer(test);
        test.assertFalse(ReplayPlayerRecorders.has(filmed), "Nothing records the filmed player on its own");
        MonsterDisguise.apply(monster, "creeper");
        MonsterDisguise.tick(server);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
        var written = RecordedPackets.watch(recorder);
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            RecordedPackets.forget(recorder);
            MonsterDisguise.clear(monster);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    test.assertFalse(written.isEmpty(), "The test sees what the recorder writes (ReplayWriteCaptureMixin applies)");
                    assertMonster(test, written, monster, "the first snapshot");
                    written.clear();
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    assertMonster(test, written, monster, "a later chunk's snapshot");
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * Issue #154: the player a Flashback replay is filmed from is created ({@code create_local_player}) in the skin its
     * own client shows it in: the skin of its monster form, which follows the form when it changes mid-chunk, and the
     * authenticated one again once it is human.
     */
    public static void filmedPlayerWearsTheSkinItsClientShows(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var filmed = TestClient.mockPlayer(test);
        var authenticated = textures(filmed.getGameProfile());
        MonsterDisguise.apply(filmed, "creeper");
        MonsterDisguise.tick(server);
        test.assertFalse(MonsterDisguise.skinRefreshPending(filmed), "The filmed player's own client wears the creeper skin");
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
        var profiles = RecordedLocalPlayers.watch(recorder);
        var written = RecordedPackets.watch(recorder);
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            RecordedLocalPlayers.forget(recorder);
            RecordedPackets.forget(recorder);
            MonsterDisguise.clear(filmed);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertCreatedOnceWith(test, profiles, skin("creeper"), "the first snapshot, as a creeper");
                    // A new form mid-chunk: the owner's client is rebuilt with its skin without a real respawn.
                    written.clear();
                    MonsterDisguise.apply(filmed, "skeleton");
                    test.assertTrue(profiles.isEmpty(), "Nothing is re-created before the owner's own client is refreshed");
                    MonsterDisguise.tick(server);
                    assertCreatedOnceWith(test, profiles, skin("skeleton"), "the chunk the form changed in, as a skeleton");
                    test.assertTrue(written.stream().anyMatch(packet -> packet instanceof ClientboundRemoveEntitiesPacket remove
                            && remove.entityIds().contains(filmed.getId())),
                            "The filmed player is removed before it is created anew, as after a respawn");
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    assertCreatedOnceWith(test, profiles, skin("skeleton"), "a later chunk's snapshot, as a skeleton");
                    // Human again: the owner's client gets its authenticated skin back at once.
                    MonsterDisguise.clear(filmed);
                    assertCreatedOnceWith(test, profiles, authenticated, "the chunk the player turned human in, authenticated");
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    assertCreatedOnceWith(test, profiles, authenticated, "a chunk after turning human, authenticated");
                    RecordedLocalPlayers.forget(recorder);
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * Issue #154: the filmed player created anew after a skin refresh mid-chunk keeps its active effects, which the
     * refresh sent its client before the old player was removed from the footage.
     */
    public static void refilmedPlayerKeepsItsEffects(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var filmed = TestClient.mockPlayer(test);
        filmed.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 1200));
        MonsterDisguise.apply(filmed, "creeper");
        MonsterDisguise.tick(server);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
        var written = RecordedPackets.watch(recorder);
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            RecordedPackets.forget(recorder);
            MonsterDisguise.clear(filmed);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    written.clear();
                    // Charged mid-chunk: the owner's client is rebuilt in the charged skin, and so is the filmed player.
                    MonsterDisguise.setCreeperState(filmed, -1, true);
                    MonsterDisguise.tick(server);
                    int removedAt = -1;
                    for (int i = 0; i < written.size(); i++) {
                        if (written.get(i) instanceof ClientboundRemoveEntitiesPacket remove && remove.entityIds().contains(filmed.getId())) removedAt = i;
                    }
                    test.assertTrue(removedAt >= 0, "The filmed player is removed and created anew");
                    test.assertTrue(written.subList(removedAt + 1, written.size()).stream().anyMatch(packet ->
                            packet instanceof ClientboundUpdateMobEffectPacket effect && effect.getEntityId() == filmed.getId()
                                    && effect.getEffect().equals(MobEffects.NIGHT_VISION)),
                            "The filmed player created anew is given its night vision again");
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * Flashback creates the footage's entities on a replay server of its own, at the difficulty the footage last gave,
     * and vanilla creates no hostile mob at peaceful: the footage is told easy in place of peaceful, its lock kept, so a
     * peaceful dimension's monsters play back. The filmed player's own client is still told peaceful, and any other
     * difficulty reaches the footage as it is.
     */
    public static void peacefulIsWrittenAsEasy(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = TestClient.named(server, "Peaceful");
        var filmed = client.place(test);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
        var written = RecordedPackets.watch(recorder);
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            RecordedPackets.forget(recorder);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    for (var sent : List.of(new ClientboundChangeDifficultyPacket(Difficulty.PEACEFUL, true),
                            new ClientboundChangeDifficultyPacket(Difficulty.PEACEFUL, false),
                            new ClientboundChangeDifficultyPacket(Difficulty.HARD, false))) {
                        written.clear();
                        client.clearPackets();
                        filmed.connection.send(sent);
                        var shown = client.packets(ClientboundChangeDifficultyPacket.class);
                        test.assertTrue(shown.size() == 1 && shown.getFirst().difficulty() == sent.difficulty()
                                && shown.getFirst().locked() == sent.locked(), "The client is told " + sent.difficulty() + " as sent");
                        var filmedAs = written.stream().filter(ClientboundChangeDifficultyPacket.class::isInstance)
                                .map(ClientboundChangeDifficultyPacket.class::cast).toList();
                        var expected = sent.difficulty() == Difficulty.PEACEFUL ? Difficulty.EASY : sent.difficulty();
                        test.assertTrue(filmedAs.size() == 1 && filmedAs.getFirst().difficulty() == expected
                                && filmedAs.getFirst().locked() == sent.locked(),
                                "The footage is told " + expected + (sent.locked() ? ", locked," : "") + " for " + sent.difficulty());
                    }
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * Issue #155: in the footage alone, a player disguised as a monster carries their name above its head, in the
     * snapshot and in live entity data alike, while the filmed player's own client keeps seeing a nameless monster. The
     * filmed player, though disguised too, is a player in its own footage and gets no name; switched off by
     * {@link RushOrRotProperties#REPLAY_NAME_TAGS}, no monster does.
     */
    public static void disguisedPlayersAreNamedOnlyInTheFootage(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = TestClient.named(server, "Filmed");
        var filmed = client.place(test);
        var monster = TestClient.mockPlayer(test);
        MonsterDisguise.apply(monster, "creeper");
        MonsterDisguise.apply(filmed, "zombie");
        MonsterDisguise.tick(server);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var recorder = new AtomicReference<ReplayRecorder>();
        var removed = new AtomicBoolean();
        var nameTags = System.getProperty(RushOrRotProperties.REPLAY_NAME_TAGS);
        TestTeardown.atEnd(test, () -> {
            restoreProperty(RushOrRotProperties.REPLAY_NAME_TAGS, nameTags);
            MonsterDisguise.clear(monster);
            MonsterDisguise.clear(filmed);
            var started = recorder.get();
            if (started == null) { removed.set(true); return; }
            RecordedPackets.forget(started);
            if (!started.getStopped()) started.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(client.sawEntity(monster), "The filmed player's client is shown the monster"))
                .thenExecute(() -> {
                    recorder.set(ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback,
                            SimpleRecorderSettings.Companion.getDEFAULT()));
                    var written = RecordedPackets.watch(recorder.get());
                    test.assertTrue(recorder.get().start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertNamed(test, written, monster, "the first snapshot");
                    var own = entityData(written, filmed);
                    test.assertFalse(own.isEmpty(), "The filmed player's own entity data is written into the first snapshot");
                    for (var data : own) test.assertTrue(nameless(data), "The filmed player gets no name in its own footage");

                    // A live update sent raw, skipping the client's rewrite: the metadata the quiver's raised bow pushes.
                    written.clear();
                    client.clearPackets();
                    MonsterDisguise.refreshMetadata(monster);
                    assertNamed(test, written, monster, "a live entity-data update");
                    assertNamelessOnClient(test, client, monster, "the live entity-data update");
                    written.clear();
                    client.clearPackets();
                    monster.setShiftKeyDown(true);
                })
                // A live update through vanilla's own tracking: the monster sneaks.
                .thenWaitUntil(() -> test.assertFalse(entityData(client.packets(), monster).isEmpty(),
                        "The filmed player's client is shown the monster sneak"))
                .thenExecute(() -> {
                    var written = RecordedPackets.watch(recorder.get());
                    assertNamed(test, written, monster, "vanilla's tracking update");
                    assertNamelessOnClient(test, client, monster, "vanilla's tracking update");

                    System.setProperty(RushOrRotProperties.REPLAY_NAME_TAGS, "false");
                    written.clear();
                    MonsterDisguise.refreshMetadata(monster);
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    restoreProperty(RushOrRotProperties.REPLAY_NAME_TAGS, nameTags);
                    var unnamed = entityData(written, monster);
                    test.assertTrue(unnamed.size() >= 2, "The monster's entity data is written, live and into the new chunk's snapshot");
                    for (var data : unnamed) test.assertTrue(nameless(data), "With name tags switched off, the footage names no monster");
                    RecordedPackets.forget(recorder.get());
                    recorder.get().stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * Issue #156: the round's moments become markers in every Flashback recording's metadata. The player a moment changes
     * gets its own version, in its own colour, instead of everybody's; two moments of one tick are joined into one
     * marker; a paused recording gets none. The same metadata titles each recording with the name of the player it films,
     * which is what Flashback lists it under.
     */
    public static void roundMomentsAreMarkedOnTheTimelines(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var alice = TestClient.mockPlayer(test);
        var bob = TestClient.mockPlayer(test);
        var aliceName = alice.getGameProfile().name();
        var root = server.getServerDirectory().resolve("replay-compat");
        Path aliceDirectory = root.resolve(UUID.randomUUID().toString());
        Path bobDirectory = root.resolve(UUID.randomUUID().toString());
        var settings = SimpleRecorderSettings.Companion.getDEFAULT();
        var aliceRecorder = ReplayPlayerRecorders.create(alice, aliceDirectory, ReplayFormat.Flashback, settings);
        var bobRecorder = ReplayPlayerRecorders.create(bob, bobDirectory, ReplayFormat.Flashback, settings);
        var aliceRemoved = new AtomicBoolean();
        var bobRemoved = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            if (!aliceRecorder.getStopped()) aliceRecorder.stop(false).whenComplete((length, failure) -> delete(aliceDirectory, aliceRemoved));
            if (!bobRecorder.getStopped()) bobRecorder.stop(false).whenComplete((length, failure) -> delete(bobDirectory, bobRemoved));
        });
        var alicesActor = new RoundMoments.Actor(alice.getUUID(), aliceName);
        var bobsActor = new RoundMoments.Actor(bob.getUUID(), bob.getGameProfile().name());
        var aliceSpot = Optional.of(RoundMoments.Spot.of(alice));
        var killed = bobsActor.name() + " 被化身苦力怕的 " + aliceName + " 炸死了";
        test.startSequence()
                .thenExecute(() -> {
                    test.assertTrue(aliceRecorder.start(ReplayRecorder.StartingMode.Start), "Alice's recording starts");
                    test.assertTrue(bobRecorder.start(ReplayRecorder.StartingMode.Start), "Bob's recording starts");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    // Two moments of one tick.
                    RoundMoments.publish(server, new RoundMoments.MonsterDeployed(alicesActor, MonsterForm.CREEPER, aliceSpot));
                    RoundMoments.publish(server, new RoundMoments.RoundStarted(UUID.randomUUID()));
                })
                .thenIdle(2)
                .thenExecute(() -> RoundMoments.publish(server, new RoundMoments.Revived(alicesActor, aliceSpot)))
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(bobRecorder.pause(false), "Bob's recording pauses");
                    RoundMoments.publish(server, new RoundMoments.MonsterKill(bobsActor, alicesActor, Optional.of(MonsterForm.CREEPER),
                            Component.literal(killed), Optional.of(RoundMoments.Spot.of(bob))));
                    test.assertTrue(bobRecorder.resume(), "Bob's recording resumes in a new chunk");
                    // A new chunk writes the metadata, markers and all.
                    test.assertTrue(aliceRecorder.pause(false), "Alice's recording pauses");
                    test.assertTrue(aliceRecorder.resume(), "Alice's recording resumes in a new chunk");
                })
                .thenWaitUntil(() -> {
                    test.assertValueEqual(metadata(test, aliceDirectory, "Alice's own recording").get("name").getAsString(),
                            aliceName, "The title of Alice's own recording");
                    test.assertValueEqual(metadata(test, bobDirectory, "Bob's recording").get("name").getAsString(),
                            bob.getGameProfile().name(), "The title of Bob's recording");
                    assertMarkers(test, aliceDirectory, List.of(
                            new Marker("【本人】→ 怪物：苦力怕" + ReplayTimeline.JOINER + "本轮开始", ReplayTimeline.SELF),
                            new Marker("【本人】→ 人类", ReplayTimeline.SELF),
                            new Marker(killed, ReplayTimeline.KILL)), "Alice's own recording");
                    assertMarkers(test, bobDirectory, List.of(
                            new Marker(aliceName + " 出击（苦力怕）" + ReplayTimeline.JOINER + "本轮开始", ReplayTimeline.SORTIE),
                            new Marker(aliceName + " 复活为人类", ReplayTimeline.REVIVAL)), "Bob's recording");
                })
                .thenExecute(() -> {
                    aliceRecorder.stop(false).whenComplete((length, failure) -> delete(aliceDirectory, aliceRemoved));
                    bobRecorder.stop(false).whenComplete((length, failure) -> delete(bobDirectory, bobRemoved));
                })
                .thenWaitUntil(() -> test.assertTrue(aliceRemoved.get() && bobRemoved.get(), "The stopped recordings are removed"))
                .thenSucceed();
    }

    private record Marker(String description, int colour) {}

    /**
     * A snapshot is written from the chunks loaded around the filmed player when it is taken, and never waits for one:
     * Arcade asks the chunk source for every chunk of the server's view distance, on the server thread, and a snapshot
     * follows every dimension change, when the player's tickets have just asked for all of them and none is there yet.
     * Entering a round world froze the server that way until the whole view distance had been generated.
     */
    public static void snapshotsAreWrittenFromLoadedChunksOnly(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var filmed = TestClient.mockPlayer(test);
        var nether = server.getLevel(Level.NETHER);
        // Terrain nobody has been to: nothing of it exists, and no other test comes near.
        var landing = new ChunkPos(2500, -2500);
        var inView = new ArrayList<ChunkPos>();
        ChunkTrackingView.of(landing, server.getPlayerList().getViewDistance()).forEach(inView::add);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
        var written = RecordedPackets.watch(recorder);
        var snapshots = new AtomicInteger();
        SNAPSHOT_COUNTS.put(recorder, snapshots);
        watchSnapshots();
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            RecordedPackets.forget(recorder);
            SNAPSHOT_COUNTS.remove(recorder);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    test.assertValueEqual(snapshots.get(), 1, "Snapshots taken by starting");
                    var home = filmed.chunkPosition();
                    test.assertTrue(chunks(written).anyMatch(chunk -> chunk.x() == home.x() && chunk.z() == home.z()),
                            "A snapshot carries the loaded chunk its player stands in");
                })
                // The writer learns which dimension it films in on its first tick; only then can it see a change.
                .thenIdle(5)
                .thenExecute(() -> {
                    written.clear();
                    test.assertTrue(filmed.teleportTo(nether, landing.getMiddleBlockX() + .5, 80, landing.getMiddleBlockZ() + .5,
                            Set.of(), 0, 0, true), "The filmed player changes dimension");
                    // Still within the tick of the arrival: no chunk around the landing can have been loaded yet.
                    var walked = new ArrayList<ChunkPos>();
                    recorder.forEachChunk(walked::add);
                    test.assertTrue(walked.stream().allMatch(pos -> nether.getChunkSource().getChunkNow(pos.x(), pos.z()) != null),
                            "The chunks a snapshot is written from are loaded");
                    test.assertTrue(walked.size() < inView.size(), "Of the " + inView.size()
                            + " chunks in view at the landing, a snapshot taken on arrival walks only those loaded, not " + walked.size());
                })
                .thenWaitUntil(() -> test.assertValueEqual(snapshots.get(), 2, "Snapshots taken once the dimension has changed"))
                .thenExecute(() -> {
                    // One tick after the arrival; generating the whole view distance takes hundreds of times longer.
                    long carried = chunks(written).filter(chunk -> inView.contains(new ChunkPos(chunk.x(), chunk.z()))).count();
                    test.assertTrue(carried < inView.size(),
                            "The snapshot after a dimension change did not wait for all " + inView.size() + " chunks in view, yet it carries " + carried);
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /**
     * The markers the Flashback metadata below {@code directory} holds, by tick, are {@code expected} in order, each with a place.
     * Throws (and so is retried by a wait) until the metadata is written with them.
     */
    private static void assertMarkers(GameTestHelper test, Path directory, List<Marker> expected, String where) {
        var markers = metadata(test, directory, where).getAsJsonObject("markers");
        test.assertTrue(markers != null, "The metadata of " + where + " has markers");
        var actual = markers.entrySet().stream().sorted(Comparator.comparingInt(entry -> Integer.parseInt(entry.getKey())))
                .map(entry -> entry.getValue().getAsJsonObject()).toList();
        var found = actual.stream().map(marker -> new Marker(marker.has("description") ? marker.get("description").getAsString() : null,
                marker.get("colour").getAsInt())).toList();
        test.assertValueEqual(found, expected, "The markers of " + where);
        for (var marker : actual) test.assertTrue(marker.has("position"), "Every marker of " + where + " has a place: " + marker);
    }

    /**
     * The Flashback metadata written below {@code directory}. Throws (and so is retried by a wait) until it is written.
     */
    private static JsonObject metadata(GameTestHelper test, Path directory, String where) {
        // A recording writes into a dated folder of its own below the directory; its writer thread may be rewriting the
        // metadata right now.
        try (var files = Files.walk(directory)) {
            var file = files.filter(path -> path.getFileName().toString().equals("metadata.json")).findFirst();
            test.assertTrue(file.isPresent(), "The metadata of " + where + " is written");
            return JsonParser.parseString(Files.readString(file.orElseThrow())).getAsJsonObject();
        }
        catch (IOException | RuntimeException failure) {
            test.assertTrue(false, "The metadata of " + where + " is readable: " + failure);
            throw new AssertionError(failure);
        }
    }

    /** Every entity-data packet {@code written} holds for {@code monster} names it, and there is at least one. */
    private static void assertNamed(GameTestHelper test, List<Packet<?>> written, ServerPlayer monster, String where) {
        var data = entityData(written, monster);
        test.assertFalse(data.isEmpty(), "The monster's entity data is written by " + where);
        var name = Optional.of(Component.literal(monster.getGameProfile().name()));
        for (var packet : data) {
            var shown = value(packet, EntityNameDataAccessor.ror$customName().id());
            test.assertTrue(name.equals(shown), "The monster's name in " + where + ": expected " + name + ", got " + shown);
            test.assertTrue(Boolean.TRUE.equals(value(packet, EntityNameDataAccessor.ror$customNameVisible().id())),
                    "The monster's name always shows in " + where);
            test.assertValueEqual(packet.packedItems().stream().filter(v -> v.id() == EntityNameDataAccessor.ror$customName().id()).count(), 1L,
                    "The monster is named once in " + where);
        }
    }

    private static void assertNamelessOnClient(GameTestHelper test, TestClient client, ServerPlayer monster, String where) {
        var data = entityData(client.packets(), monster);
        test.assertFalse(data.isEmpty(), "The filmed player's client is shown " + where);
        for (var packet : data) test.assertTrue(nameless(packet), "The filmed player's client is shown a nameless monster by " + where);
    }

    private static List<ClientboundSetEntityDataPacket> entityData(List<Packet<?>> packets, ServerPlayer entity) {
        return packets.stream().filter(packet -> packet instanceof ClientboundSetEntityDataPacket data && data.id() == entity.getId())
                .map(packet -> (ClientboundSetEntityDataPacket) packet).toList();
    }

    private static boolean nameless(ClientboundSetEntityDataPacket packet) {
        return value(packet, EntityNameDataAccessor.ror$customName().id()) == null
                && value(packet, EntityNameDataAccessor.ror$customNameVisible().id()) == null;
    }

    private static Object value(ClientboundSetEntityDataPacket packet, int id) {
        return packet.packedItems().stream().filter(value -> value.id() == id).map(value -> (Object) value.value()).findFirst().orElse(null);
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    /** {@code profiles} holds just one created player, with skin {@code textures}; cleared for the next step. */
    private static void assertCreatedOnceWith(GameTestHelper test, List<GameProfile> profiles, String textures, String where) {
        test.assertValueEqual(profiles.size(), 1, "Players created by " + where);
        var created = textures(profiles.getFirst());
        test.assertTrue(java.util.Objects.equals(created, textures),
                "The skin the filmed player is created in by " + where + ": expected " + textures + ", got " + created);
        profiles.clear();
    }

    /** The texture value {@code profile} carries, or null when it has none. */
    private static String textures(GameProfile profile) {
        var textures = profile.properties().get("textures");
        return textures.isEmpty() ? null : textures.iterator().next().value();
    }

    private static String skin(String kind) { return textures(MonsterSkin.head(kind).partialProfile()); }

    private static void assertMonster(GameTestHelper test, List<Packet<?>> written, ServerPlayer monster, String where) {
        var spawns = written.stream().filter(packet -> packet instanceof ClientboundAddEntityPacket add && add.getId() == monster.getId())
                .map(packet -> (ClientboundAddEntityPacket) packet).toList();
        test.assertFalse(spawns.isEmpty(), "The disguised player is written into " + where);
        for (var spawn : spawns) test.assertValueEqual(spawn.getType(), EntityTypes.CREEPER,
                "The disguised player is written into " + where + " as the creeper the filmed player sees");
    }

    /** Counts the snapshots Arcade reports for the recorders in {@link #SNAPSHOT_COUNTS}. Registered once: its listeners cannot be removed. */
    private static void watchSnapshots() {
        if (!SNAPSHOTS_WATCHED.compareAndSet(false, true)) return;
        GlobalEventHandler.Server.register(ReplayPlayerRecorderSnapshotEvent.class, 0, BuiltInEventPhases.DEFAULT,
                ThreadingTarget.UseCurrentThread, event -> {
                    var count = SNAPSHOT_COUNTS.get(event.getRecorder());
                    if (count != null) count.incrementAndGet();
                });
    }

    private static Stream<ClientboundLevelChunkWithLightPacket> chunks(List<Packet<?>> packets) {
        return packets.stream().filter(packet -> packet instanceof ClientboundLevelChunkWithLightPacket)
                .map(packet -> (ClientboundLevelChunkWithLightPacket) packet);
    }

    private static void delete(Path directory, AtomicBoolean removed) {
        try {
            if (Files.exists(directory)) {
                try (var paths = Files.walk(directory)) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
            removed.set(true);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
}
