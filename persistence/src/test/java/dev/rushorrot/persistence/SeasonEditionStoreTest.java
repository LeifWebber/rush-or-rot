package dev.rushorrot.persistence;

import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.A;
import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.LAST_SEQUENCE;
import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.PLAYERS;
import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.round;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.record.Season;
import dev.rushorrot.core.record.SeasonEdition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Season editions, season notices and the live reset that moves a season onto new rules (docs/plan/赛季与版本升级.md,
 * section 3), on the schema 10 fixture: season 2 started at round 9, round 9 settled, round 10 in play.
 */
class SeasonEditionStoreTest {
    private static final SeasonUpgrade UPGRADE = new SeasonUpgrade("0.2.0+mc26.3", "0.2.0", 20_000);

    @TempDir Path directory;
    private Path db;

    @BeforeEach void migratedFixture() throws Exception {
        db = directory.toRealPath().resolve("rounds.sqlite");
        Files.copy(Path.of(getClass().getResource("/fixtures/rounds-v10.sqlite").toURI()), db);
        new SqliteRoundStore(db, "test").close();
    }

    private static String expected() throws Exception {
        return Files.readString(Path.of(SeasonEditionStoreTest.class.getResource("/fixtures/rounds-v10.expected.txt").toURI()));
    }

    @Test void anEditionIsRecordedOnceForTheCurrentSeasonAndCheckedOnRead() throws Exception {
        assertTrue(SqliteRoundStore.currentEdition(db).isEmpty());
        try (var store = new SqliteRoundStore(db, "test")) {
            assertTrue(store.recordEdition("0.1.0-alpha+mc26.3", "0.1.0-alpha"));
            assertFalse(store.recordEdition("0.1.1+mc26.3", "0.1.1"), "The season keeps the build it was first seen under");
            assertEquals(List.of(new SeasonEdition(2, "0.1.0-alpha+mc26.3", "0.1.0-alpha", false)), store.seasonEditions());
        }
        assertEquals(Optional.of(new SeasonEdition(2, "0.1.0-alpha+mc26.3", "0.1.0-alpha", false)), SqliteRoundStore.currentEdition(db));
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            sql.execute("UPDATE season_editions SET rules_version='0.0.9'");
        }
        try (var store = new SqliteRoundStore(db, "test")) {
            var damaged = assertThrows(java.sql.SQLException.class, store::seasonEditions);
            assertTrue(damaged.getMessage().contains("Season edition digest mismatch"), damaged.getMessage());
        }
    }

    @Test void rulesChangedAfterTheSeasonSettledARoundOpenTheNextSeasonOnceWithTheNextRound() throws Exception {
        try (var store = new SqliteRoundStore(db, "test")) { store.recordEdition("0.1.0-alpha+mc26.3", "0.1.0-alpha"); }
        var result = SqliteRoundStore.resetLive(db, Optional.of(UPGRADE));
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.NEW_SEASON, 3, Optional.of("0.1.0-alpha")), result);
        try (var store = new SqliteRoundStore(db, "test")) {
            assertTrue(store.latest().isEmpty(), "The round in play is given up");
            // Round 10 never settled: the new season starts with it, the round the server opens next.
            assertEquals(new Season(3, 10, 20_000), store.currentSeason());
            assertEquals(10, store.nextRoundSequence());
            assertEquals(List.of(new SeasonEdition(2, "0.1.0-alpha+mc26.3", "0.1.0-alpha", false),
                    new SeasonEdition(3, "0.2.0+mc26.3", "0.2.0", true)), store.seasonEditions());
            var audit = store.audits(null, 10, 0).stream().filter(a -> a.actor().equals(SeasonUpgrade.ACTOR)).findFirst().orElseThrow();
            assertEquals("NEW_SEASON", audit.action());
            assertNull(audit.roundId());
            assertEquals("模组升级到 v0.2.0，规则版本 0.1.0-alpha → 0.2.0", audit.reason());
            assertEquals(20_000, audit.occurredAtEpochMillis());
            // Every older record still reads, in its own season.
            assertEquals(List.of(round(9)), store.history(2, 10, 0).stream().map(h -> h.roundId()).toList());
            assertEquals(List.of(), store.history(3, 10, 0));
        }
        // Done again after an interruption, it changes nothing.
        var counts = TableCounts.of(db);
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.UNCHANGED, 3, Optional.of("0.2.0")),
                SqliteRoundStore.resetLive(db, Optional.of(UPGRADE)));
        assertEquals(counts, TableCounts.of(db));
    }

    @Test void rulesChangedBeforeTheSeasonSettledAnyRoundRelabelTheSeason() throws Exception {
        Path fresh = directory.toRealPath().resolve("fresh.sqlite");
        try (var store = new SqliteRoundStore(fresh, "test")) {
            store.recordEdition("0.1.0-alpha+mc26.3", "0.1.0-alpha");
            store.commit(new SnapshotWrite(round(1), -1, 0, TestPayloads.snapshot(round(1), 0, 10), UUID.randomUUID(), "ROUND_CREATED"));
        }
        var result = SqliteRoundStore.resetLive(fresh, Optional.of(UPGRADE));
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.RELABELLED, 1, Optional.of("0.1.0-alpha")), result);
        try (var store = new SqliteRoundStore(fresh, "test")) {
            assertEquals(Season.FIRST, store.currentSeason());
            assertEquals(1, store.nextRoundSequence(), "Nothing settled: the competition still opens round 1");
            assertEquals(List.of(new SeasonEdition(1, "0.2.0+mc26.3", "0.2.0", false)), store.seasonEditions());
            assertEquals(List.of(), store.audits(null, 10, 0));
        }
        assertEquals(SeasonUpgrade.Outcome.UNCHANGED, SqliteRoundStore.resetLive(fresh, Optional.of(UPGRADE)).outcome());
    }

    @Test void aSeasonWithoutAnEditionIsOnlyGivenOne() throws Exception {
        var result = SqliteRoundStore.resetLive(db, Optional.of(UPGRADE));
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.RELABELLED, 2, Optional.empty()), result);
        try (var store = new SqliteRoundStore(db, "test")) {
            assertEquals(2, store.currentSeason().number());
            assertEquals(List.of(new SeasonEdition(2, "0.2.0+mc26.3", "0.2.0", false)), store.seasonEditions());
        }
    }

    @Test void aResetWithoutAnUpgradeKeepsTheSeasonAndItsEdition() throws Exception {
        try (var store = new SqliteRoundStore(db, "test")) { store.recordEdition("0.1.0-alpha+mc26.3", "0.1.0-alpha"); }
        assertEquals(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.UNCHANGED, 2, Optional.empty()),
                SqliteRoundStore.resetLive(db, Optional.empty()));
        try (var store = new SqliteRoundStore(db, "test")) {
            assertEquals(2, store.currentSeason().number());
            assertEquals(List.of(new SeasonEdition(2, "0.1.0-alpha+mc26.3", "0.1.0-alpha", false)), store.seasonEditions());
            assertEquals(expected(), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE));
        }
    }

    @Test void seasonNoticesAreSeenOncePerSeasonAndPlayerAndOutliveALiveReset() throws Exception {
        UUID other = UUID.randomUUID();
        try (var store = new SqliteRoundStore(db, "test")) {
            assertFalse(store.noticeSeen(2, A));
            assertTrue(store.markNoticeSeen(2, A));
            assertFalse(store.markNoticeSeen(2, A), "Already seen");
            assertTrue(store.noticeSeen(2, A));
            assertFalse(store.noticeSeen(1, A)); assertFalse(store.noticeSeen(2, other));
            assertThrows(IllegalArgumentException.class, () -> store.markNoticeSeen(0, A));
        }
        SqliteRoundStore.resetLive(db);
        try (var store = new SqliteRoundStore(db, "test")) { assertTrue(store.noticeSeen(2, A)); }
    }

    @Test void aBackupIsTheWholeDatabaseAtItsOwnVersionsAndLeavesTheSourceAsItWas() throws Exception {
        var counts = TableCounts.of(db);
        Path copy = directory.toRealPath().resolve("backup/rounds.sqlite");
        Files.createDirectories(copy.getParent());
        SqliteRoundStore.backup(db, copy);
        assertEquals(counts, TableCounts.of(copy));
        assertEquals(counts, TableCounts.of(db));
        assertEquals(SqliteRoundStore.probe(db), SqliteRoundStore.probe(copy));
        assertThrows(java.io.IOException.class, () -> SqliteRoundStore.backup(db, copy), "Never over an existing file");
    }
}
