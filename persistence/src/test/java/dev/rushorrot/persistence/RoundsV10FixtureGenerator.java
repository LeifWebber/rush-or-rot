package dev.rushorrot.persistence;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.FinisherLook;
import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.record.ProgressWrite;
import dev.rushorrot.core.round.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Writes {@code fixtures/rounds-v10.sqlite}, a records schema 10 database as a real server of that build left it, and
 * {@code rounds-v10.expected.txt}, what that build's store showed of it ({@link FixtureDump}).
 *
 * <p><b>Only meaningful on the schema 10 build</b> (the commit before the records/live split): a later build writes its own
 * schema. It is kept, disabled, to document how the fixture was made; regenerating it on a later build would test nothing.
 *
 * <p>Seasons and rounds: season 1 holds rounds 1-8, season 2 starts at round 9 (started while round 9 was still preparing),
 * and round 10 is still running.
 * <ol>
 *   <li>A wins by first-dragon evidence (B's hits credited), with A's look; A's book delivered, B's claimed; A crowned.</li>
 *   <li>Failed: every human died.</li>
 *   <li>Aborted by an administrator.</li>
 *   <li>B wins by first-dragon evidence, then an owner's correction names A at 5 s.</li>
 *   <li>C wins by first-dragon evidence with uncertain timing, then a verification settles the time.</li>
 *   <li>A wins by first-dragon evidence, then the result is voided.</li>
 *   <li>A wins, settled and revised (correct, verify, void, unvoid) in {@linkplain ForeignEncoding foreign} bytes.</li>
 *   <li>The first dragon dies to an unattributed blow: first-dragon evidence, no established winner.</li>
 *   <li>B wins by first-dragon evidence in season 2; B's book delivered; B crowned.</li>
 *   <li>Running: A and B in play, A with progress recorded.</li>
 * </ol>
 * Every revision of rounds 4, 5, 6 and 7 is finally rewritten in foreign bytes by {@link ForeignEncoding#revise}.
 *
 * <p>It was run on the schema 10 build (commit d213878d). The store's constructor has since changed, so regenerating the
 * fixture means checking out that build and running this generator there with its constructor calls as they were.
 */
@Disabled("Generates the schema 10 fixture; only meaningful on the schema 10 build")
class RoundsV10FixtureGenerator {
    static final UUID A = id("player A"), B = id("player B"), C = id("player C"), DRAGON = id("dragon");
    static final List<UUID> PLAYERS = List.of(A, B, C);
    static final long LAST_SEQUENCE = 11;
    static final String MOD_VERSION = "0.9.0-v10fixture";
    private static final PlayerSkin SKIN_A = new PlayerSkin("YWxpY2U=", "c2lnbmVk");

    static UUID id(String name) { return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)); }
    static UUID round(int sequence) { return id("round " + sequence); }

    @TempDir Path directory;

    @Test void generate() throws Exception {
        Path db = directory.toRealPath().resolve("rounds.sqlite");
        try (var store = new SqliteRoundStore(db, MOD_VERSION, "test")) {
            // 1: a trusted first-dragon win with everything a settled round carries.
            start(store, 1, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            progress(store, 1, A, "Alice", 1, true, 500_000_000L);
            progress(store, 1, B, "Bob", 2, false, 600_000_000L);
            hit(store, 1, B, 40);
            win(store, 1, A, 30_000_000_000L, new FinisherLook(A, Arrays.asList("h", "c", "l", "f", "sword", null), "sword"));
            store.ensureAutomaticBookClaim(A, round(1), 1); store.markBookDelivered(A, round(1), 1);
            store.ensureAutomaticBookClaim(B, round(1), 1);
            assertTrue(store.recordCrownCeremony(round(1), A));
            // 2: failed; 3: aborted.
            start(store, 2, RulesConfig.defaults().withDifficulty(Difficulty.NORMAL), false, human(B, "Bob", null), human(C, "Carol", null));
            end(store, 2, RoundResult.Kind.FAILED, "ALL_HUMANS_DEAD");
            start(store, 3, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(C, "Carol", null));
            end(store, 3, RoundResult.Kind.ABORTED, "管理员中止");
            // 4: corrected to A.
            start(store, 4, RulesConfig.defaults(), false, human(B, "Bob", null), human(A, "Alice", SKIN_A));
            win(store, 4, B, 20_000_000_000L, null);
            revise(store, 4, 1, new RoundResult(RoundResult.Kind.COMPLETED, A, "owner checked"), 5_000_000_000L, false, HistoryRevision.Action.CORRECT);
            store.ensureAutomaticBookClaim(A, round(4), 2);
            // 5: verified.
            start(store, 5, RulesConfig.defaults(), true, human(C, "Carol", null), human(A, "Alice", SKIN_A));
            win(store, 5, C, 25_000_000_000L, null);
            revise(store, 5, 1, new RoundResult(RoundResult.Kind.COMPLETED, C, "FIRST_DRAGON_HUMAN_FINAL_HIT"), 24_000_000_000L, false,
                    HistoryRevision.Action.VERIFY);
            // 6: voided.
            start(store, 6, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            win(store, 6, A, 10_000_000_000L, null);
            var six = store.roundHistory(round(6)).orElseThrow();
            revise(store, 6, 1, six.result(), six.challengeNanos(), false, HistoryRevision.Action.VOID);
            // 7: foreign bytes from creation on, revised four times.
            foreignRound(store);
            // 8: first-dragon evidence, no established winner.
            start(store, 8, RulesConfig.defaults(), false, human(C, "Carol", null));
            terminal(store, 8, Optional.empty(), 40_000_000_000L, null);
            // Season 2 opens with round 9 while it is still preparing.
            var preparing = new RoundSnapshot(round(9), 9, 909, 0, RulesConfig.defaults(), RoundPhase.PREPARING, PauseReason.NONE, 0, 0,
                    new LinkedHashMap<>(), false, false, null);
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round(9), -1, 0, RoundSnapshotCodec.encode(preparing),
                    UUID.randomUUID(), "ROUND_PREPARING")));
            assertEquals(CommitResult.APPLIED, store.startSeason(9, new AdminAudit(id("season 2"), null, "owner", "NEW_SEASON",
                    "新赛季开始", "第 1 赛季", "第 2 赛季", 5_000)));
            advance(store, 9, 100, human(B, "Bob", null), human(A, "Alice", SKIN_A));
            win(store, 9, B, 15_000_000_000L, null);
            store.ensureAutomaticBookClaim(B, round(9), 1); store.markBookDelivered(B, round(9), 1);
            assertTrue(store.recordCrownCeremony(round(9), B));
            // 10: still running, with progress of its own.
            start(store, 10, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            progress(store, 10, A, "Alice", 3, true, 700_000_000L);
        }
        ForeignEncoding.revise(db);

        Path fixtures = Path.of("src/test/resources/fixtures").toAbsolutePath();
        Files.createDirectories(fixtures);
        Path target = fixtures.resolve("rounds-v10.sqlite");
        Files.deleteIfExists(target);
        try (var store = new SqliteRoundStore(db, MOD_VERSION, "test")) {
            store.checkIntegrity();
            Files.writeString(fixtures.resolve("rounds-v10.expected.txt"), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE));
            store.exportCheckpoint(target);
        }
    }

    private static void foreignRound(SqliteRoundStore store) throws Exception {
        UUID round = round(7);
        var alice = human(A, "Alice", SKIN_A);
        var value = new RoundSnapshot(round, 7, 707, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 100, 0,
                java.util.Map.of(A, alice), false, false, null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, ForeignEncoding.of(RoundSnapshotCodec.encode(value)),
                UUID.randomUUID(), "ROUND_CREATED")));
        var running = current(store, round);
        var death = death(round, Optional.of(origin(round, A)));
        var settled = settled(running, 12_000_000_000L, DragonDeathArbiter.adjudicate(running, death, DRAGON));
        assertEquals(CommitResult.APPLIED, store.commitTerminal(new SnapshotWrite(round, 0, 1, ForeignEncoding.of(RoundSnapshotCodec.encode(settled)),
                UUID.randomUUID(), "FINISH"), new EvidenceWrite(round, death.eventId(), "COMBAT", CombatEventCodec.encode(death)), DRAGON, null));
        var checked = new RoundResult(RoundResult.Kind.COMPLETED, A, "checked result");
        revise(store, 7, 1, checked, 11_000_000_000L, false, HistoryRevision.Action.CORRECT);
        revise(store, 7, 2, checked, 11_000_000_000L, false, HistoryRevision.Action.VERIFY);
        revise(store, 7, 3, checked, 11_000_000_000L, false, HistoryRevision.Action.VOID);
        revise(store, 7, 4, checked, 11_000_000_000L, false, HistoryRevision.Action.UNVOID);
    }

    private static void revise(SqliteRoundStore store, int sequence, long edition, RoundResult result, long nanos, boolean uncertain,
                               HistoryRevision.Action action) throws Exception {
        UUID operation = id("revision " + sequence + "/" + edition);
        var request = new HistoryRevision(operation, round(sequence), edition, result, nanos, uncertain, action);
        var audit = new AdminAudit(operation, round(sequence), "owner", "HISTORY_" + action, "人工核对录像", "edition " + edition,
                "edition " + (edition + 1), 1_000 + sequence * 10L + edition);
        assertEquals(CommitResult.APPLIED, store.reviseHistory(request, audit));
    }

    private static Participant human(UUID id, String name, PlayerSkin skin) {
        return Participant.of(id, name, d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.skin = skin; d.monsterKills = MonsterKills.NONE;
        });
    }

    private static void start(SqliteRoundStore store, int sequence, RulesConfig rules, boolean uncertain, Participant... players) throws Exception {
        var participants = new LinkedHashMap<UUID, Participant>();
        for (var p : players) participants.put(p.id(), p);
        var snapshot = new RoundSnapshot(round(sequence), sequence, 100L * sequence, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 100, 0,
                participants, false, uncertain, null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round(sequence), -1, 0, RoundSnapshotCodec.encode(snapshot),
                UUID.randomUUID(), "ROUND_CREATED")));
    }

    private static void advance(SqliteRoundStore store, int sequence, long challenge, Participant... players) throws Exception {
        var before = current(store, round(sequence));
        var participants = new LinkedHashMap<UUID, Participant>();
        for (var p : players) participants.put(p.id(), p);
        var after = new RoundSnapshot(before.roundId(), before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.RUNNING,
                PauseReason.NONE, challenge, 0, participants, false, false, null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(before.roundId(), before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "CHECKPOINT")));
    }

    private static RoundSnapshot current(SqliteRoundStore store, UUID round) throws Exception {
        return RoundSnapshotCodec.decode(store.load(round).orElseThrow().payload());
    }

    private static void progress(SqliteRoundStore store, int sequence, UUID player, String name, int advancement, boolean end, long nanos) throws Exception {
        assertEquals(CommitResult.APPLIED, store.recordProgress(new ProgressWrite(round(sequence), UUID.randomUUID(), player, name,
                Set.of("minecraft:story/advancement_" + advancement), Integer.toHexString(advancement).repeat(64).substring(0, 64), end, nanos)));
    }

    private static CombatOrigin origin(UUID round, UUID player) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(player, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                AttackKind.MELEE, Optional.of(player), List.of());
    }

    private static CombatEvent death(UUID round, Optional<CombatOrigin> source) {
        return new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, DRAGON, source, CombatEvent.classify(round, source),
                "minecraft:player", Optional.empty(), Optional.empty(), 1, true, 100);
    }

    private static void hit(SqliteRoundStore store, int sequence, UUID player, float damage) throws Exception {
        UUID round = round(sequence), event = UUID.randomUUID();
        var source = Optional.of(origin(round, player));
        var hit = new CombatEvent(round, event, UUID.randomUUID(), 1, DRAGON, source, CombatEvent.classify(round, source),
                "minecraft:player", Optional.empty(), Optional.empty(), damage, false, 100);
        assertEquals(CommitResult.APPLIED, store.recordEvidence(new EvidenceWrite(round, event, "COMBAT", CombatEventCodec.encode(hit))));
    }

    private static RoundSnapshot settled(RoundSnapshot before, long nanos, RoundResult result) {
        return new RoundSnapshot(before.roundId(), before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.SETTLING,
                PauseReason.SETTLED, nanos, 0, before.participants(), false, before.timingUncertain(), result);
    }

    private static void win(SqliteRoundStore store, int sequence, UUID winner, long nanos, FinisherLook look) throws Exception {
        terminal(store, sequence, Optional.of(origin(round(sequence), winner)), nanos, look);
    }

    private static void terminal(SqliteRoundStore store, int sequence, Optional<CombatOrigin> source, long nanos, FinisherLook look) throws Exception {
        UUID round = round(sequence);
        var before = current(store, round);
        var death = death(round, source);
        var after = settled(before, nanos, DragonDeathArbiter.adjudicate(before, death, DRAGON));
        assertEquals(CommitResult.APPLIED, store.commitTerminal(new SnapshotWrite(round, before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "FINISH"),
                new EvidenceWrite(round, death.eventId(), "COMBAT", CombatEventCodec.encode(death)), DRAGON, look));
    }

    private static void end(SqliteRoundStore store, int sequence, RoundResult.Kind kind, String reason) throws Exception {
        var before = current(store, round(sequence));
        var after = settled(before, 9_000_000_000L, new RoundResult(kind, null, reason));
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(before.roundId(), before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "FINISH")));
    }
}
