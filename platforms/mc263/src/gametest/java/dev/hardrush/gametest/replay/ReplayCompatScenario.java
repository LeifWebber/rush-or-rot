package dev.hardrush.gametest.replay;

import com.mojang.authlib.GameProfile;
import dev.hardrush.HardRushProperties;
import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.disguise.MonsterSkin;
import dev.hardrush.gametest.TestClient;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.replay.ReplayMixinPlugin;
import dev.hardrush.replay.mixin.EntityNameDataAccessor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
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

    /**
     * Issue #155: in the footage alone, a player disguised as a monster carries their name above its head, in the
     * snapshot and in live entity data alike, while the filmed player's own client keeps seeing a nameless monster. The
     * filmed player, though disguised too, is a player in its own footage and gets no name; switched off by
     * {@link HardRushProperties#REPLAY_NAME_TAGS}, no monster does.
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
        var nameTags = System.getProperty(HardRushProperties.REPLAY_NAME_TAGS);
        TestTeardown.atEnd(test, () -> {
            restoreProperty(HardRushProperties.REPLAY_NAME_TAGS, nameTags);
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

                    // A live update sent raw, skipping the client's rewrite: the metadata a volley's raised bow pushes.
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

                    System.setProperty(HardRushProperties.REPLAY_NAME_TAGS, "false");
                    written.clear();
                    MonsterDisguise.refreshMetadata(monster);
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    restoreProperty(HardRushProperties.REPLAY_NAME_TAGS, nameTags);
                    var unnamed = entityData(written, monster);
                    test.assertTrue(unnamed.size() >= 2, "The monster's entity data is written, live and into the new chunk's snapshot");
                    for (var data : unnamed) test.assertTrue(nameless(data), "With name tags switched off, the footage names no monster");
                    RecordedPackets.forget(recorder.get());
                    recorder.get().stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /** Every entity-data packet {@code written} holds for {@code monster} names it, and there is at least one. */
    private static void assertNamed(GameTestHelper test, List<Packet<?>> written, ServerPlayer monster, String where) {
        var data = entityData(written, monster);
        test.assertFalse(data.isEmpty(), "The monster's entity data is written by " + where);
        var name = Optional.of(Component.literal(monster.getGameProfile().name()));
        for (var packet : data) {
            var shown = value(packet, EntityNameDataAccessor.hardrush$customName().id());
            test.assertTrue(name.equals(shown), "The monster's name in " + where + ": expected " + name + ", got " + shown);
            test.assertTrue(Boolean.TRUE.equals(value(packet, EntityNameDataAccessor.hardrush$customNameVisible().id())),
                    "The monster's name always shows in " + where);
            test.assertValueEqual(packet.packedItems().stream().filter(v -> v.id() == EntityNameDataAccessor.hardrush$customName().id()).count(), 1L,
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
        return value(packet, EntityNameDataAccessor.hardrush$customName().id()) == null
                && value(packet, EntityNameDataAccessor.hardrush$customNameVisible().id()) == null;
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
