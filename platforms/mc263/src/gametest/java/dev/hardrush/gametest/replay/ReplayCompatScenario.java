package dev.hardrush.gametest.replay;

import com.mojang.authlib.GameProfile;
import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.disguise.MonsterSkin;
import dev.hardrush.gametest.TestClient;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.replay.ReplayMixinPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;

/**
 * The replayCompat suite's scenarios, which touch Arcade Replay: loaded only by {@code ReplayCompatGameTest} when the
 * suite runs with the locked ServerReplay beside HardRush.
 */
public final class ReplayCompatScenario {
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
