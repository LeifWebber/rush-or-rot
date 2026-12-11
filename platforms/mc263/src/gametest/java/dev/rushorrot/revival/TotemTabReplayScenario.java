package dev.rushorrot.revival;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.MonsterDimension;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.gametest.replay.RecordedPackets;
import dev.rushorrot.replay.ReplayMixinPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.numbers.FixedFormat;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundResetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetScorePacket;
import net.minecraft.world.scores.DisplaySlot;

/**
 * The replayCompat suite's scenario for the revival charges in the player list, which touches Arcade Replay: loaded only
 * by {@code ReplayCompatGameTest} when the suite runs with the locked ServerReplay beside Rush or Rot. The round runtime is
 * scripted through {@link TotemTab.Access}, as in {@code TotemTabGameTest}: the suite runs no competition runtime.
 */
public final class TotemTabReplayScenario {
    private TotemTabReplayScenario() {}

    /**
     * Every snapshot of a Flashback replay filmed from a player whose list shows the charges holds the objective in the
     * list slot with the counts its client was last sent, a later count included; the server scoreboard never has it.
     * Once the round no longer takes the list over, a snapshot has nothing of it.
     */
    public static void snapshotsKeepTheChargesTheViewerSees(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = TestClient.named(server, "TabCharges");
        var filmed = client.place(test);
        var script = new Script();
        script.charges.put(filmed.getUUID(), 2);
        script.names.put(filmed.getUUID(), filmed.getScoreboardName());
        TotemTab.configure(server, script);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var started = new AtomicReference<ReplayRecorder>();
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            TotemTab.unconfigure(server);
            var recorder = started.get();
            if (recorder == null) { removed.set(true); return; }
            RecordedPackets.forget(recorder);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    TotemTab.refresh(server);
                    var name = filmed.getScoreboardName();
                    test.assertValueEqual(held(client.packets()), new Held(TotemTab.OBJECTIVE, Map.of(name, 2)),
                            "The filmed player's client shows its two charges in the list");
                    test.assertTrue(server.getScoreboard().getObjective(TotemTab.OBJECTIVE) == null, "The server scoreboard never has the objective");
                    var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
                    started.set(recorder);
                    var written = RecordedPackets.watch(recorder);
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertRestated(test, written, client, "the first snapshot");

                    // A charge spent: the client is sent only the new count, and the next snapshot shows that count.
                    script.charges.put(filmed.getUUID(), 1);
                    TotemTab.refresh(server);
                    test.assertValueEqual(held(client.packets()), new Held(TotemTab.OBJECTIVE, Map.of(name, 1)), "The client shows one charge");
                    written.clear();
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    assertRestated(test, written, client, "a later chunk's snapshot");

                    // The round settles: the list slot is given back, and a snapshot has nothing of ours.
                    script.phase = RoundPhase.SETTLING;
                    TotemTab.refresh(server);
                    test.assertValueEqual(held(client.packets()), new Held(null, Map.of()), "Settling takes the charges off the client's list");
                    written.clear();
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    test.assertTrue(written.stream().noneMatch(TotemTabReplayScenario::ours), "Once given back, a snapshot has nothing of the charges");
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /** {@code written} adds the objective once and leaves the list as the client holds it. */
    private static void assertRestated(GameTestHelper test, List<Packet<?>> written, TestClient client, String where) {
        long adds = written.stream().filter(p -> p instanceof ClientboundSetObjectivePacket o && TotemTab.OBJECTIVE.equals(o.getObjectiveName())
                && o.getMethod() == ClientboundSetObjectivePacket.METHOD_ADD).count();
        test.assertValueEqual(adds, 1L, "Objective additions in " + where);
        test.assertValueEqual(held(written), held(client.packets()), "The charges in " + where + " as the client holds them");
    }

    /** What the list slot shows when it is ours, and our counts as their badges read. */
    private record Held(String list, Map<String, Integer> counts) {}

    /**
     * Our objective as {@code packets} leave a client: whether the list slot shows it, and each count, read from the
     * badge the client draws ({@code ✦n}).
     */
    private static Held held(List<Packet<?>> packets) {
        boolean added = false;
        String list = null;
        var counts = new LinkedHashMap<String, Integer>();
        for (var packet : packets) {
            if (packet instanceof ClientboundSetObjectivePacket o && TotemTab.OBJECTIVE.equals(o.getObjectiveName())) {
                added = o.getMethod() == ClientboundSetObjectivePacket.METHOD_ADD;
                counts.clear();
            } else if (packet instanceof ClientboundSetDisplayObjectivePacket d && d.getSlot() == DisplaySlot.LIST) {
                list = d.getObjectiveName();
            } else if (packet instanceof ClientboundSetScorePacket s && TotemTab.OBJECTIVE.equals(s.objectiveName())) {
                var badge = s.numberFormat().map(format -> ((FixedFormat) format).value().getString()).orElse("");
                test(badge.equals("✦" + s.score()), "A count's badge is its number");
                counts.put(s.owner(), s.score());
            } else if (packet instanceof ClientboundResetScorePacket r && TotemTab.OBJECTIVE.equals(r.objectiveName())) {
                counts.remove(r.owner());
            }
        }
        return new Held(added && TotemTab.OBJECTIVE.equals(list) ? list : null, added ? Map.copyOf(counts) : Map.of());
    }

    private static boolean ours(Packet<?> packet) {
        return packet instanceof ClientboundSetObjectivePacket o && TotemTab.OBJECTIVE.equals(o.getObjectiveName())
                || packet instanceof ClientboundSetDisplayObjectivePacket d && TotemTab.OBJECTIVE.equals(d.getObjectiveName())
                || packet instanceof ClientboundSetScorePacket s && TotemTab.OBJECTIVE.equals(s.objectiveName())
                || packet instanceof ClientboundResetScorePacket r && TotemTab.OBJECTIVE.equals(r.objectiveName());
    }

    private static void test(boolean condition, String message) { if (!condition) throw new AssertionError(message); }

    /** A running hardcore round of the scripted participants, all online active humans, with their charges. */
    private static final class Script implements TotemTab.Access {
        final UUID roundId = UUID.randomUUID();
        volatile RoundPhase phase = RoundPhase.RUNNING;
        final Map<UUID, Integer> charges = new LinkedHashMap<>();
        final Map<UUID, String> names = new LinkedHashMap<>();

        @Override public Optional<RoundSnapshot> committed() {
            var players = new LinkedHashMap<UUID, Participant>();
            charges.forEach((id, count) -> players.put(id, new Participant(id, names.get(id), ParticipantRole.HUMAN_ACTIVE, true, false,
                    0, 0, 1, count, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false)));
            return Optional.of(new RoundSnapshot(roundId, 1, 1, 1, RulesConfig.defaults(), phase, PauseReason.NONE, 0, 0,
                    players, false, false, phase == RoundPhase.SETTLING ? new RoundResult(RoundResult.Kind.FAILED, null, "all-humans-lost") : null));
        }
        @Override public int chargesLeft(UUID player) { return charges.getOrDefault(player, 0); }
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
