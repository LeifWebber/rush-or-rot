package dev.rushorrot.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import dev.rushorrot.persistence.IncompatibleStoreException;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import dev.rushorrot.core.record.Season;
import dev.rushorrot.core.record.SeasonEdition;
import dev.rushorrot.persistence.SeasonUpgrade;
import dev.rushorrot.persistence.StoreProbe;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.round.TestSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a start makes of the competition data an earlier build left (docs/plan/赛季与版本升级.md, section 3; issue #185):
 * records it cannot keep move aside whole with everything naming their rounds; a round in play of another build, or a
 * rules change, gives up only the round in play and the players' state, keeping every record, and may open a season;
 * records to migrate are backed up first. Nothing else moves, and the competition never stops on it.
 */
class CompetitionDataTriageTest {
    private static final CompetitionDataTriage.Build BUILD = new CompetitionDataTriage.Build("0.2.0+mc26.3", "0.2.0");
    private static final Path FIXTURE = Path.of(System.getProperty("ror.repository"), "persistence/src/test/resources/fixtures/rounds-v10.sqlite");
    private static final int SETTLED_IN_SEASON_1 = 8;
    private static final int SETTLED_IN_SEASON_2 = 1;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T08:09:10Z"), ZoneOffset.UTC);
    private static final List<String> MOVED = List.of("rush_or_rot/profiles/p/transition.bin", "rush_or_rot/full-checkpoints/latest",
            "rush_or_rot/round-worlds/r.json", "dimensions/rush_or_rot/round_abc/overworld/level.dat", "players/data/p.dat");
    private static final List<String> KEPT = List.of("rush_or_rot/lobby/current.json", "rush_or_rot/workshop/permissions.json",
            "dimensions/rush_or_rot/lobby_1/region.mca", "dimensions/rush_or_rot/workshop_2/region.mca",
            "players/advancements/p.json", "players/stats/p.json", "level.dat", "region/r.0.0.mca");
    @TempDir Path temporary;
    private Path world;

    @BeforeEach void world() throws Exception {
        world = temporary.toRealPath().resolve("world");
        for (String path : MOVED) touch(path);
        for (String path : KEPT) touch(path);
    }

    @Test void anOlderStoreMovesAsideWithEverythingNamingItsRounds() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, true);
        var discarded = discardedBefore();
        String name = "rush_or_rot/discarded/20261213-080910-store" + (SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1);
        assertEquals(name, discarded.directory());
        assertFalse(discarded.newer());
        Path target = world.resolve(name);
        for (String path : MOVED) {
            assertFalse(Files.exists(world.resolve(path)), path);
            assertTrue(Files.isRegularFile(target.resolve(path)), path);
        }
        for (String path : KEPT) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE + "-wal")));
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)), "A finished move leaves no marker");
        try (var left = Files.list(world.resolve("players/data"))) { assertEquals(0, left.count(), "Vanilla gets its directory back, empty"); }
        // The moved store is the old one, whole: the WAL it carried is still readable there.
        assertEquals(java.util.OptionalInt.of(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1),
                SqliteRoundStore.incompatibleSchema(target.resolve(RoundStoragePaths.DATABASE)));
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + target.resolve(RoundStoragePaths.DATABASE));
             var rows = raw.createStatement().executeQuery("SELECT COUNT(*) FROM old_data")) {
            assertTrue(rows.next()); assertEquals(20, rows.getInt(1));
        }
        assertTrue(discarded.notice().orElseThrow().contains("战绩和历史已清空") && discarded.notice().orElseThrow().contains("不兼容"), discarded.notice().orElseThrow());
        plain(discarded.notice().orElseThrow());
        assertTrue(discarded.logLine().contains(name) && discarded.logLine().contains("schema " + (SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1)),
                discarded.logLine());
        // The competition now starts over on a fresh store; the next start finds nothing to discard.
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test", "test").close();
        assertTrue(before().isEmpty());
    }

    @Test void aNewerStoreMovesAsideTooAndSaysItCanGoBack() throws Exception {
        database(SqliteRoundStore.RECORDS_VERSION + 1, false);
        var discarded = discardedBefore();
        assertTrue(discarded.newer());
        assertTrue(discarded.notice().orElseThrow().contains("换回新版本"), discarded.notice().orElseThrow());
        plain(discarded.notice().orElseThrow());
        assertTrue(discarded.logLine().contains("先移走新比赛在原位置生成的同名文件"), discarded.logLine());
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE)));
    }

    // ---- Live resets: the records stay, the round in play and the players' state go ------------------------------

    @Test void rulesChangedAfterTheSeasonSettledARoundOpenANewSeasonKeepingEveryRecord() throws Exception {
        Path database = fixture(Optional.of("0.1.0-alpha"));
        UUID playing = SqliteRoundStore.inspectLatest(database).orElseThrow().roundId();
        var reset = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals(CompetitionDataTriage.ResetCause.RULES, reset.cause());
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.NEW_SEASON, 3, Optional.of("0.1.0-alpha")), reset.result());
        assertTrue(reset.newSeason());
        assertEquals("rush_or_rot/discarded/20261213-080910-rules", reset.directory());
        Path target = world.resolve(reset.directory());
        for (String path : MOVED) {
            assertFalse(Files.exists(world.resolve(path)), path);
            assertTrue(Files.isRegularFile(target.resolve(path)), path);
        }
        for (String path : KEPT) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
        try (var left = Files.list(world.resolve("players/data"))) { assertEquals(0, left.count(), "Vanilla gets its directory back, empty"); }
        // The database stays where it is; the backup beside the moved state still holds the round given up.
        assertTrue(Files.isRegularFile(database));
        assertEquals(playing, SqliteRoundStore.inspectLatest(target.resolve(RoundStoragePaths.DATABASE)).orElseThrow().roundId());
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertTrue(store.latest().isEmpty(), "The round in play is given up");
            assertEquals(SETTLED_IN_SEASON_2, store.history(2, 10, 0).size(), "Every settled round still reads");
            assertEquals(SETTLED_IN_SEASON_1, store.history(1, 20, 0).size());
            assertEquals(new Season(3, 10, CLOCK.millis()), store.currentSeason());
            assertEquals(new SeasonEdition(3, BUILD.modVersion(), BUILD.rulesVersion(), true), store.seasonEditions().getLast());
        }
        var notice = reset.notice().orElseThrow();
        assertEquals("模组规则已更新到 0.2.0，已自动开启第 3 赛季：正在进行的一轮已作废，所有玩家的背包、末影箱、经验和位置已重置，"
                + "往届战绩保留在档案区。旧数据的备份位置见服务器日志。", notice);
        plainExceptVersions(notice);
        assertTrue(reset.logLine().contains("0.1.0-alpha → 0.2.0") && reset.logLine().contains(reset.directory())
                && reset.logLine().contains("第 3 赛季"), reset.logLine());
        // The next round continues the count, in the new season; nothing more happens on the next pass or start.
        assertTrue(after(failure -> fail(failure)).isEmpty());
        assertEquals(10, openedSequence(database));
        assertTrue(before().isEmpty());
    }

    @Test void rulesChangedBeforeTheSeasonSettledARoundOnlyRelabelTheSeason() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        var round = RoundEngine.create(UUID.randomUUID(), 1, 5, RulesConfig.defaults(), () -> 0).committed();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.recordEdition("0.1.0-alpha+mc26.3", "0.1.0-alpha");
            store.commit(new SnapshotWrite(round.roundId(), -1, 0, RoundSnapshotCodec.encode(round), UUID.randomUUID(), "TEST_PREPARING"));
        }
        var reset = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals(SeasonUpgrade.Outcome.RELABELLED, reset.result().outcome());
        assertEquals("模组规则已更新到 0.2.0，本赛季还没有结算过的轮次，直接按新规则进行：正在进行的一轮已作废，"
                + "所有玩家的背包、末影箱、经验和位置已重置。", reset.notice().orElseThrow());
        for (String path : MOVED) assertFalse(Files.exists(world.resolve(path)), path);
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertEquals(Season.FIRST, store.currentSeason());
            assertEquals(List.of(new SeasonEdition(1, BUILD.modVersion(), BUILD.rulesVersion(), false)), store.seasonEditions());
        }
        assertEquals(1, openedSequence(database));
    }

    @Test void aRoundInPlayOfAnotherBuildIsGivenUpAndTheSeasonGoesOn() throws Exception {
        // As after an update that changed only the snapshot format: the records open, their latest round does not.
        Path database = fixture(Optional.of(BUILD.rulesVersion()));
        int stored = olderSnapshotFormat(database);
        var reset = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals(CompetitionDataTriage.ResetCause.LIVE, reset.cause());
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.UNCHANGED, 2, Optional.empty()), reset.result());
        assertEquals("rush_or_rot/discarded/20261213-080910-live", reset.directory());
        for (String path : MOVED) assertFalse(Files.exists(world.resolve(path)), path);
        assertTrue(Files.isRegularFile(world.resolve(reset.directory()).resolve(RoundStoragePaths.DATABASE)), "Backed up first");
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertTrue(store.latest().isEmpty());
            assertEquals(2, store.currentSeason().number(), "The season goes on");
            assertEquals(SETTLED_IN_SEASON_2, store.history(2, 10, 0).size());
            assertEquals(SETTLED_IN_SEASON_1, store.history(1, 20, 0).size());
        }
        var notice = reset.notice().orElseThrow();
        assertEquals("模组更新后，正在进行的一轮和新版本不兼容，已作废：战绩和赛季都保留，所有玩家的背包、末影箱、经验和位置已重置。"
                + "旧数据的备份位置见服务器日志。", notice);
        plain(notice);
        assertTrue(reset.logLine().contains("赛季不变") && reset.logLine().contains(reset.directory()), reset.logLine());
        assertTrue(stored > 0);
        assertEquals(10, openedSequence(database), "The round given up never settled: its number comes round again");
    }

    @Test void aSeasonFromBeforeEditionsIsOnlyGivenThisBuildsAsTheSessionOpens() throws Exception {
        Path database = fixture(Optional.empty());
        assertTrue(before().isEmpty());
        assertTrue(after(failure -> fail(failure)).isEmpty());
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(CompetitionDataTriage.DISCARDED)));
        assertEquals(10, openedSequence(database), "The round in play resumes");
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertEquals(List.of(new SeasonEdition(2, TestSessions.TEST_MOD_VERSION, TestSessions.TEST_RULES_VERSION, false)), store.seasonEditions());
            assertEquals(2, store.currentSeason().number());
        }
    }

    @Test void aFreshDatabaseGetsItsFirstSeasonsEditionAndRoundOne() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        assertTrue(before().isEmpty());
        assertEquals(1, openedSequence(database));
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertEquals(List.of(new SeasonEdition(1, TestSessions.TEST_MOD_VERSION, TestSessions.TEST_RULES_VERSION, false)), store.seasonEditions());
        }
    }

    @Test void aLiveResetCutShortIsFinishedByTheNextStart() throws Exception {
        Path database = fixture(Optional.of("0.1.0-alpha"));
        // As a start that died after writing its marker and moving the profiles, before the backup was renamed whole.
        Path target = world.resolve(CompetitionDataTriage.DISCARDED).resolve("20261212-000000-rules");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "LIVE_RESET\nRULES\n0.1.0-alpha\n0.2.0+mc26.3\n0.2.0\n"
                + UUID.randomUUID() + "\n7000\n");
        Files.writeString(target.resolve(RoundStoragePaths.DATABASE + ".partial"), "half a copy");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        var reset = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals("rush_or_rot/discarded/20261212-000000-rules", reset.directory());
        assertEquals(SeasonUpgrade.Outcome.NEW_SEASON, reset.result().outcome());
        assertEquals(Optional.of("0.1.0-alpha"), reset.previousRules());
        for (String path : MOVED) assertTrue(Files.isRegularFile(target.resolve(path)), path);
        assertTrue(SqliteRoundStore.inspectLatest(target.resolve(RoundStoragePaths.DATABASE)).isPresent(), "The backup was made again, whole");
        assertFalse(Files.exists(target.resolve(RoundStoragePaths.DATABASE + ".partial")));
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
        try (var store = new SqliteRoundStore(database, "test", "test")) { assertEquals(new Season(3, 10, 7000), store.currentSeason()); }
        try (var entries = Files.list(world.resolve(CompetitionDataTriage.DISCARDED))) { assertEquals(1, entries.count()); }
    }

    @Test void aLiveResetWhoseDatabaseWasAlreadyResetLeavesTheNewRoundAlone() throws Exception {
        Path database = fixture(Optional.of("0.1.0-alpha"));
        var first = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        Path target = world.resolve(first.directory());
        // As if the start died between the reset's commit and the marker's removal: the marker says nothing of the reset,
        // which only the database records. The competition then went on and wrote its own state.
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "LIVE_RESET\nRULES\n0.1.0-alpha\n0.2.0+mc26.3\n0.2.0\n"
                + resetId(database) + "\n" + CLOCK.millis() + "\n");
        assertEquals(10, openedSequence(database));
        UUID playing = SqliteRoundStore.inspectLatest(database).orElseThrow().roundId();
        touch("rush_or_rot/profiles/q/transition.bin");
        touch("players/data/q.dat");
        var again = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals(first.result(), again.result(), "What the reset did is read back from the database, not done again");
        assertEquals(first.directory(), again.directory());
        assertTrue(Files.isRegularFile(world.resolve("rush_or_rot/profiles/q/transition.bin")), "The new profiles stay");
        assertTrue(Files.isRegularFile(world.resolve("players/data/q.dat")), "The new player data stays");
        assertFalse(Files.exists(target.resolve("rush_or_rot/profiles~2")));
        assertEquals(playing, SqliteRoundStore.inspectLatest(database).orElseThrow().roundId(), "The new round's live tables stay");
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
        assertTrue(before().isEmpty());
    }

    @Test void aLiveResetWaitsForARestoreUnderWayAndIsMadeByThePassAfterIt() throws Exception {
        Path database = fixture(Optional.of("0.1.0-alpha"));
        touch(FullCheckpoint.DIRECTORY + "/" + FullCheckpoint.RESTORING);
        assertTrue(FullCheckpoint.restoreInterrupted(world));
        assertTrue(before().isEmpty(), "The restore reads the full checkpoints a reset would move");
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(CompetitionDataTriage.DISCARDED)));
        // The restore finishes (or fails and leaves its marker): the pass after it judges and resets all the same.
        var reset = (CompetitionDataTriage.LiveReset) after(failure -> fail(failure)).orElseThrow();
        assertEquals(CompetitionDataTriage.ResetCause.RULES, reset.cause());
        assertEquals(SeasonUpgrade.Outcome.NEW_SEASON, reset.result().outcome());
        for (String path : MOVED) assertFalse(Files.exists(world.resolve(path)), path);
        try (var store = new SqliteRoundStore(database, "test", "test")) { assertTrue(store.latest().isEmpty()); }
    }

    @Test void aLiveResetCutShortWaitsForARestoreUnderWayToo() throws Exception {
        fixture(Optional.of("0.1.0-alpha"));
        Path target = world.resolve(CompetitionDataTriage.DISCARDED).resolve("20261212-000000-rules");
        Files.createDirectories(target);
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "LIVE_RESET\nRULES\n0.1.0-alpha\n0.2.0+mc26.3\n0.2.0\n"
                + UUID.randomUUID() + "\n7000\n");
        touch(FullCheckpoint.DIRECTORY + "/" + FullCheckpoint.RESTORING);
        assertTrue(before().isEmpty());
        assertTrue(Files.isRegularFile(target.resolve(CompetitionDataTriage.MARKER)));
        assertTrue(Files.isRegularFile(world.resolve(FullCheckpoint.DIRECTORY + "/" + FullCheckpoint.RESTORING)));
        assertEquals(SeasonUpgrade.Outcome.NEW_SEASON, ((CompetitionDataTriage.LiveReset) after(failure -> fail(failure)).orElseThrow()).result().outcome());
    }

    @Test void aDiscardDoesNotWaitForARestore() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        touch(FullCheckpoint.DIRECTORY + "/" + FullCheckpoint.RESTORING);
        assertInstanceOf(CompetitionDataTriage.Discarded.class, before().orElseThrow());
    }

    @Test void aSeasonAnAdministratorStartedIsJudgedByItsOwnRules() throws Exception {
        Path database = fixture(Optional.of(BUILD.rulesVersion()));
        // The round in play is given up as after any reset, and an administrator starts season 3 with the next round.
        SqliteRoundStore.resetLive(database);
        var audit = new dev.rushorrot.core.record.AdminAudit(UUID.randomUUID(), null, "owner", "NEW_SEASON", "新赛季", "", "", 1_000);
        try (var store = new SqliteRoundStore(database, "0.1.9+mc26.3", "0.1.9")) {
            assertEquals(dev.rushorrot.persistence.CommitResult.APPLIED, store.startSeason(10, audit));
        }
        var reset = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals(CompetitionDataTriage.ResetCause.RULES, reset.cause(), "The season records the rules it started under");
        assertEquals(Optional.of("0.1.9"), reset.previousRules());
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.RELABELLED, 3, Optional.of("0.1.9")), reset.result());
    }

    @Test void aTriageThatCannotSetDataAsideFailsSoTheCompetitionStaysClosed() throws Exception {
        fixture(Optional.of("0.1.0-alpha"));
        // Where the old data would be set aside cannot be written to.
        Path state = Files.createDirectories(world.resolve(CompetitionDataTriage.DISCARDED));
        assertTrue(state.toFile().setWritable(false));
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(state), "Permissions are not enforced for this user");
            var failure = assertThrows(IOException.class, this::before);
            assertFalse(failure instanceof CompetitionDataTriage.MigrationBackupException, "Only a migration backup lets the start open");
            var summary = CompetitionDataTriage.blockedSummary(failure);
            assertEquals("开服时整理旧比赛数据失败：服务器没有权限写入比赛数据。详情见服务器日志。", summary);
            plain(summary);
        } finally { assertTrue(state.toFile().setWritable(true)); }
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
    }

    @Test void aMigrationWhoseBackupFailsGoesOn() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Files.copy(FIXTURE, database);
        // Where the old data would be set aside cannot be written to.
        Path state = Files.createDirectories(world.resolve(CompetitionDataTriage.DISCARDED));
        assertTrue(state.toFile().setWritable(false));
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(state), "Permissions are not enforced for this user");
            assertThrows(CompetitionDataTriage.MigrationBackupException.class, () -> after(failure -> fail(failure)));
        } finally { assertTrue(state.toFile().setWritable(true)); }
        assertEquals(10, openedSequence(database), "The session migrates and resumes all the same");
    }

    @Test void aBlockedStartNeverOpensTheDatabaseAndSaysWhyOnThePanel() throws Exception {
        Path database = fixture(Optional.of("0.1.0-alpha"));
        var counts = counts(database);
        var callbacks = new LinkedBlockingQueue<Runnable>();
        String summary = "开服时整理旧比赛数据失败：服务器没有权限写入比赛数据。详情见服务器日志。";
        try (var session = new RoundSession(database, () -> 0, callbacks::add, (message, error) -> {}, false, "", () -> null,
                TestSessions.TEST_MOD_VERSION, TestSessions.TEST_RULES_VERSION, summary)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (session.state() == RoundSession.State.OPENING && System.nanoTime() < deadline) {
                var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
                if (callback != null) callback.run();
            }
            assertEquals(RoundSession.State.FAILED, session.state());
            assertTrue(session.snapshot().isEmpty(), "No round is loaded");
            assertEquals(summary, session.failureSummary());
            var fault = dev.rushorrot.admin.AdminFaults.of(session.state(), session.failureSummary(), null, "", Optional.empty(), false).orElseThrow();
            assertEquals(dev.rushorrot.admin.AdminFaults.Kind.UNAVAILABLE, fault.kind());
            assertTrue(fault.detail().startsWith(summary), fault.detail());
        }
        assertEquals(counts, counts(database), "The old round was never opened, let alone resumed");
        assertEquals(10, SqliteRoundStore.inspectLatest(database).orElseThrow().sequence());
    }

    // ---- Migration: the records are backed up before the session migrates them ----------------------------------

    @Test void recordsToMigrateAreBackedUpRightBeforeTheSessionMigratesThem() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Files.copy(FIXTURE, database);
        var counts = counts(database);
        assertTrue(before().isEmpty(), "The restore only reads; the backup waits for the pass before the session");
        var migrated = (CompetitionDataTriage.Migrated) after(failure -> fail(failure)).orElseThrow();
        assertEquals(10, migrated.from());
        assertEquals("rush_or_rot/discarded/20261213-080910-records10", migrated.directory());
        assertTrue(migrated.notice().isEmpty(), "Operators are not told; the log is");
        assertFalse(migrated.roundGivenUp());
        assertTrue(migrated.logLine().contains(migrated.directory()), migrated.logLine());
        Path backup = world.resolve(migrated.directory()).resolve(RoundStoragePaths.DATABASE);
        assertEquals(new StoreProbe(StoreProbe.Records.MIGRATABLE, 10, true), SqliteRoundStore.probe(backup));
        assertEquals(counts, counts(backup));
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        // The session migrates the original as it opens and resumes its round.
        assertEquals(10, openedSequence(database));
        assertEquals(SqliteRoundStore.RECORDS_VERSION, SqliteRoundStore.probe(database).storedVersion());
        assertEquals(new StoreProbe(StoreProbe.Records.MIGRATABLE, 10, true), SqliteRoundStore.probe(backup), "The backup stays as it was");
    }

    @Test void recordsToMigrateWithARoundInPlayOfAnotherBuildAreBackedUpOnceAndReset() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Files.copy(FIXTURE, database);
        olderSnapshotFormat(database);
        assertTrue(SqliteRoundStore.probe(database).needsLiveReset());
        var reset = (CompetitionDataTriage.LiveReset) before().orElseThrow();
        assertEquals(CompetitionDataTriage.ResetCause.LIVE, reset.cause());
        assertEquals(10, SqliteRoundStore.probe(world.resolve(reset.directory()).resolve(RoundStoragePaths.DATABASE)).storedVersion());
        assertEquals(SqliteRoundStore.RECORDS_VERSION, SqliteRoundStore.probe(database).storedVersion());
        assertTrue(after(failure -> fail(failure)).isEmpty(), "Nothing left to migrate or back up");
        try (var entries = Files.list(world.resolve(CompetitionDataTriage.DISCARDED))) { assertEquals(1, entries.count()); }
    }

    @Test void aCurrentBlankOrMissingStoreMovesNothing() throws Exception {
        assertTrue(before().isEmpty(), "No store yet");
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test", "test").close();
        assertTrue(before().isEmpty(), "The current schema");
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(CompetitionDataTriage.DISCARDED)));
    }

    @Test void aDamagedStoreWaitsForTheRestoreThenMovesAsideTooAndNeverStopsTheStart() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Files.write(database, "not a database at all, long enough to fill a header ..........................................."
                .getBytes(StandardCharsets.UTF_8));
        // Before the full checkpoint restore, which may still repair it, a damaged store stays where it is.
        assertTrue(before().isEmpty());
        assertTrue(Files.isRegularFile(database));
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(CompetitionDataTriage.DISCARDED)));
        // After it, the competition starts over instead of stopping on a store nobody in game can repair.
        var heard = new ArrayList<Exception>();
        var discarded = (CompetitionDataTriage.Discarded) after(heard::add).orElseThrow();
        assertEquals(1, heard.size(), "Why it could not be read reaches the log");
        assertEquals(CompetitionDataTriage.Cause.UNREADABLE, discarded.reason().cause());
        assertEquals("rush_or_rot/discarded/20261213-080910-unreadable", discarded.directory());
        assertTrue(Files.isRegularFile(world.resolve(discarded.directory()).resolve(RoundStoragePaths.DATABASE)));
        for (String path : MOVED) assertFalse(Files.exists(world.resolve(path)), path);
        for (String path : KEPT) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertTrue(discarded.notice().orElseThrow().contains("读不出来"), discarded.notice().orElseThrow());
        plain(discarded.notice().orElseThrow());
        // A fresh store opens; the next start finds nothing more to move.
        new SqliteRoundStore(database, "test", "test").close();
        assertTrue(after(heard::add).isEmpty());
        assertEquals(1, heard.size());
    }

    @Test void aStoreThatOpensIsNeverMovedByEitherPass() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        var round = RoundEngine.create(UUID.randomUUID(), 3, 5, RulesConfig.defaults(), () -> 0).committed();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(new SnapshotWrite(round.roundId(), -1, 0, RoundSnapshotCodec.encode(round), UUID.randomUUID(), "TEST_PREPARING"));
        }
        assertTrue(before().isEmpty());
        assertTrue(after(failure -> fail(failure)).isEmpty());
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
    }

    @Test void aMoveCutShortIsFinishedByTheNextStart() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        // As a start that died after moving the profiles: the marker stands, the rest is still in place.
        Path target = world.resolve(CompetitionDataTriage.DISCARDED).resolve("20261212-000000-store9");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "STORE_VERSION\n9\n" + SqliteRoundStore.RECORDS_VERSION + "\n");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        var discarded = discardedBefore();
        assertEquals("rush_or_rot/discarded/20261212-000000-store9", discarded.directory());
        for (String path : MOVED) assertTrue(Files.isRegularFile(target.resolve(path)), path);
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
        try (var entries = Files.list(world.resolve(CompetitionDataTriage.DISCARDED))) { assertEquals(1, entries.count()); }
    }

    @Test void aPathRecreatedAfterAFailedMoveGoesBesideTheMovedOneAndNeverBlocks() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        Path target = world.resolve(CompetitionDataTriage.DISCARDED).resolve("20261212-000000-store9");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "STORE_VERSION\n9\n" + SqliteRoundStore.RECORDS_VERSION + "\n");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        // The failed start went on: the session failed on the old store, but the profiles directory came back, empty.
        Files.createDirectories(world.resolve("rush_or_rot/profiles"));
        var discarded = discardedBefore();
        assertEquals("rush_or_rot/discarded/20261212-000000-store9", discarded.directory());
        assertTrue(Files.isRegularFile(target.resolve("rush_or_rot/profiles/p/transition.bin")), "The first move is untouched");
        assertTrue(Files.isDirectory(target.resolve("rush_or_rot/profiles~2")), "The recreated one goes beside it");
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(world.resolve("rush_or_rot/profiles")));
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
    }

    @Test void aFinishThatFailedAfterTheDatabaseMovedLeavesTheNewCompetitionAlone() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        var first = discardedBefore();
        Path target = world.resolve(first.directory());
        // As if deleting the marker had failed: the competition started over and wrote its own state.
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "STORE_VERSION\n9\n" + SqliteRoundStore.RECORDS_VERSION + "\n");
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test", "test").close();
        touch("rush_or_rot/profiles/q/transition.bin");
        discardedBefore();
        assertTrue(Files.isRegularFile(world.resolve(RoundStoragePaths.DATABASE)), "The new store stays");
        assertTrue(Files.isRegularFile(world.resolve("rush_or_rot/profiles/q/transition.bin")), "The new profiles stay");
        assertFalse(Files.exists(target.resolve("rush_or_rot/profiles~2")));
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
        assertTrue(before().isEmpty());
    }

    @Test void aMarkerThatCannotBeReadStillHasItsMoveFinished() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        Path target = world.resolve(CompetitionDataTriage.DISCARDED).resolve("20261212-000000-store9");
        Files.createDirectories(target);
        Files.writeString(target.resolve(CompetitionDataTriage.MARKER), "9\n");
        var discarded = discardedBefore();
        assertEquals(CompetitionDataTriage.Cause.UNREADABLE, discarded.reason().cause(), "Only the explanation is lost");
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(CompetitionDataTriage.MARKER)));
    }

    @Test void adviceForAStoreThatCouldNotBeMovedNamesNoStorageRepair() {
        String advice = StorageFailure.advice(new java.util.concurrent.CompletionException(
                new IncompatibleStoreException(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, SqliteRoundStore.RECORDS_VERSION)));
        assertTrue(advice.contains("版本不兼容") && advice.contains("rush_or_rot/discarded"), advice);
        assertFalse(advice.contains("recheck-storage") || advice.contains("retry-world") || advice.contains("保留原始文件"), advice);
    }

    /** As {@link #plain}, where the rules version is part of what an operator is told. */
    private static void plainExceptVersions(String text) {
        for (String technical : List.of("schema", "rush_or_rot", "/", "Exception", "recheck", "SQL", "Rush or Rot")) {
            assertFalse(text.contains(technical), technical + " in: " + text);
        }
    }

    private Optional<CompetitionDataTriage.Outcome> before() throws IOException {
        return CompetitionDataTriage.triage(world, CLOCK, CompetitionDataTriage.Pass.BEFORE_RESTORE, BUILD, failure -> fail(failure));
    }

    private Optional<CompetitionDataTriage.Outcome> after(java.util.function.Consumer<Exception> unreadable) throws IOException {
        return CompetitionDataTriage.triage(world, CLOCK, CompetitionDataTriage.Pass.AFTER_RESTORE, BUILD, unreadable);
    }

    private CompetitionDataTriage.Discarded discardedBefore() throws IOException {
        return (CompetitionDataTriage.Discarded) before().orElseThrow();
    }

    /**
     * The schema 10 fixture of the persistence tests (season 2 from round 9, rounds 1 to 9 settled, round 10 in play), as
     * an earlier build of this records version left it: migrated, and with {@code rules} as the current season's edition.
     */
    private Path fixture(Optional<String> rules) throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Files.copy(FIXTURE, database);
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            rules.ifPresent(version -> {
                try { store.recordEdition("0.1.0-alpha+mc26.3", version); }
                catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
            });
        }
        return database;
    }

    /** The id of the live reset that made {@code database}'s live tables. */
    private static String resetId(Path database) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + database);
             var rows = raw.createStatement().executeQuery("SELECT reset_id FROM live_schema")) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    /** Rewrites the latest round snapshot in the format version before this build's, whole and consistent; returns it. */
    private static int olderSnapshotFormat(Path database) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            String round; long revision; byte[] payload;
            try (var rows = raw.createStatement().executeQuery("SELECT round_id,revision,payload FROM round_snapshots ORDER BY revision DESC LIMIT 1")) {
                assertTrue(rows.next()); round = rows.getString(1); revision = rows.getLong(2); payload = rows.getBytes(3);
            }
            int stored = ByteBuffer.wrap(payload).getInt(4) - 1;
            ByteBuffer.wrap(payload).putInt(4, stored);
            try (var update = raw.prepareStatement("UPDATE round_snapshots SET payload=? WHERE round_id=?");
                 var digest = raw.prepareStatement("UPDATE store_events SET payload_digest=? WHERE sequence=?")) {
                update.setBytes(1, payload); update.setString(2, round); assertEquals(1, update.executeUpdate());
                digest.setBytes(1, java.security.MessageDigest.getInstance("SHA-256").digest(payload)); digest.setLong(2, revision);
                assertEquals(1, digest.executeUpdate());
            }
            return stored;
        }
    }

    /** The sequence of the round a round session holds once it has opened {@code database}. */
    private int openedSequence(Path database) throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = TestSessions.open(database, () -> 0, callbacks::add)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (session.state() == RoundSession.State.OPENING && System.nanoTime() < deadline) {
                var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
                if (callback != null) callback.run();
            }
            assertEquals(RoundSession.State.OPEN, session.state());
            return Math.toIntExact(session.snapshot().orElseThrow().sequence());
        }
    }

    private static java.util.Map<String, Integer> counts(Path database) throws Exception {
        var counts = new java.util.TreeMap<String, Integer>();
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = raw.createStatement()) {
            var tables = new ArrayList<String>();
            try (var rows = sql.executeQuery("SELECT name FROM sqlite_master WHERE type='table'")) { while (rows.next()) tables.add(rows.getString(1)); }
            for (String table : tables) {
                try (var rows = sql.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) { rows.next(); counts.put(table, rows.getInt(1)); }
            }
        }
        return counts;
    }

    /** What an operator reads in game names no version number, path, command or exception. */
    private static void plain(String text) {
        for (String technical : List.of("schema", "rush_or_rot", "/", "Exception", "recheck", "SQL", "Rush or Rot")) {
            assertFalse(text.contains(technical), technical + " in: " + text);
        }
    }

    /** An old store in WAL mode; with {@code unmerged}, its rows are still only in the WAL, as after a crash. */
    private void database(int version, boolean unmerged) throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Path live = unmerged ? temporary.toRealPath().resolve("live.sqlite") : database;
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + live); var sql = raw.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA wal_autocheckpoint=0");
            sql.execute("CREATE TABLE old_data(value TEXT)");
            sql.execute("PRAGMA user_version=" + version);
            for (int i = 0; i < 20; i++) sql.execute("INSERT INTO old_data VALUES ('row " + i + "')");
            if (unmerged) for (String suffix : new String[] {"", "-wal", "-shm"}) Files.copy(Path.of(live + suffix), Path.of(database + suffix));
        }
    }

    private void touch(String path) throws IOException {
        Path file = world.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, path, StandardCharsets.UTF_8);
    }
}
